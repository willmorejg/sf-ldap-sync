import { Component, computed, inject, signal } from '@angular/core';
import { Api, MigrationPerson, MigrationReport, errorMessage } from '../core/api';
import { Session } from '../core/session';

/** What would stop the people in OpenLDAP from signing in through Microsoft Entra ID. Read-only. */
@Component({
  selector: 'app-migration-page',
  template: `
    <header class="page-head">
      <div>
        <p class="eyebrow">Tools</p>
        <h1>Move to Entra</h1>
        <p class="muted">Checks the people in OpenLDAP before they are copied to Microsoft Entra ID. There, people sign in
          with a code sent to their email, so everyone needs a working address of their own. Passwords are not copied.
          This page only reads; it changes nothing.</p>
      </div>
      <button type="button" (click)="load()" [disabled]="loading()">{{ loading() ? 'Checking…' : 'Check again' }}</button>
    </header>

    @if (error()) {<p class="alert error" role="alert">{{ error() }}</p>}
    @if (report(); as r) {
      <p role="status"><strong>{{ r.ready }} of {{ r.total }}</strong> people are ready to copy.
        @if (r.total - r.ready) {{{ r.total - r.ready }} {{ r.total - r.ready === 1 ? 'needs' : 'need' }} attention first.}</p>
      @if (!r.entraChecked) {
        <p class="card">No Entra tenant is set up on this server, so only OpenLDAP was checked. Addresses and names
          already used in Entra are not known.</p>
      }

      <div class="field">
        <label><input type="checkbox" [checked]="onlyProblems()" (change)="onlyProblems.set($any($event.target).checked)">
          Show only people who need attention</label>
      </div>
      <div class="table-wrap">
        <table>
          <caption class="sr-only">People in OpenLDAP</caption>
          <thead><tr><th scope="col">Person</th><th scope="col">Findings</th><th scope="col">Email</th>
            <th scope="col">Type</th><th scope="col">Source</th></tr></thead>
          <tbody>
            @for (p of people(); track p.uid + p.kind) {
              <tr>
                <td>{{ p.name }}<br><span class="mono small muted">{{ p.uid }}</span></td>
                <td class="small findings">
                  <div class="badges">
                    @if (p.problems.length) {<span class="badge danger">Needs attention</span>}
                    @else {<span class="badge ok">Ready</span>}
                    @if (p.inEntra) {<span class="badge">Already in Entra</span>}
                    @if (p.disabled) {<span class="badge warn">Locked: arrives disabled</span>}
                  </div>
                  @for (f of p.problems; track $index) {<div>{{ f.message }}.</div>}
                  @for (f of p.notes; track $index) {<div class="muted">{{ f.message }}.</div>}
                </td>
                <td class="small">{{ p.email ?? '—' }}</td>
                <td>{{ kind(p.kind) }}</td>
                <td>{{ p.source ?? 'manual' }}</td>
              </tr>
            } @empty {
              <tr><td colspan="5" class="muted">{{ r.total ? 'Nobody needs attention.' : 'OpenLDAP holds no people.' }}</td></tr>
            }
          </tbody>
        </table>
      </div>

      <h2>Accounts</h2>
      <div class="table-wrap">
        <table>
          <caption class="sr-only">Accounts in each directory</caption>
          <thead><tr><th scope="col">Kind</th><th scope="col">In OpenLDAP</th><th scope="col">In Entra</th></tr></thead>
          <tbody>
            @for (a of r.accounts; track a.kind) {
              <tr><td>{{ kind(a.kind, true) }}</td><td>{{ a.ldap }}</td><td>{{ a.entra ?? 'not checked' }}</td></tr>
            }
          </tbody>
        </table>
      </div>
    }
  `,
})
export class MigrationPage {
  private readonly api = inject(Api);
  private readonly session = inject(Session);

  protected readonly report = signal<MigrationReport | null>(null);
  protected readonly loading = signal(false);
  protected readonly error = signal('');
  protected readonly onlyProblems = signal(false);
  protected readonly people = computed<MigrationPerson[]>(() =>
    (this.report()?.people ?? []).filter((p) => !this.onlyProblems() || p.problems.length > 0));

  constructor() {
    this.load();
  }

  protected load(): void {
    this.loading.set(true);
    this.error.set('');
    this.api.migrationReport().subscribe({
      next: (r) => {
        this.report.set(r);
        this.loading.set(false);
      },
      error: (e) => {
        this.error.set(errorMessage(e));
        this.loading.set(false);
      },
    });
  }

  protected kind(id: string, plural = false): string {
    const k = this.session.kind(id);
    return (plural ? k?.plural : k?.label) ?? id;
  }
}
