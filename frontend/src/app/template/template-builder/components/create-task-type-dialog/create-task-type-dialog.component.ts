import { AfterViewInit, Component, Inject, OnInit } from '@angular/core';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { AbstractControl, UntypedFormArray, UntypedFormControl, UntypedFormGroup, ValidationErrors, Validators } from '@angular/forms';
import { MatCheckboxChange } from '@angular/material/checkbox';
import {
  ApiHintOption,
  ApiScoreOption,
  ApiSubmissionOption,
  ApiSubmissionOptionSpec,
  ApiSubmissionParameterSpec,
  ApiSubmissionParameterType,
  ApiTargetOption,
  ApiTaskOption,
  ApiTaskType,
  TemplateService,
} from '../../../../../../openapi';
import { catchError, of } from 'rxjs';

/**
 * Wrapper to be able to have an enum value boolean tuple
 */
interface ActivatedType<T> {
  type: T;
  activated: boolean;
}

/**
 * Data that can be passed to the [CreateTaskTypeDialogComponent]. For backwards compatibility, a plain [ApiTaskType] (or null) is accepted as well.
 */
export interface CreateTaskTypeDialogData {
  /** The task type to start from (preset, or the task type to edit). */
  taskType?: ApiTaskType;
  /** True, if an existing task type is edited (instead of a new one being created). */
  edit?: boolean;
  /** Names of the task types that already exist in the template (used to prevent duplicate names). */
  existingNames?: string[];
}

@Component({
  selector: 'app-create-task-type',
  standalone: false,
  templateUrl: './create-task-type-dialog.component.html',
  styleUrls: ['./create-task-type-dialog.component.scss'],
})
export class CreateTaskTypeDialogComponent implements OnInit, AfterViewInit {
  /** FromGroup for this dialog. */
  form: UntypedFormGroup;

  /**
   * Dynamically generated list of all target types. Since TargetType is an enum, values is required as this is the "underscore sensitive"
   * version. Object.keys() strips the underscores from the names.
   */
  targetTypes = Object.values(ApiTargetOption).sort((a, b) => a.localeCompare(b)); // sorted alphabetically
  componentTypes = Object.values(ApiHintOption)
    .sort((a, b) => a.localeCompare(b))
    .map((v) => {
      return { type: v, activated: false } as ActivatedType<ApiHintOption>;
    });
  scoreTypes = Object.values(ApiScoreOption).sort((a, b) => a.localeCompare(b));
  filterTypes = Object.values(ApiSubmissionOption)
    .sort((a, b) => a.localeCompare(b))
    .map((v) => {
      return { type: v, activated: false } as ActivatedType<ApiSubmissionOption>;
    });
  options = Object.values(ApiTaskOption)
    .sort((a, b) => a.localeCompare(b))
    .map((v) => {
      return { type: v, activated: false } as ActivatedType<ApiTaskOption>;
    });

  /** The task type this dialog was opened with. */
  data: ApiTaskType;

  /** True, if an existing task type is edited. */
  editMode = false;

  /** Names that must not be used for this task type (other task types in the template). */
  private reservedNames: string[] = [];

  /** Declared parameters per submission option, as served by the backend. */
  optionSpecs = new Map<ApiSubmissionOption, ApiSubmissionOptionSpec>();

  constructor(
    public dialogRef: MatDialogRef<CreateTaskTypeDialogComponent>,
    @Inject(MAT_DIALOG_DATA) dialogData: ApiTaskType | CreateTaskTypeDialogData,
    private templateService: TemplateService
  ) {
    if (dialogData && ('taskType' in dialogData || 'edit' in dialogData || 'existingNames' in dialogData)) {
      const d = dialogData as CreateTaskTypeDialogData;
      this.data = d.taskType ?? null;
      this.editMode = d.edit ?? false;
      this.reservedNames = (d.existingNames ?? []).filter((n) => !(this.editMode && n === this.data?.name));
    } else {
      this.data = (dialogData as ApiTaskType) ?? null;
    }
    this.init();
  }

  /**
   * Listens for changes on a checkbox and reflects this change in the form group
   * @param e
   * @param name
   */
  onCheckboxChange(e: MatCheckboxChange, name: string) {
    const arr: UntypedFormArray = this.form.get(name) as UntypedFormArray;

    const idx = arr.controls.findIndex((item) => item.value === e.source.value);
    if (e.checked) {
      if (idx === -1) {
        arr.push(new UntypedFormControl(e.source.value));
      }
    } else if (idx > -1) {
      arr.removeAt(idx);
    }
  }

  uploaded = (data: string | ApiTaskType) => {
    const parsed = (typeof data === 'string' ? JSON.parse(data) : data) as ApiTaskType;
    this.data = parsed;
    this.init();
  };

  ngOnInit(): void {
    // Loop over all enums
    this.componentTypes.forEach((ct) => {
      // if its in data, set to true to render it as checked
      if (this.data?.hintOptions.find((p) => p === ct.type)) {
        ct.activated = true;
      }
    });

    this.filterTypes.forEach((t) => {
      if (this.data?.submissionOptions?.find((p) => p === t.type)) {
        t.activated = true;
      }
    });

    this.options.forEach((t) => {
      if (this.data?.taskOptions?.find((p) => p === t.type)) {
        t.activated = true;
      }
    });
  }

  /**
   * Adds a new parameter entry to the list of parameter entries.
   */
  public addParameter(prefill: [string, string, string] | null = null) {
    (this.form.get('parameters') as UntypedFormArray).push(
      new UntypedFormArray(prefill
        ? prefill.map((v) => new UntypedFormControl(v))
        : [new UntypedFormControl(null), new UntypedFormControl(null), new UntypedFormControl(null)])
    );
  }

  /**
   * Removes a parameter entry from the list of parameter entries.
   */
  public removeParameter(entry: UntypedFormArray) {
    const array = this.form.get('parameters') as UntypedFormArray;
    const index = array.controls.indexOf(entry);
    if (index >= 0) {
      array.removeAt(index);
    }
  }

  /**
   * Returns a list of all available domains.
   */
  public availableDomains(): string[] {
    const array = [];
    array.push(this.form.get('target').value);
    array.push(this.form.get('scoring').value);
    (this.form.get('components') as UntypedFormArray).controls.forEach((c) => array.push(c.value));
    (this.form.get('filters') as UntypedFormArray).controls.forEach((c) => array.push(c.value));
    (this.form.get('options') as UntypedFormArray).controls.forEach((c) => array.push(c.value));
    return array;
  }

  ngAfterViewInit(): void {}

  save(): void {
    this.form.markAllAsTouched();
    (this.form.get('optionParameters') as UntypedFormGroup).markAllAsTouched();
    if (this.form.valid && this.declaredParametersValid()) {
      this.dialogRef.close(this.fetchFromForm());
    }
  }

  close(): void {
    this.dialogRef.close(null);
  }

  fileProvider = () => (this.fetchFromForm()?.name ? this.fetchFromForm().name : 'tasktype-download.json');

  downloadProvider = () => JSON.stringify(this.fetchFromForm());

  import(): void {
    // TODO
  }

  /**
   * Loads the declared parameters and splits the existing configuration into declared values and leftover ones.
   *
   * Declared values go into their own controls, everything else stays in the advanced table, so nothing is lost when
   * the declarations arrive after the dialog opened.
   */
  private loadOptionSpecs(): void {
    this.templateService
      .getApiV2TemplateSubmissionOptionsList()
      .pipe(catchError(() => of([] as Array<ApiSubmissionOptionSpec>)))
      .subscribe((specs) => {
        specs.forEach((spec) => this.optionSpecs.set(spec.option, spec));
        /* The controls are created here, not in init(): the declarations arrive after the form exists. */
        this.form.setControl('optionParameters', this.optionParameterControls());
        this.applyExistingParameters();
      });
  }

  /** Moves the values of the edited type into the declared controls. */
  private applyExistingParameters(): void {
    const leftover: Array<[string, string, string]> = [];
    for (const [option, name, value] of this.allExistingParameters()) {
      const parameter = this.optionSpecs.get(option)?.parameters.find((p) => p.name === name);
      if (parameter) {
        this.controlFor(option, parameter)?.setValue(value);
      } else {
        leftover.push([option, name, value]);
      }
    }
    (this.form.get('parameters') as UntypedFormArray).clear();
    leftover.forEach((p) => this.addParameter(p));
  }

  /** All configuration values of the edited type, split into option and parameter name. */
  private allExistingParameters(): Array<[ApiSubmissionOption, string, string]> {
    const result: Array<[ApiSubmissionOption, string, string]> = [];
    for (const key in this.data?.configuration ?? {}) {
      const [option, ...rest] = key.split('.');
      result.push([option as ApiSubmissionOption, rest.join('.'), this.data.configuration[key]]);
    }
    return result;
  }

  /** Form group with one control per declared parameter of every option. */
  private optionParameterControls(): UntypedFormGroup {
    const group: Record<string, UntypedFormGroup> = {};
    for (const option of Object.values(ApiSubmissionOption)) {
      const parameters: Record<string, UntypedFormControl> = {};
      for (const parameter of this.parametersOf(option)) {
        parameters[parameter.name] = new UntypedFormControl('');
      }
      group[option] = new UntypedFormGroup(parameters);
    }
    return new UntypedFormGroup(group);
  }

  /** Declared parameters of [option]. */
  public parametersOf(option: ApiSubmissionOption): Array<ApiSubmissionParameterSpec> {
    return this.optionSpecs.get(option)?.parameters ?? [];
  }

  /** Description of [option], if the backend declared one. */
  public descriptionOf(option: ApiSubmissionOption): string | null {
    return this.optionSpecs.get(option)?.description ?? null;
  }

  /** The form control holding the value of [parameter] of [option]. */
  public controlFor(option: ApiSubmissionOption, parameter: ApiSubmissionParameterSpec): UntypedFormControl {
    const control = (this.form.get('optionParameters') as UntypedFormGroup).get(option)?.get(parameter.name);
    return control as UntypedFormControl;
  }

  /** Hint for the input of [parameter]. */
  public placeholderOf(parameter: ApiSubmissionParameterSpec): string {
    return parameter.unit ? `${parameter.label} [${parameter.unit}]` : parameter.label;
  }

  /** True, if [parameter] is a free text parameter. */
  public isText(parameter: ApiSubmissionParameterSpec): boolean {
    return parameter.type === ApiSubmissionParameterType.TEXT;
  }

  /** True, if [parameter] is a yes/no parameter. */
  public isBoolean(parameter: ApiSubmissionParameterSpec): boolean {
    return parameter.type === ApiSubmissionParameterType.BOOLEAN;
  }

  /** Error message for an invalid value of [parameter], or null. */
  public parameterError(option: ApiSubmissionOption, parameter: ApiSubmissionParameterSpec): string | null {
    const control = this.controlFor(option, parameter);
    if (!control || !control.touched) {
      return null;
    }
    return this.isValid(parameter, control.value) ? null : `Must be ${parameter.rangeDescription}.`;
  }

  /** True, if [raw] satisfies [parameter]. */
  private isValid(parameter: ApiSubmissionParameterSpec, raw: unknown): boolean {
    const value = (raw ?? '').toString().trim();
    if (value === '') {
      return true;
    }
    if (parameter.type === ApiSubmissionParameterType.INTEGER) {
      const number = Number(value);
      if (!Number.isInteger(number)) {
        return false;
      }
      return (parameter.minimum == null || number >= parameter.minimum) && (parameter.maximum == null || number <= parameter.maximum);
    }
    if (parameter.type === ApiSubmissionParameterType.BOOLEAN) {
      return value === 'true' || value === 'false';
    }
    return value.length > 0;
  }

  private init() {
    const parameters: Array<[string, string, string]> = [];
    /* Load all configuration parameters. */
    for (let configurationKey in this.data?.configuration) {
      const keyParts = configurationKey.split('.');
      const param: [string, string, string] = [
        keyParts[0] as ApiSubmissionOption,
        keyParts[1],
        this?.data.configuration[configurationKey],
      ];
      parameters.push(param);
    }

    /* Prepare empty FormControl. */
    this.form = new UntypedFormGroup({
      /* Name. Required */
      name: new UntypedFormControl(this.data?.name, [Validators.required, Validators.minLength(3), this.uniqueNameValidator]),

      /* Default Duration. Required */
      defaultTaskDuration: new UntypedFormControl(this.data?.duration, [Validators.min(1), Validators.max(999999)]),

      /* Target Type. Required */
      target: new UntypedFormControl(this.data?.targetOption, [Validators.required]),

      /* Components: Required, at least one */
      components: this.data?.hintOptions
        ? new UntypedFormArray(
            this.data?.hintOptions?.map((v) => new UntypedFormControl(v)),
            [Validators.minLength(1)]
          )
        : new UntypedFormArray([]),

      /* Scoring: Required */
      scoring: new UntypedFormControl(this.data?.scoreOption, [Validators.required]),

      /* Submission Filters: Optional*/
      filters: this.data?.submissionOptions
        ? new UntypedFormArray(this.data.submissionOptions.map((v) => new UntypedFormControl(v)))
        : new UntypedFormArray([]),

      /* Options: Optional */
      options: this.data?.taskOptions
        ? new UntypedFormArray(this.data.taskOptions.map((v) => new UntypedFormControl(v)))
        : new UntypedFormArray([]),

      /* Parameters: Optional */
      parameters: new UntypedFormArray(
        parameters.map(
          (v) =>
            new UntypedFormArray([new UntypedFormControl(v[0]), new UntypedFormControl(v[1]), new UntypedFormControl(v[2])])
        )
      ),

      /* Declared parameters: one group per submission option. */
      optionParameters: this.optionParameterControls(),
    });
    this.loadOptionSpecs();
  }

  /** Validator that prevents the use of a name that is already used by another task type of the template. */
  private uniqueNameValidator = (control: AbstractControl): ValidationErrors | null => {
    const value = (control.value ?? '').toString().trim();
    return this.reservedNames?.some((n) => n.trim() === value) ? { duplicate: true } : null;
  };

  /**
   * Creates the [TaskType] object from the form data and returns it.
   */
  private fetchFromForm(): ApiTaskType {
    return {
      name: (this.form.get('name').value ?? '').trim(),
      duration: this.form.get('defaultTaskDuration').value ?? null,
      targetOption: this.form.get('target').value as ApiTargetOption,
      hintOptions: (this.form.get('components') as UntypedFormArray).controls.map((c) => {
        return c.value as ApiHintOption;
      }) as Array<ApiHintOption>,
      scoreOption: this.form.get('scoring').value as ApiScoreOption,
      submissionOptions: (this.form.get('filters') as UntypedFormArray).controls.map((c) => {
        return c.value as ApiSubmissionOption;
      }) as Array<ApiSubmissionOption>,
      taskOptions: (this.form.get('options') as UntypedFormArray).controls.map((c) => {
        return c.value as ApiTaskOption;
      }) as Array<ApiTaskOption>,
      configuration: this.fetchConfigurationParameters(),
    } as ApiTaskType;
  }

  /** True, if every entered value of an activated option fits its declaration. */
  private declaredParametersValid(): boolean {
    const active = (this.form.get('filters') as UntypedFormArray).controls.map((c) => c.value as ApiSubmissionOption);
    return active.every((option) =>
      this.parametersOf(option).every((parameter) => this.isValid(parameter, this.controlFor(option, parameter)?.value))
    );
  }

  /**
   * Collects the values of the declared parameters of the activated options.
   *
   * Only activated options are collected, so a value cannot survive on a filter that was switched off again.
   */
  private fetchDeclaredParameters(): Record<string, string> {
    const configuration: Record<string, string> = {};
    const active = (this.form.get('filters') as UntypedFormArray).controls.map((c) => c.value as ApiSubmissionOption);
    for (const option of active) {
      for (const parameter of this.parametersOf(option)) {
        const value = (this.controlFor(option, parameter)?.value ?? '').toString().trim();
        if (value !== '') {
          configuration[`${option}.${parameter.name}`] = value;
        }
      }
    }
    return configuration;
  }

  /**
   * Fetches the named configuration parameters for the given domain.
   *
   * @param domain The domain to fetch the parameters for.
   * @private The object encoding the named paramters.
   */
  private fetchConfigurationParameters(): any {
    const obj = this.fetchDeclaredParameters();
    (this.form.get('parameters') as UntypedFormArray).controls.forEach((c) => {
      const cast = (c as UntypedFormArray).controls;
      obj[`${cast[0].value}.${cast[1].value}`] = cast[2].value;
    });
    return obj;
  }
}
