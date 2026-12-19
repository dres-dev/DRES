import { Component } from '@angular/core';
import { FormControl, FormGroup } from '@angular/forms';
import { ApiEvaluationType, ApiHintVisibility, ApiResultVisibility } from '../../../../openapi';
import { MatDialogRef } from '@angular/material/dialog';
import { Observable, Subscription } from 'rxjs';

export interface EvaluationStartDialogResult {
  name: string;
  type: ApiEvaluationType;
  resultVisibility: ApiResultVisibility;
  hintVisibility: ApiHintVisibility;
  limitViewersPerUser: number;
  limitViewersPerTeam: number;
  allowRepeatedTasks: boolean;
  shuffleTasks: boolean;
  limit: number;
}

@Component({
  selector: 'app-evaluation-start-dialog',
  templateUrl: './evaluation-start-dialog.component.html',
  styleUrls: ['./evaluation-start-dialog.component.scss'],
  standalone: false,
})
export class EvaluationStartDialogComponent {
  form: FormGroup = new FormGroup({
    name: new FormControl('', { nonNullable: true }),
    type: new FormControl('', { nonNullable: true }),
    resultVisibility: new FormControl(ApiResultVisibility.ALL, { nonNullable: true }),
    hintVisibility: new FormControl(ApiHintVisibility.ALL, { nonNullable: true }),
    limitViewersPerUser: new FormControl(2, { nonNullable: true }),
    limitViewersPerTeam: new FormControl(0, { nonNullable: true }),
    shuffleTasks: new FormControl(false),
    allowRepeatedTasks: new FormControl(false),
    limit: new FormControl(0, { nonNullable: true }),
  });

  evaluationTypes: ApiEvaluationType[] = [ApiEvaluationType.SYNCHRONOUS, ApiEvaluationType.ASYNCHRONOUS];

  resultVisibilities: { value: ApiResultVisibility; label: string; description: string }[] = [
    { value: ApiResultVisibility.NONE, label: 'Nothing', description: 'Participants see neither hints nor results.' },
    { value: ApiResultVisibility.OWN, label: 'Own results', description: 'Participants see the scores and submissions of their own team only.' },
    { value: ApiResultVisibility.GROUP, label: 'Own group results', description: 'Participants also see the teams they share a team group with.' },
    { value: ApiResultVisibility.ALL, label: 'Everything', description: 'Participants see all teams.' },
  ];

  hintVisibilities: { value: ApiHintVisibility; label: string; description: string }[] = [
    { value: ApiHintVisibility.NONE, label: 'No hints', description: 'Participants get no hints before a task starts.' },
    { value: ApiHintVisibility.ALL, label: 'Hints', description: 'Participants are shown the task hints.' },
  ];

  typeObservable: Observable<ApiEvaluationType> = this.form.get('type').valueChanges;

  sub: Subscription;

  constructor(public dialogRef: MatDialogRef<EvaluationStartDialogComponent>) {
    this.form.get('shuffleTasks')?.disable({ emitEvent: false });
    this.sub = this.typeObservable.subscribe((type) => {
      if (type !== 'ASYNCHRONOUS') {
        this.form.get('shuffleTasks')?.disable({ emitEvent: false });
      } else {
        this.form.get('shuffleTasks')?.enable({ emitEvent: false });
      }
    });
  }

  public create() {
    if (this.form.valid) {
      this.dialogRef.close({
        name: this.form.get('name').value,
        type: this.form.get('type').value,
        resultVisibility: this.form.get('resultVisibility').value,
        hintVisibility: this.form.get('hintVisibility').value,
        limitViewersPerUser: this.form.get('limitViewersPerUser').value,
        limitViewersPerTeam: this.form.get('limitViewersPerTeam').value,
        allowRepeatedTasks: this.form.get('allowRepeatedTasks').value,
        shuffleTasks: this.form.get('shuffleTasks').value,
        limit: this.form.get('limit').value,
      } as EvaluationStartDialogResult);
    }
  }

  public close() {
    this.sub.unsubscribe();
    this.dialogRef.close(null);
  }
}
