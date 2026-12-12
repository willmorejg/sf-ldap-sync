import { inject } from '@angular/core';
import { CanActivateFn, Routes } from '@angular/router';
import { Session } from './core/session';
import { AccountsBrowser } from './pages/accounts-browser';
import { AuditPage } from './pages/audit-page';
import { EntryListPage } from './pages/entry-list';
import { EntryPage } from './pages/entry-page';
import { HomePage } from './pages/home-page';
import { MigrationPage } from './pages/migration-page';
import { QuerySwitch } from './pages/query-switch';
import { SignedOutPage } from './pages/signed-out-page';
import { SyncPage } from './pages/sync-page';

const canQuery: CanActivateFn = () => inject(Session).canQuery();
const canSync: CanActivateFn = () => inject(Session).canSync();
const canEdit: CanActivateFn = () => inject(Session).canEdit();

export const routes: Routes = [
  { path: 'signed-out', component: SignedOutPage, title: 'Signed out · InsureDirectory' },
  { path: '', component: HomePage, title: 'InsureDirectory' },
  { path: 'people/:kind', component: EntryListPage, title: 'People · InsureDirectory' },
  { path: 'accounts/agencies', component: AccountsBrowser, title: 'Accounts · InsureDirectory' },
  { path: 'accounts/:kind', component: EntryListPage, title: 'Accounts · InsureDirectory' },
  { path: 'reference/:kind', component: EntryListPage, title: 'Reference data · InsureDirectory' },
  { path: 'entry/:kind/new', component: EntryPage, title: 'New entry · InsureDirectory' },
  { path: 'entry/:kind/:id', component: EntryPage, title: 'Entry · InsureDirectory' },
  { path: 'query', component: QuerySwitch, canActivate: [canQuery], title: 'Query builder · InsureDirectory' },
  // Not under /sync: the backend keeps that path for itself.
  { path: 'salesforce-sync', component: SyncPage, canActivate: [canSync], title: 'Salesforce sync · InsureDirectory' },
  { path: 'entra-migration', component: MigrationPage, canActivate: [canEdit], title: 'Move to Entra · InsureDirectory' },
  { path: 'audit', component: AuditPage, title: 'Audit · InsureDirectory' },
  { path: '**', redirectTo: '' },
];
