import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { of } from 'rxjs';
import {
  ApiHintOption,
  ApiScoreOption,
  ApiSubmissionOption,
  ApiSubmissionOptionSpec,
  ApiSubmissionParameterType,
  ApiTargetOption,
  ApiTaskType,
  TemplateService,
} from '../../../../../../openapi';
import { CreateTaskTypeDialogComponent } from './create-task-type-dialog.component';
import { TemplateBuilderComponentsModule } from '../template-builder-components.module';

/**
 * Tests the declared parameter controls of the task type dialog.
 *
 * A declared parameter is one the backend describes: label, type, bounds and default. Before that existed, every
 * parameter had to be typed blind into a free key/value table.
 */
describe('CreateTaskTypeDialogComponent declared parameters', () => {
  let fixture: ComponentFixture<CreateTaskTypeDialogComponent>;
  let component: CreateTaskTypeDialogComponent;
  let templateService: jasmine.SpyObj<TemplateService>;

  const spec: ApiSubmissionOptionSpec = {
    option: ApiSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM,
    description: 'Only counts one correct answer per item and team.',
    parameters: [
      {
        name: 'limit',
        label: 'Limit',
        description: 'How many correct answers per item are accepted.',
        type: ApiSubmissionParameterType.INTEGER,
        default: '1',
        minimum: 1,
        maximum: 9999,
        unit: null,
        rangeDescription: 'a whole number between 1 and 9999',
      },
    ],
  };

  function build(taskType: ApiTaskType | null, specs = [spec]) {
    templateService = jasmine.createSpyObj('TemplateService', ['getApiV2TemplateSubmissionOptionsList']);
    templateService.getApiV2TemplateSubmissionOptionsList.and.returnValue(of(specs) as never);
    TestBed.configureTestingModule({
      imports: [TemplateBuilderComponentsModule, NoopAnimationsModule],
      providers: [
        { provide: MatDialogRef, useValue: { close: jasmine.createSpy('close') } },
        { provide: MAT_DIALOG_DATA, useValue: { taskType, edit: true } },
        { provide: TemplateService, useValue: templateService },
      ],
    });
    fixture = TestBed.createComponent(CreateTaskTypeDialogComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  const taskType = (configuration: Record<string, string>): ApiTaskType =>
    ({
      name: 'Task type',
      hintOptions: [ApiHintOption.IMAGE_ITEM],
      submissionOptions: [spec.option],
      taskOptions: [],
      targetOption: ApiTargetOption.SINGLE_MEDIA_ITEM,
      scoreOption: ApiScoreOption.KIS,
      configuration,
    } as unknown as ApiTaskType);

  it('renders a control for the declared parameter of an activated filter', () => {
    build(taskType({}));
    const input: HTMLInputElement = fixture.nativeElement.querySelector('.filter-parameter input');
    expect(input).not.toBeNull();
    expect(input.type).toBe('number');
  });

  it('does not render controls for a filter that is not activated', () => {
    build({ ...taskType({}), submissionOptions: [] } as ApiTaskType);
    expect(fixture.nativeElement.querySelector('.filter-parameter')).toBeNull();
  });

  it('renders nothing when the backend declares no parameters', () => {
    build(taskType({}), []);
    expect(fixture.nativeElement.querySelector('.filter-parameter')).toBeNull();
  });

  it('prefills the control from the configuration of the edited type', () => {
    build(taskType({ [`${spec.option}.limit`]: '5' }));
    const input: HTMLInputElement = fixture.nativeElement.querySelector('.filter-parameter input');
    expect(input.value).toBe('5');
  });

  it('collects the declared value into the configuration on save', () => {
    build(taskType({}));
    component.controlFor(spec.option, spec.parameters[0]).setValue('7');
    component.save();
    const closed = (component.dialogRef as unknown as { close: jasmine.Spy }).close;
    expect(closed).toHaveBeenCalledWith(jasmine.objectContaining({ configuration: { [`${spec.option}.limit`]: '7' } }));
  });

  it('leaves out a value of a filter that was switched off again', () => {
    build(taskType({}));
    component.controlFor(spec.option, spec.parameters[0]).setValue('7');
    (component.form.get('filters') as import('@angular/forms').UntypedFormArray).clear();
    component.save();
    const closed = (component.dialogRef as unknown as { close: jasmine.Spy }).close;
    expect(closed).toHaveBeenCalledWith(jasmine.objectContaining({ configuration: {} }));
  });

  it('keeps a parameter the declarations do not cover in the advanced table', () => {
    build(taskType({ 'CUSTOM_DOMAIN.thing': 'abc' }));
    const rows = (component.form.get('parameters') as import('@angular/forms').UntypedFormArray).controls;
    expect(rows.length).toBe(1);
    expect((rows[0] as import('@angular/forms').UntypedFormArray).controls[1].value).toBe('thing');
  });

  it('refuses a value outside the declared bounds', () => {
    build(taskType({}));
    component.controlFor(spec.option, spec.parameters[0]).setValue('0');
    component.save();
    expect((component.dialogRef as unknown as { close: jasmine.Spy }).close).not.toHaveBeenCalled();
  });

  it('accepts an empty value, which means the default applies', () => {
    build(taskType({}));
    component.controlFor(spec.option, spec.parameters[0]).setValue('');
    component.save();
    expect((component.dialogRef as unknown as { close: jasmine.Spy }).close).toHaveBeenCalled();
  });
});
