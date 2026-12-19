import { Component, ViewChild } from '@angular/core';
import { AbstractRunListComponent, RunInfoWithState } from './abstract-run-list.component';
import { Router } from '@angular/router';
import { AccessChecking } from '../model/access-checking.interface';
import { UserGroup } from '../model/user-group.model';
import { AccessRoleService } from '../services/session/access-role.service';
import { MatSnackBar } from '@angular/material/snack-bar';
import { ApiHintVisibility, ApiResultVisibility, DownloadService, EvaluationAdministratorService, EvaluationScoresService, EvaluationService } from '../../../openapi';
import { MatTable } from '@angular/material/table';

@Component({
  selector: 'app-viewer-run-list',
  templateUrl: './viewer-run-list.component.html',
  standalone: false,
})
export class ViewerRunListComponent extends AbstractRunListComponent implements AccessChecking {
  judgeGroup = AccessRoleService.JUDGE_GROUP;
  viewerGroup = AccessRoleService.VIEWER_GROUP;
  participantGroup = AccessRoleService.PARTICIPANT_GROUP;

  @ViewChild('table', { static: true }) table: MatTable<any>;

  postRefresh: () => void = () => {
    if (this.table) {
      this.table.renderRows();
    }
  };

  constructor(
    runService: EvaluationService,
    runAdminService: EvaluationAdministratorService,
    scoreService: EvaluationScoresService,
    downloadService: DownloadService,
    router: Router,
    snackBar: MatSnackBar,
    private accessService: AccessRoleService
  ) {
    super(runService, runAdminService, scoreService, downloadService, router, snackBar);
  }

  hasAccessFor(group: UserGroup): boolean {
    return this.accessService.accessGranted(group);
  }

  /**
   * Whether the viewer button is shown as blocked for this row.
   *
   * A participant reaches a run through either axis, so only a run that closes both is out of reach. Rows that predate
   * the two axes carry only the old flag, which the backend derives the axes from.
   */
  cannotAccess(row: RunInfoWithState) {
    if (this.hasAccessFor(this.participantGroup)) {
      const properties = row.runProperties;
      const results = properties.resultVisibility ?? (properties.participantCanView === false ? ApiResultVisibility.NONE : ApiResultVisibility.ALL);
      const hints = properties.hintVisibility ?? (properties.participantCanView === false ? ApiHintVisibility.NONE : ApiHintVisibility.ALL);
      return results === ApiResultVisibility.NONE && hints === ApiHintVisibility.NONE;
    } else {
      return false;
    }
  }
}
