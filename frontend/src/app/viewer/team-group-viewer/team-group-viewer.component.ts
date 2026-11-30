import { ChangeDetectionStrategy, Component, Input, OnInit } from '@angular/core';
import { CommonModule } from '@angular/common';
import { EMPTY, Observable, catchError, combineLatest, map, of, retry } from 'rxjs';
import { ApiEvaluationInfo, ApiEvaluationState, ApiTeamAggregatorType, EvaluationScoresService } from '../../../../openapi';
import { MatTooltipModule } from '@angular/material/tooltip';
import { VIEWER_SCORE_UPDATE_TYPES, ViewerRefreshEvent, viewerData } from '../viewer-refresh';

/** A team group together with the names of its member teams. */
interface RankedTeamGroup {
  id: string;
  name: string;
  aggregation: ApiTeamAggregatorType;
  value: number;
  rank: number;
  members: string[];
}

/**
 * Displays the aggregated values of the run's team groups.
 *
 * Groups aggregate the scores of their member teams on the server, so the values here are the same ones a judge sees;
 * the member names are only resolved locally for display. Groups are shown best first, which means descending for every
 * aggregator except {@link ApiTeamAggregatorType.MIN}, where the lowest value wins.
 */
@Component({
  selector: 'app-team-group-viewer',
  templateUrl: './team-group-viewer.component.html',
  styleUrls: ['./team-group-viewer.component.scss'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [CommonModule, MatTooltipModule],
})
export class TeamGroupViewerComponent implements OnInit {
  @Input() info: Observable<ApiEvaluationInfo>;
  @Input() state: Observable<ApiEvaluationState>;
  @Input() refreshEvents: Observable<ViewerRefreshEvent> = EMPTY;
  @Input() reconnected: Observable<void> = EMPTY;

  /** Renders the compact tile layout instead of the list. */
  @Input() compact = false;

  groups$: Observable<RankedTeamGroup[]>;

  constructor(private scoresService: EvaluationScoresService) {}

  ngOnInit(): void {
    const values$ = viewerData(
      this.state,
      this.refreshEvents,
      this.reconnected,
      VIEWER_SCORE_UPDATE_TYPES,
      'team-groups',
      (evaluationId) =>
        this.scoresService.getApiV2ScoreEvaluationByEvaluationIdTeamGroupList(evaluationId).pipe(
          retry(3),
          catchError(() => of([]))
        )
    );

    this.groups$ = combineLatest([values$, this.info]).pipe(
      map(([values, info]) => {
        if (!values || !info) return [];
        const names = new Map<string, string>((info.teams || []).map((team) => [team.id as string, team.name as string]));
        const ranked = values.map((group) => ({
          id: group.id,
          name: group.name,
          aggregation: group.aggregation,
          value: group.value,
          rank: 0,
          members: (group.teams || []).map((member) => names.get(member.teamId) ?? member.teamId),
        }));
        ranked.sort((a, b) =>
          a.aggregation === ApiTeamAggregatorType.MIN ? a.value - b.value : b.value - a.value || a.name.localeCompare(b.name)
        );
        ranked.forEach((group, index) => (group.rank = index + 1));
        return ranked;
      })
    );
  }

  /** Formats an aggregation for display, since the enum value alone does not say what the number means. */
  public aggregationLabel(aggregation: ApiTeamAggregatorType): string {
    switch (aggregation) {
      case ApiTeamAggregatorType.MIN:
        return 'lowest team';
      case ApiTeamAggregatorType.MAX:
        return 'best team';
      case ApiTeamAggregatorType.SUM:
        return 'team sum';
      case ApiTeamAggregatorType.MEAN:
        return 'team mean';
      default:
        return 'last team';
    }
  }

  public trackById = (_: number, group: RankedTeamGroup) => group.id;
}
