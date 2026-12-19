import { Component, OnDestroy } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { BehaviorSubject, combineLatest, EMPTY, Observable, of, Subscription } from 'rxjs';
import { catchError, combineLatestWith, filter, map, shareReplay, switchMap, tap } from 'rxjs/operators';
import {
  ApexAxisChartSeries,
  ApexChart,
  ApexLegend,
  ApexNoData,
  ApexStroke,
  ApexTheme,
  ApexTitleSubtitle,
  ApexXAxis,
  ApexYAxis,
} from 'ng-apexcharts';
import { ApiEvaluationInfo, ApiScoreSeries, EvaluationScoresService, EvaluationService } from '../../../../openapi';
import { WebSocketService } from '../../services/websocket.service';
import { PollCadence } from '../../services/poll-cadence';

@Component({
  selector: 'app-score-history',
  templateUrl: './run-score-history.component.html',
  styleUrls: ['./run-score-history.component.scss'],
  standalone: false,
})
export class RunScoreHistoryComponent implements OnDestroy {
  /** Names of the series that can be plotted: the run's scoreboards and its team groups. */
  public scoreboards: Observable<string[]>;
  /** Title for the time series graph. */
  public title: Observable<ApexTitleSubtitle>;
  /** Run information for the current run ID. */
  public runInfo: Observable<ApiEvaluationInfo>;
  /** Time series data. */
  public series: Observable<ApexAxisChartSeries>;
  /** The currently selected scoreboard. */
  public selectedScoreboard: string = null;
  chart = {
    type: 'line',
    width: '100%',
    height: 700,
    zoom: {
      type: 'x',
      enabled: true,
      autoScaleYaxis: true,
    },
    toolbar: {
      autoSelected: 'zoom',
      export: {
        csv: {
          headerCategory: 'Submission Timestamp',
          dateFormatter(timestamp) {
            const date = new Date(timestamp);
            return (
              date.getUTCFullYear().toString().padStart(4, '0') +
              '-' +
              (date.getUTCMonth() + 1).toString().padStart(2, '0') +
              '-' +
              date.getUTCDate().toString().padStart(2, '0') +
              'T' +
              date.getUTCHours().toString().padStart(2, '0') +
              ':' +
              date.getUTCMinutes().toString().padStart(2, '0') +
              ':' +
              date.getUTCSeconds().toString().padStart(2, '0') +
              '.' +
              date.getUTCMilliseconds().toString().padStart(3, '0') +
              'Z'
            );
          },
        },
      },
    },
  } as ApexChart;
  stroke: ApexStroke = {
    width: 5,
    curve: 'straight',
  } as ApexStroke;
  xaxis: ApexXAxis = {
    type: 'datetime',
    labels: {
      show: true,
    },
    title: {
      text: 'Time',
    },
  } as ApexXAxis;
  yaxis: ApexYAxis = {
    showForNullSeries: false,
    decimalsInFloat: 2,
    title: {
      text: 'Score',
    },
  } as ApexYAxis;
  legend: ApexLegend = {
    position: 'right',
    horizontalAlign: 'left',
    showForSingleSeries: false,
  } as ApexLegend;
  theme: ApexTheme = {
    mode: 'dark',
  } as ApexTheme;
  noData: ApexNoData = {
    text: 'No data!',
  };
  /** Run ID displayed by the current {@link RunScoreHistoryComponent}. */
  private runId: Observable<string>;

  /** The series currently plotted; issuing a value reloads it. */
  private readonly selection = new BehaviorSubject<string>(null);
  private readonly pollCadence = new PollCadence(this.webSocketService, 'score-history');
  private readonly subscription = new Subscription();

  constructor(
    private router: Router,
    private activeRoute: ActivatedRoute,
    private runService: EvaluationService,
    private scoreService: EvaluationScoresService,
    private webSocketService: WebSocketService
  ) {
    /* Information about current run. */
    this.runId = this.activeRoute.params.pipe(map((a) => a.runId));
    this.runInfo = this.runId.pipe(
      switchMap((runId) =>
        this.runService.getApiV2EvaluationByEvaluationIdInfo(runId).pipe(
          catchError((err) => {
            if (err.status === 404) {
              this.router.navigate(['/template/list']);
            }
            return of(null);
          }),
          filter((q) => q != null)
        )
      ),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    this.title = this.runInfo.pipe(
      map((i) => {
        return {
          text: `Score development for ${i.name}.`,
          align: 'center',
          style: {
            fontSize: '28px',
          },
        } as ApexTitleSubtitle;
      })
    );

    /* Plottable series of the current run. Team groups come from the same list, since they are served as series too. */
    this.scoreboards = this.runId.pipe(
      switchMap((runId) =>
        combineLatest([
          this.scoreService.getApiV2EvaluationByEvaluationIdScoreboardList(runId).pipe(catchError(() => of([]))),
          this.runService.getApiV2EvaluationByEvaluationIdInfo(runId).pipe(catchError(() => of(null))),
        ]).pipe(
          map(([scoreboards, info]) => {
            const groups = (info?.teamGroups ?? []).map((group) => group.name);
            return [...groups, ...scoreboards.filter((name) => !groups.includes(name))];
          })
        )
      ),
      tap((names) => {
        if (names.length > 0 && this.selectedScoreboard == null) {
          this.onSelect(names[0]);
        }
      }),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    /* The series are re-read while the page is open, so a running evaluation grows instead of freezing. */
    this.series = this.selection.pipe(
      filter((name) => !!name),
      combineLatestWith(this.runId),
      switchMap(([scoreboard, runId]) =>
        this.webSocketService.fallbackPolling().pipe(
          switchMap(() =>
            this.scoreService.getApiV2ScoreEvaluationByEvaluationIdSeriesByScoreboard(runId, scoreboard).pipe(
              tap((answerSeries) => this.pollCadence.observe(answerSeries)),
              catchError((err) => {
                if (err.status === 404) {
                  this.router.navigate(['/template/list']);
                }
                return of([]);
              })
            )
          )
        )
      ),
      combineLatestWith(this.runInfo),
      map(([answerSeries, info]) => this.toChartSeries(answerSeries, info))
    );

    this.subscription.add(this.scoreboards.subscribe());
  }

  /** Selects the series to plot. */
  public onSelect(name: string) {
    this.selectedScoreboard = name;
    this.selection.next(name);
  }

  ngOnDestroy(): void {
    this.subscription.unsubscribe();
  }

  /**
   * Turns the raw series into chart data, naming groups by their group name and teams by their team name.
   *
   * The backend reports the aggregate id in the series' `team` field, so a group id is looked up in the run's groups
   * first; only then is a team assumed.
   */
  private toChartSeries(answerSeries: ApiScoreSeries[], info: ApiEvaluationInfo | null): ApexAxisChartSeries {
    if (!answerSeries || answerSeries.length === 0) {
      return [];
    }
    const groups = new Map((info?.teamGroups ?? []).map((group) => [group.id, group]));
    const teams = new Map((info?.teams ?? []).map((team) => [team.id, team]));

    return answerSeries.map((entry) => {
      const group = groups.get(entry.team);
      const members = (group?.teams ?? []).map((id) => teams.get(id)).filter((team) => !!team);
      const name = group?.name ?? teams.get(entry.team)?.name ?? entry.team;
      const color = members[0]?.color;
      return {
        name,
        data: (entry.points ?? []).map((point) => ({
          x: point.timestamp,
          y: point.score,
          ...(color ? { strokeColor: color, fillColor: color } : {}),
        })),
      };
    });
  }
}
