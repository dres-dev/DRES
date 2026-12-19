package dev.dres.data.model.run

import dev.dres.api.rest.types.evaluation.ApiHintVisibility
import dev.dres.api.rest.types.evaluation.ApiResultVisibility
import dev.dres.api.rest.types.template.ApiEvaluationTemplate
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.run.interfaces.EvaluationRun
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.run.interfaces.Run
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.util.findById

/**
 * An abstract [Run] implementation that can be used by different subtypes.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
abstract class AbstractEvaluation(protected val store: TransientEntityStore, evaluation: DbEvaluation): EvaluationRun {

    /** The internal [xdId] of this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is kept in memory.
     */
    private val xdId = this.store.transactional (true) { evaluation.xdId }

    /** The [EvaluationId] of this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is kept in memory.
     */
    override val id: EvaluationId = this.store.transactional (true) { evaluation.id }

    /** The name of this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is kept in memory. *
     */
    override val name: String = this.store.transactional (true) {  evaluation.name }

    /** The [DbEvaluationTemplate] used by this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is stored in memory.
     */
    override val template: ApiEvaluationTemplate = this.store.transactional (true) { evaluation.template.toApi() }

    /**
     * Accessor for the [DbEvaluation] underpinning this [AbstractEvaluation]
     */
    internal val dbEvaluation: DbEvaluation
        get() = DbEvaluation.findById(this.xdId)

    /** Timestamp of when this [AbstractEvaluation] was started. */
    override var started: Long?
        get() = this.store.transactional (true) { this.dbEvaluation.started }
        protected set(value) {
            this.dbEvaluation.started = value
        }

    /** Timestamp of when this [AbstractEvaluation] was ended. */
    override var ended: Long?
        get() = this.store.transactional (true) { this.dbEvaluation.ended }
        protected set(value) {
            this.dbEvaluation.ended = value
        }

    /** Flag indicating that participants can also use the viewer for this [DbEvaluation]. */
    override var participantCanView: Boolean
        get() = this.store.transactional (true) { this.dbEvaluation.participantCanView }
        internal set(value) { this.dbEvaluation.participantCanView = value}

    /** Which results participants may see. */
    override val resultVisibility: ApiResultVisibility
        get() = this.store.transactional(true) { this.dbEvaluation.resultVisibility() }

    /** Whether participants may see the task queries. */
    override val hintVisibility: ApiHintVisibility
        get() = this.store.transactional(true) { this.dbEvaluation.hintVisibility() }

    /** Maximum viewer sessions per participant user; 0 means unlimited. */
    override val limitViewersPerUser: Int
        get() = this.store.transactional(true) { this.dbEvaluation.limitViewersPerUser }

    /** Maximum viewer sessions per team; 0 means unlimited. */
    override val limitViewersPerTeam: Int
        get() = this.store.transactional(true) { this.dbEvaluation.limitViewersPerTeam }

    override fun setVisibility(results: ApiResultVisibility, hints: ApiHintVisibility) {
        this.dbEvaluation.setVisibility(results, hints)
    }

    override fun setViewerLimits(perUser: Int, perTeam: Int) {
        this.dbEvaluation.setViewerLimits(perUser, perTeam)
    }


    /** Flag indicating that tasks can be repeated.*/
    override var allowRepeatedTasks: Boolean
        get() = this.store.transactional (true) { this.dbEvaluation.allowRepeatedTasks }
        internal set(value) { this.dbEvaluation.allowRepeatedTasks = value}


    /** A fixed limit on submission previews. */
    override var limitSubmissionPreviews: Int
        get() = this.store.transactional (true) { this.dbEvaluation.limitSubmissionPreviews }
        internal set(value) {this.dbEvaluation.limitSubmissionPreviews = value}


    /**
     * Starts this [AbstractEvaluation].
     */
    override fun start() {
        if (this.hasStarted) {
            throw IllegalStateException("Run has already been started.")
        }
        this.store.transactional {
            this.started = System.currentTimeMillis()
        }
    }

    /**
     * Ends this [AbstractEvaluation].
     */
    override fun end() {
        this.store.transactional {
            if (!this.isRunning) {
                this.started = System.currentTimeMillis()
            }
            this.ended = System.currentTimeMillis()
        }
    }

    /**
     * Re-activates this [AbstractEvaluation]
     */
    override fun reactivate() {
        this.store.transactional {
            if (this.ended == null) {
                throw IllegalStateException("Run has not yet ended.")
            }
            this.ended = null
        }
    }
}