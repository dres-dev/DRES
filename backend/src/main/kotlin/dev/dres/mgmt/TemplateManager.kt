package dev.dres.mgmt

import dev.dres.DRES
import dev.dres.api.rest.types.template.ApiEvaluationTemplate
import dev.dres.api.rest.types.template.ApiEvaluationTemplateOverview
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.tasks.ApiTargetType
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.template.team.ApiTeam
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.media.DbMediaCollection
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.TemplateId
import dev.dres.data.model.template.task.*
import dev.dres.data.model.template.task.options.DbConfiguredOption
import dev.dres.data.model.template.task.options.Parameters
import dev.dres.data.model.template.team.DbTeam
import dev.dres.data.model.template.team.DbTeamGroup
import dev.dres.data.model.template.team.TeamId
import dev.dres.mgmt.cache.CacheManager
import dev.dres.run.filter.SubmissionOptionSpecs
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.creator.findOrNew
import kotlinx.dnq.query.*
import kotlinx.dnq.util.getSafe
import org.joda.time.DateTime
import java.io.InputStream
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit

object TemplateManager {

    private lateinit var store: TransientEntityStore

    fun init(store: TransientEntityStore) {
        this.store = store
    }

    fun createEvaluationTemplate(name: String, description: String): ApiEvaluationTemplate = this.store.transactional {
        val template = DbEvaluationTemplate.new {
            this.instance = false
            this.name = name
            this.description = description
            this.created = DateTime.now()
            this.modified = DateTime.now()
        }
        template.toApi()
    }

    fun deleteTemplate(templateId: TemplateId): ApiEvaluationTemplate? = this.store.transactional {
        val template =
            DbEvaluationTemplate.query((DbEvaluationTemplate::id) eq templateId and (DbEvaluationTemplate::instance eq false))
                .firstOrNull() ?: return@transactional null
        val api = template.toApi()
        template.delete()
        api
    }

    fun getTemplateOverview(): List<ApiEvaluationTemplateOverview> = this.store.transactional(true) {
        DbEvaluationTemplate.query(DbEvaluationTemplate::instance eq false).asSequence().map {
            ApiEvaluationTemplateOverview(it.id, it.name, it.description, it.tasks.size(), it.teams.size())
        }.toList()
    }

    fun getTemplate(templateId: TemplateId): ApiEvaluationTemplate? = this.store.transactional (true){  getDbTemplate(templateId)?.toApi() }

    /**
     * Validates the submission configuration of a task type.
     *
     * Rejects parameters for options that are not enabled, unknown parameters, and values that do not fit the
     * declared type or range. Limits must be at least 1: a configured `0` would silently block every submission.
     *
     * @param apiTaskType The task type to validate.
     */
    private fun validateSubmissionConfiguration(apiTaskType: ApiTaskType) {
        val active = apiTaskType.submissionOptions.toSet()
        for ((key, value) in Parameters.normalizeLegacyKeys(apiTaskType.configuration)) {
            val prefix = key.substringBefore('.', missingDelimiterValue = "")
            val option = ApiSubmissionOption.values().firstOrNull { it.name == prefix } ?: continue
            if (option !in active) {
                throw IllegalArgumentException("Task type '${apiTaskType.name}' configures '$key', but the submission option $option is not enabled for it.")
            }
            val spec = SubmissionOptionSpecs.of(option)
            val name = key.substringAfter('.')
            val parameter = spec.parameters.firstOrNull { it.name == name }
                ?: throw IllegalArgumentException("Submission option $option has no parameter '$name' in task type '${apiTaskType.name}'. Known parameters: ${spec.parameters.joinToString { it.name }}.")
            if (parameter.validate(value) == null) {
                throw IllegalArgumentException("Parameter '$key' of task type '${apiTaskType.name}' must be ${parameter.rangeDescription}, but '${value}' was given.")
            }
        }
    }

    /**
     * Rejects a participant that appears in more than one team of the template, or twice in the same team.
     *
     * Nothing used to prevent this: every team was reconciled on its own, so two teams could hold the same
     * user. Callers that need "the" team of a participant resolve it with `firstOrNull()`, which then
     * depended on team order. The check runs on the payload, before any team is written.
     *
     * @param teams The teams of the submitted template.
     * @throws IllegalArgumentException if a participant is a member of more than one team.
     */
    private fun validateTeamMembership(teams: List<ApiTeam>) {
        val teamOfUser = HashMap<String, String>()
        for (team in teams) {
            val teamName = team.name ?: continue
            for (user in team.users) {
                val userId = user.id ?: continue
                val userName = user.username ?: userId
                val previous = teamOfUser.putIfAbsent(userId, teamName)
                if (previous == teamName) {
                    throw IllegalArgumentException("User $userName appears twice in team '$teamName'.")
                }
                if (previous != null) {
                    throw IllegalArgumentException("User $userName is already a member of team '$previous' and cannot also be a member of team '$teamName'.")
                }
            }
        }
    }

    private fun getDbTemplate(templateId: TemplateId): DbEvaluationTemplate? = this.store.transactional(true) {
        DbEvaluationTemplate.query((DbEvaluationTemplate::id) eq templateId).firstOrNull()
    }

    fun getTeamLogo(teamId: TeamId) : InputStream? = this.store.transactional(true) {
        DbTeam.query(DbTeam::id eq teamId).firstOrNull()?.logo
    }

    /**
     * Writes the state of an [ApiEvaluationTemplate].
     * Requires a transaction context.
     */
    fun updateTemplate(apiEvaluationTemplate: ApiEvaluationTemplate) {
        val dbEvaluationTemplate =
            this.store.transactional(true){
            DbEvaluationTemplate.query((DbEvaluationTemplate::id) eq apiEvaluationTemplate.id and (DbEvaluationTemplate::instance eq false))
                .firstOrNull() ?: throw IllegalArgumentException("No template with id '${apiEvaluationTemplate.id}'")
        }
        updateTemplate(dbEvaluationTemplate, apiEvaluationTemplate)
    }

    @Throws(IllegalArgumentException::class)
    fun updateTemplate(dbEvaluationTemplate: DbEvaluationTemplate, apiEvaluationTemplate: ApiEvaluationTemplate) = this.store.transactional {


        /* Update core information. */
        dbEvaluationTemplate.name = apiEvaluationTemplate.name
        dbEvaluationTemplate.description = apiEvaluationTemplate.description
        dbEvaluationTemplate.modified = DateTime.now()

        /*
         * Deletions in reverse dependency order to avoid Xodus constraint failures.
         * DbTaskGroup.type has onTargetDelete=CASCADE, so deleting a DbTaskType triggers
         * cascade deletion of DbTaskGroup. But DbTaskTemplate.taskGroup has no onTargetDelete
         * (implicit FAIL), so that cascade is blocked while any task template still exists.
         * Solution: delete task templates first, then groups, then types.
         */

        /* 1. Delete task templates. */
        val taskIds = apiEvaluationTemplate.tasks.mapNotNull { it.id }.toTypedArray()
        val taskTemplatesToDeleteQuery = DbTaskTemplate.query(
            DbTaskTemplate::evaluation eq dbEvaluationTemplate and not(DbTaskTemplate::id.containsIn(*taskIds))
        )
        val hintsToDelIds = taskTemplatesToDeleteQuery.toList().map {
            it.hints.toList().map { hint -> hint.entityId }
        }.flatten().toTypedArray()
        val targetsToDelIds = taskTemplatesToDeleteQuery.toList().map {
            it.targets.toList().map { target -> target.entityId }
        }.flatten().toTypedArray()
        dbEvaluationTemplate.tasks.removeAll(taskTemplatesToDeleteQuery)
        DbHint.all().toList().filter { hintsToDelIds.contains(it.entityId) }.forEach { it.delete() }
        DbTaskTemplateTarget.all().toList().filter { targetsToDelIds.contains(it.entityId) }.forEach { it.delete() }

        /* 2. Delete task groups. */
        val taskGroups = apiEvaluationTemplate.taskGroups.map { it.name }.toTypedArray()
        dbEvaluationTemplate.taskGroups.removeAll(
            DbTaskGroup.query(DbTaskGroup::evaluation eq dbEvaluationTemplate and not(DbTaskGroup::name.containsIn(*taskGroups)))
        )

        /* 3. Delete task types — now safe, no task group references them. */
        val taskTypes = apiEvaluationTemplate.taskTypes.map { it.name }.toTypedArray()
        val taskTypesToDeleteQuery = DbTaskType.query(DbTaskType::evaluation eq dbEvaluationTemplate and not(DbTaskType::name.containsIn(*taskTypes)))
        val configuredOptionsToDelIds = taskTypesToDeleteQuery.toList().map {
            it.configurations.toList().map { opt -> opt.entityId }
        }.flatten().toTypedArray()
        DbConfiguredOption.all().toList().filter { configuredOptionsToDelIds.contains(it.entityId) }.forEach { it.delete() }
        dbEvaluationTemplate.taskTypes.removeAll(taskTypesToDeleteQuery)

        /* Updates/additions in forward dependency order so references can be resolved. */

        /* 4. Update task types. */
        for (apiTaskType in apiEvaluationTemplate.taskTypes) {
            validateSubmissionConfiguration(apiTaskType)
            val taskType =
                DbTaskType.findOrNew(DbTaskType.query((DbTaskType::name eq apiTaskType.name) and (DbTaskType::evaluation eq dbEvaluationTemplate))) {
                    this.name = apiTaskType.name
                }
            taskType.duration = apiTaskType.duration
            taskType.score = apiTaskType.scoreOption.toDb()
            taskType.target = apiTaskType.targetOption.toDb()
            taskType.hints.clear()
            taskType.hints.addAll(apiTaskType.hintOptions.map { it.toDb() })
            taskType.submission.clear()
            taskType.submission.addAll(apiTaskType.submissionOptions.map { it.toDb() })
            taskType.options.clear()
            taskType.options.addAll(apiTaskType.taskOptions.map { it.toDb() })
            taskType.configurations.clear()
            taskType.configurations.addAll(Parameters.normalizeLegacyKeys(apiTaskType.configuration).entries.map {
                if (!it.key.contains(".") || it.key.split(".").size != 2) {
                    throw IllegalArgumentException("Type Configurations must be in the form of DOMAIN.KEY, but ${it.key} given")
                }
                DbConfiguredOption.new {
                    this.key = it.key
                    this.value = it.value
                }
            })
            if (taskType.isNew) {
                dbEvaluationTemplate.taskTypes.add(taskType)
            }
        }

        /* 5. Update task groups. */
        for (apiTaskGroup in apiEvaluationTemplate.taskGroups) {
            val taskGroup =
                DbTaskGroup.findOrNew(DbTaskGroup.query((DbTaskGroup::name eq apiTaskGroup.name) and (DbTaskGroup::evaluation eq dbEvaluationTemplate))) {
                    this.name = apiTaskGroup.name
                }
            if (taskGroup.getSafe(DbTaskGroup::type)?.name != apiTaskGroup.type) {
                taskGroup.type =
                    DbTaskType.query((DbTaskType::name eq apiTaskGroup.type) and (DbTaskType::evaluation eq dbEvaluationTemplate))
                        .firstOrNull()
                        ?: throw IllegalArgumentException("Unknown task type ${apiTaskGroup.type} for task group ${apiTaskGroup.name} in evaluation ${apiEvaluationTemplate.id}.")
            }
            if (taskGroup.isNew) {
                dbEvaluationTemplate.taskGroups.add(taskGroup)
            }
        }

        /* 6. Update task templates: remaining tasks. */
        apiEvaluationTemplate.tasks.forEachIndexed { idx, apiTask ->
            val task = if (apiTask.id != null) {
                dbEvaluationTemplate.tasks.filter { it.id eq apiTask.id }.firstOrNull()
                    ?: throw IllegalArgumentException("Unknown task ${apiTask.id} for evaluation ${apiEvaluationTemplate.id}.")
            } else {
                val t = DbTaskTemplate.new()
                dbEvaluationTemplate.tasks.add(t)
                t
            }

            /* Update parameters that do no require lookup. */
            task.name = apiTask.name
            task.duration = apiTask.duration
            task.comment = apiTask.comment
            task.idx = idx

            /* Conditional updating of parameters that do!. */
            if (task.isNew || task.collection.id != apiTask.collectionId) {
                try {
                    task.collection =
                        DbMediaCollection.query(DbMediaCollection::id eq apiTask.collectionId)
                            .first()
                }catch(ex: NoSuchElementException){
                    throw IllegalArgumentException("The provided collection could not be found. CollectionId: ${apiTask.collectionId}")
                }
            }

            if (task.isNew || task.taskGroup.name != apiTask.taskGroup) {
                task.taskGroup = DbTaskGroup.query(
                    (DbTaskGroup::name eq apiTask.taskGroup) and (DbTaskGroup::evaluation eq dbEvaluationTemplate)
                ).firstOrNull() ?: throw IllegalArgumentException("Unknown task group '${apiTask.taskGroup}' for evaluation ${apiEvaluationTemplate.id}.")
            }

            /* Update task targets. */
            task.targets.clear()
            for (target in apiTask.targets) {
                /* Resolve the media item first: its frame rate is required to convert frame-based time units to milliseconds. */
                val targetItem = if (target.type == ApiTargetType.TEXT) null else target.target?.let { id ->
                    DbMediaItem.query(DbMediaItem::id eq id).firstOrNull()
                        ?: throw IllegalArgumentException("Unknown media item $id for target of task '${apiTask.name}'.")
                }
                task.targets.add(DbTaskTemplateTarget.new {
                    this.type = target.type.toDb()
                    when (target.type) {
                        ApiTargetType.TEXT -> this.text = target.target
                        else -> this.item = targetItem
                    }
                    this.start = target.range?.start?.toTemporalPoint(targetItem?.fps ?: 0.0f)?.toMilliseconds()
                    this.end = target.range?.end?.toTemporalPoint(targetItem?.fps ?: 0.0f)?.toMilliseconds()
                })
            }

            /* Update task hints. */
            task.hints.clear()
            for (hint in apiTask.hints) {
                task.hints.add(DbHint.new {
                    this.type = hint.type.toDb()
                    this.item =
                        hint.item?.let {
                            DbMediaItem.query(DbMediaItem::id eq hint.item.mediaItemId).firstOrNull()
                                ?: throw IllegalArgumentException("Unknown media item ${hint.item.mediaItemId} for hint of task '${apiTask.name}'.")
                        }
                    this.text = hint.description

                    this.path = hint.path
                    this.start = hint.start
                    this.end = hint.end
                    this.temporalRangeStart = hint.range?.start?.toTemporalPoint(item?.fps ?: 0.0f)?.toMilliseconds()
                    this.temporalRangeEnd = hint.range?.end?.toTemporalPoint(item?.fps ?: 0.0f)?.toMilliseconds()
                })
            }
        }


        /* Update team information. */
        validateTeamMembership(apiEvaluationTemplate.teams)
        val teamIds = apiEvaluationTemplate.teams.map { it.id }.toTypedArray()
        dbEvaluationTemplate.teams.removeAll(
            DbTeam.query(
                DbTeam::evaluation eq dbEvaluationTemplate and not(
                    DbTeam::id.containsIn(
                        *teamIds
                    )
                )
            )
        )
        for (apiTeam in apiEvaluationTemplate.teams) {
            val team = if (apiTeam.id != null) {
                dbEvaluationTemplate.teams.filter { it.id eq apiTeam.id }.firstOrNull()
                    ?: throw IllegalArgumentException("Unknown team ${apiTeam.id} for evaluation ${apiEvaluationTemplate.id}.")
            } else {
                val t = DbTeam.new()
                dbEvaluationTemplate.teams.add(t) /* Establish new relationship. */
                t
            }

            team.name = apiTeam.name ?: throw IllegalArgumentException("Team name must be specified.")
            team.color = apiTeam.color ?: throw IllegalArgumentException("Team colour must be specified.")

            /* Process logo data. */
            val logoData = apiTeam.logoStream()
            if (logoData != null) {
                team.logo = logoData
            }

            /* Make association with users. */
            val userIds = apiTeam.users.map { it.id }.toTypedArray()
            team.users.removeAll(DbUser.query(not(DbUser::id.containsIn(*userIds))))
            for (userId in userIds) {
                val user = DbUser.filter { it.id eq userId }.firstOrNull()
                    ?: throw IllegalArgumentException("Unknown user $userId for evaluation ${apiEvaluationTemplate.id}.")
                if (!team.users.contains(user)) {
                    team.users.add(user)
                }
            }
        }

        /* Update teamGroup information */
        val teamGroupIds = apiEvaluationTemplate.teamGroups.map { it.id }.toTypedArray()
        dbEvaluationTemplate.teamGroups.removeAll(
            DbTeamGroup.query(
                DbTeamGroup::evaluation eq dbEvaluationTemplate and not(
                    DbTeamGroup::id.containsIn(*teamGroupIds)
                )
            )
        )

        for (apiTeamGroup in apiEvaluationTemplate.teamGroups) {
            val teamGroup = if (apiTeamGroup.id != null) {
                dbEvaluationTemplate.teamGroups.filter { it.id eq apiTeamGroup.id }.firstOrNull()
                    ?: throw IllegalArgumentException("Unknown team group ${apiTeamGroup.id} for evaluation ${apiEvaluationTemplate.id}.")
            } else {
                val tg = DbTeamGroup.new()
                dbEvaluationTemplate.teamGroups.add(tg)
                tg
            }
            teamGroup.name = apiTeamGroup.name ?: throw IllegalArgumentException("Team group name must be specified.")
            teamGroup.defaultAggregator = apiTeamGroup.aggregation.toDb()

            /* Resolve teams within this template: by ID if possible, otherwise by name (e.g., for teams that were created in the same request). */
            teamGroup.teams.clear()
            for (apiTeam in apiTeamGroup.teams) {
                val team = apiTeam.id?.let { id -> dbEvaluationTemplate.teams.filter { it.id eq id }.firstOrNull() }
                    ?: apiTeam.name?.trim()?.let { name -> dbEvaluationTemplate.teams.filter { it.name eq name }.firstOrNull() }
                    ?: throw IllegalArgumentException("Unknown team ${apiTeam.name ?: apiTeam.id} in team group ${apiTeamGroup.name} for evaluation ${apiEvaluationTemplate.id}.")
                if (!teamGroup.teams.contains(team)) {
                    teamGroup.teams.add(team)
                }
            }

            /* Establish relationship if entry is new. */
            if (teamGroup.isNew) {
                dbEvaluationTemplate.teamGroups.add(teamGroup)
            }
        }

        /* Update judge information */
        val judgeIds = apiEvaluationTemplate.judges.toTypedArray()
        dbEvaluationTemplate.judges.removeAll(DbUser.query(not(DbUser::id.containsIn(*judgeIds))))
        for (userId in judgeIds) {
            val user = DbUser.filter { it.id eq userId }.firstOrNull()
                ?: throw IllegalArgumentException("Unknown judge user $userId for evaluation ${apiEvaluationTemplate.id}.")
            if (!dbEvaluationTemplate.judges.contains(user)) {
                dbEvaluationTemplate.judges.add(user)
            }
        }

        /* Update viewer information */
        val viewerIds = apiEvaluationTemplate.viewers.toTypedArray()
        dbEvaluationTemplate.viewers.removeAll(DbUser.query(not(DbUser::id.containsIn(*viewerIds))))
        for (userId in viewerIds){
            val user = DbUser.filter{it.id eq userId}.firstOrNull()
                ?: throw IllegalArgumentException("Unknown viewer user $userId for evaluation ${apiEvaluationTemplate.id}.")
            if( !(dbEvaluationTemplate.viewers.contains(user))){
                dbEvaluationTemplate.viewers.add(user)
            }
        }
    }

    /**
     * Creates a copy of an existing [DbEvaluationTemplate]
     */
    @Throws(IllegalArgumentException::class)
    fun copyTemplate(templateId: TemplateId): ApiEvaluationTemplate {
        val existing = getDbTemplate(templateId) ?: throw IllegalArgumentException("Template not found with id $templateId")

        val copy = this.store.transactional { copyTemplate(existing) }

        return getTemplate(copy)!!
    }

    /**
     * Creates a copy of an existing [DbEvaluationTemplate]
     */
    fun copyTemplate(dbEvaluationTemplate: DbEvaluationTemplate): TemplateId {
        val apiTemplate = dbEvaluationTemplate.toApi()
        return createFromApi(apiTemplate, "${apiTemplate.name} (copy)").templateId
    }

    /**
     * Imports an [ApiEvaluationTemplate] (e.g. read from an exported JSON file) as a new, independent [DbEvaluationTemplate].
     *
     * All IDs contained in the [ApiEvaluationTemplate] (template, tasks, teams, team groups) are discarded and
     * new entities are created. Everything happens in a single transaction, i.e., if the import fails, nothing is created.
     *
     * @param apiTemplate The [ApiEvaluationTemplate] to import.
     * @param name Optional name for the new template. Defaults to the name of the [apiTemplate].
     * @return The imported [ApiEvaluationTemplate].
     */
    @Throws(IllegalArgumentException::class)
    fun importTemplate(apiTemplate: ApiEvaluationTemplate, name: String? = null): ApiEvaluationTemplate {
        val id = this.store.transactional { createFromApi(apiTemplate, name ?: apiTemplate.name).templateId }
        return getTemplate(id)!!
    }

    /**
     * Creates a new [DbEvaluationTemplate] from an [ApiEvaluationTemplate], creating new entities for tasks, teams and team groups.
     * Team logos are carried over if they are part of the [ApiEvaluationTemplate] or if the referenced team still exists.
     *
     * Requires a transaction context.
     */
    private fun createFromApi(apiTemplate: ApiEvaluationTemplate, name: String): DbEvaluationTemplate {
        val newTemplate = DbEvaluationTemplate.new {
            this.instance = false
            this.name = name
            this.description = apiTemplate.description
            this.created = DateTime.now()
            this.modified = DateTime.now()
        }

        /* All IDs are dropped so that new entities are created. Team groups reference their teams by name, which is resolved within the new template. */
        val oldTeamNames = apiTemplate.teams.associate { it.id to it.name }
        val withoutIds = apiTemplate.copy(
            id = newTemplate.templateId,
            name = name,
            tasks = apiTemplate.tasks.map { it.copy(id = null) },
            teams = apiTemplate.teams.map { team ->
                team.copy(id = null, logoData = team.logoData ?: team.id?.let { teamId ->
                    getTeamLogo(teamId)?.use { Base64.getEncoder().encodeToString(it.readAllBytes()) }
                })
            },
            teamGroups = apiTemplate.teamGroups.map { group ->
                group.copy(id = null, teams = group.teams.map { team -> ApiTeam(id = null, name = oldTeamNames[team.id] ?: team.name) })
            }
        )
        updateTemplate(newTemplate, withoutIds)
        return newTemplate
    }

    fun prepareTemplate(templateId: TemplateId, cache: CacheManager) = this.store.transactional (true) {

        val template = getDbTemplate(templateId) ?: throw IllegalArgumentException("Template with id '$templateId' not found")

        val segmentTasks = template.getAllVideos()
        val await = segmentTasks.map {source ->

            when(source) {
                is DbEvaluationTemplate.VideoSource.ItemSource -> {
                    val item = source.item
                    val path = item.pathToOriginal()
                    if (!Files.exists(path)) {
                        throw IllegalStateException("Required media file $path not found for item ${item.name}.")
                    }

                    cache.asyncPreviewVideo(item, source.range.start.toMilliseconds(), source.range.end.toMilliseconds())
                }
                is DbEvaluationTemplate.VideoSource.PathSource -> {
                    val path = DRES.EXTERNAL_ROOT.resolve(source.path)
                    if (!Files.exists(path)) {
                        throw IllegalStateException("Required media file $path not found.")
                    }

                    cache.asyncPreviewVideo(path, source.range.start.toMilliseconds(), source.range.end.toMilliseconds())
                }
            }
        }

        println("start rendering ${segmentTasks.size} videos")

        await.all {
            try {
                val result = it.get(3, TimeUnit.MINUTES)
                println("completed rendering of $result")
                true
            } catch (e: Throwable) {
                throw IllegalStateException("Required media file could not be prepared: ${e.message}")
            }
        }


    }

}
