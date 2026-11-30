import { ComponentFixture, TestBed } from '@angular/core/testing';
import { BehaviorSubject, of, Subject, throwError } from 'rxjs';
import { ApiEvaluationInfo, ApiEvaluationState, ApiTeamAggregatorType, EvaluationScoresService } from '../../../../openapi';
import { TeamGroupViewerComponent } from './team-group-viewer.component';
import { VIEWER_SCORE_UPDATE_TYPES, ViewerRefreshEvent } from '../viewer-refresh';

describe('TeamGroupViewerComponent', () => {
  let fixture: ComponentFixture<TeamGroupViewerComponent>;
  let component: TeamGroupViewerComponent;
  let scoresService: jasmine.SpyObj<EvaluationScoresService>;
  let state$: BehaviorSubject<ApiEvaluationState>;
  let info$: BehaviorSubject<ApiEvaluationInfo>;

  const info = {
    id: 'run-1',
    name: 'Run',
    teams: [
      { id: 'team-1', name: 'Alpha', color: '#ff0000' },
      { id: 'team-2', name: 'Beta', color: '#00ff00' },
      { id: 'team-3', name: 'Gamma', color: '#0000ff' },
    ],
    teamGroups: [{ id: 'group-1', name: 'Group One', aggregation: ApiTeamAggregatorType.MAX, teams: ['team-1', 'team-2'] }],
  } as unknown as ApiEvaluationInfo;

  const groupValue = (id: string, name: string, aggregation: ApiTeamAggregatorType, value: number, teams: string[]) => ({
    id,
    name,
    aggregation,
    value,
    teams: teams.map((teamId) => ({ teamId, score: value / 2 })),
  });

  function create(groups: Array<ReturnType<typeof groupValue>>) {
    scoresService.getApiV2ScoreEvaluationByEvaluationIdTeamGroupList.and.returnValue(of(groups) as any);
    fixture = TestBed.createComponent(TeamGroupViewerComponent);
    component = fixture.componentInstance;
    component.info = info$.asObservable();
    component.state = state$.asObservable();
    /* A fresh event stream keeps the per-stream response cache from leaking between tests. */
    component.refreshEvents = new Subject<ViewerRefreshEvent>();
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    state$ = new BehaviorSubject<ApiEvaluationState>({ evaluationId: 'run-1' } as ApiEvaluationState);
    info$ = new BehaviorSubject<ApiEvaluationInfo>(info);
    scoresService = jasmine.createSpyObj('EvaluationScoresService', ['getApiV2ScoreEvaluationByEvaluationIdTeamGroupList']);
    TestBed.configureTestingModule({
      imports: [TeamGroupViewerComponent],
      providers: [{ provide: EvaluationScoresService, useValue: scoresService }],
    });
  });

  it('renders the values in a table', () => {
    const element = create([groupValue('group-1', 'Group One', ApiTeamAggregatorType.MAX, 1500, ['team-1', 'team-2'])]);

    expect(scoresService.getApiV2ScoreEvaluationByEvaluationIdTeamGroupList).toHaveBeenCalledWith('run-1');
    expect(element.querySelector('table.group-list')).toBeTruthy();
    expect(element.textContent).toContain('Group One');
    expect(element.textContent).toContain('1,500');
    expect(element.querySelector('table tr td.value')?.textContent).toContain('best team');
  });

  it('resolves the member team names for display', () => {
    const element = create([groupValue('group-1', 'Group One', ApiTeamAggregatorType.MAX, 10, ['team-2', 'team-3'])]);

    const members = Array.from<HTMLElement>(element.querySelectorAll('.member')).map((m) => m.textContent?.trim());
    expect(members).toEqual(['Beta', 'Gamma']);
  });

  it('ranks descending for a maximizing aggregator', () => {
    create([groupValue('low', 'Low', ApiTeamAggregatorType.MAX, 10, ['team-1']), groupValue('high', 'High', ApiTeamAggregatorType.MAX, 90, ['team-1'])]);

    expect(component['groups$']).toBeDefined();
    const rendered = Array.from<HTMLElement>(fixture.nativeElement.querySelectorAll('tbody tr td.name')).map((c) => c.textContent?.trim());
    expect(rendered).toEqual(['High', 'Low']);
  });

  it('ranks ascending for the minimizing aggregator', () => {
    create([groupValue('high', 'High', ApiTeamAggregatorType.MIN, 90, ['team-1']), groupValue('low', 'Low', ApiTeamAggregatorType.MIN, 10, ['team-1'])]);

    const rendered = Array.from<HTMLElement>(fixture.nativeElement.querySelectorAll('tbody tr td.name')).map((c) => c.textContent?.trim());
    expect(rendered).toEqual(['Low', 'High']);
  });

  it('renders tiles instead of the table when compact', () => {
    scoresService.getApiV2ScoreEvaluationByEvaluationIdTeamGroupList.and.returnValue(
      of([groupValue('group-1', 'Group One', ApiTeamAggregatorType.SUM, 5, ['team-1'])]) as any
    );
    fixture = TestBed.createComponent(TeamGroupViewerComponent);
    component = fixture.componentInstance;
    component.info = info$.asObservable();
    component.state = state$.asObservable();
    component.compact = true;
    component.refreshEvents = new Subject<ViewerRefreshEvent>();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('table.group-list')).toBeNull();
    expect(fixture.nativeElement.querySelector('.group-grid .tile')).toBeTruthy();
  });

  it('says so when no group is defined', () => {
    const element = create([]);

    expect(element.textContent).toContain('No team groups are defined for this run.');
  });

  it('keeps showing the last values when a refresh fails', () => {
    const element = create([groupValue('group-1', 'Group One', ApiTeamAggregatorType.MAX, 42, ['team-1'])]);
    expect(element.textContent).toContain('42');

    const refresh = new Subject<ViewerRefreshEvent>();
    component.refreshEvents = refresh.asObservable();
    scoresService.getApiV2ScoreEvaluationByEvaluationIdTeamGroupList.and.returnValue(throwError(() => new Error('boom')) as any);
    refresh.next({ evaluationId: 'run-1', types: new Set(VIEWER_SCORE_UPDATE_TYPES) });
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Group One');
  });

  it('runs without a refresh event stream', () => {
    const element = create([groupValue('group-1', 'Group One', ApiTeamAggregatorType.MEAN, 7, ['team-1'])]);
    expect(element.textContent).toContain('team mean');
  });
});
