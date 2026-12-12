import { Component, inject } from '@angular/core';
import { Session } from '../core/session';
import { EntraQueryPage } from './entra-query-page';
import { QueryPage } from './query-page';

/** /query: the query builder of the directory behind the app, LDAP or Microsoft Entra ID. */
@Component({
  selector: 'app-query-switch',
  imports: [EntraQueryPage, QueryPage],
  template: `@if (session.entra()) {<app-entra-query-page />} @else {<app-query-page />}`,
})
export class QuerySwitch {
  protected readonly session = inject(Session);
}
