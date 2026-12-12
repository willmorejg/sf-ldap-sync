import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Subject, catchError, debounceTime, distinctUntilChanged, of, switchMap } from 'rxjs';
import { Api, AuditFilter, AuditRecord, LookupItem, errorMessage } from '../core/api';
import { Session } from '../core/session';
import { auditCsv, auditCsvName } from './audit-csv';

/** The actions EntryService and SyncRuns record. */
const ACTIONS: { id: string; label: string }[] = [
  { id: 'create', label: 'Create' },
  { id: 'update', label: 'Update' },
  { id: 'delete', label: 'Delete' },
  { id: 'lock', label: 'Lock' },
  { id: 'unlock', label: 'Unlock' },
  { id: 'password-reset', label: 'Password reset' },
  { id: 'run-sync', label: 'Run sync' },
];

/** How many records one request returns at most (the API's own maximum). */
export const AUDIT_LIMIT = 1000;

/** yyyy-MM-ddTHH:mm in local time, the value format of <input type="datetime-local">. */
export function localInputValue(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
}

/** The user name in a person's DN (uid=jdoe,ou=…), which is what the log records as Who. */
function uidOf(dn: string): string {
  return dn.match(/^uid=([^,]+)/i)?.[1] ?? dn;
}

/** Changes made through InsureDirectory, newest first. Attribute names only, never values. */
@Component({
  selector: 'app-audit-page',
  template: `
    <header class="page-head">
      <div>
        <p class="eyebrow">Audit</p>
        <h1>Recent changes</h1>
        <p class="muted">Every change made here, newest first. Values are not recorded, only which attributes changed.
          Changes made by the synchronisation or by hand in the directory are not listed.</p>
      </div>
    </header>

    <form class="card audit-filters" role="search" aria-label="Filter the audit log"
          (submit)="$event.preventDefault(); load()">
      <div class="field">
        <label for="aq">Search</label>
        <input id="aq" type="search" placeholder="Person, entry or action" [value]="q()"
               (input)="q.set($any($event.target).value)">
      </div>

      <div class="field who">
        <label for="who">Who</label>
        <div class="combo">
          <input id="who" type="search" role="combobox" autocomplete="off" spellcheck="false"
                 placeholder="User name, or type to find a person" aria-autocomplete="list"
                 aria-controls="who-options" [attr.aria-expanded]="people().length > 0"
                 [attr.aria-activedescendant]="active() >= 0 ? 'who-' + active() : null"
                 [value]="who()" (input)="typeWho($any($event.target).value)" (keydown)="whoKey($event)"
                 (blur)="closeSoon()">
          @if (people().length) {
            <ul id="who-options" class="results" role="listbox" aria-label="People">
              @for (p of people(); track p.dn; let i = $index) {
                <!-- Keyboard use is on the combobox (arrows, Enter), as the ARIA combobox pattern has it. -->
                <li role="option" class="who-option" [id]="'who-' + i" [attr.aria-selected]="i === active()"
                    (mousedown)="$event.preventDefault()" (click)="pick(p)">
                  <span>{{ p.label }}</span>
                  <small class="muted">{{ p.kindLabel }}</small>
                </li>
              }
            </ul>
          }
        </div>
        <small class="help">The exact user name. Pick a person from the directory, or type one that is gone.</small>
      </div>

      <div class="field">
        <label for="action">Action</label>
        <select id="action" [value]="action()" (change)="action.set($any($event.target).value)">
          <option value="">Any</option>
          @for (a of actions; track a.id) {<option [value]="a.id">{{ a.label }}</option>}
        </select>
      </div>

      <div class="field">
        <label for="from">From</label>
        <input id="from" type="datetime-local" [value]="from()" (input)="from.set($any($event.target).value)">
      </div>
      <div class="field">
        <label for="to">To</label>
        <input id="to" type="datetime-local" [value]="to()" (input)="to.set($any($event.target).value)">
      </div>

      <div class="field presets">
        <span class="label">Quick range</span>
        <div class="segmented" role="group" aria-label="Quick range">
          <button type="button" class="small" (click)="lastDays(0)">Today</button>
          <button type="button" class="small" (click)="lastDays(7)">7 days</button>
          <button type="button" class="small" (click)="lastDays(30)">30 days</button>
        </div>
      </div>

      <div class="form-actions wide">
        <button type="submit" class="primary">Filter</button>
        <button type="button" (click)="clear()">Clear</button>
        <button type="button" class="export" (click)="exportCsv()" [disabled]="!records().length">
          Export CSV</button>
      </div>
    </form>

    @if (error()) {<p class="alert error" role="alert">{{ error() }}</p>}
    @if (loaded()) {
      <p class="muted small" role="status">{{ summary() }}</p>
    }
    <div class="table-wrap">
      <table>
        <thead><tr><th scope="col">When</th><th scope="col">Who</th><th scope="col">Action</th>
          <th scope="col">Entry</th><th scope="col">Details</th></tr></thead>
        <tbody>
          @for (r of records(); track r.id) {
            <tr>
              <td class="nowrap"><time [attr.datetime]="r.at">{{ when(r.at) }}</time></td>
              <td>{{ r.actor }}</td>
              <td><span class="badge" [class.danger]="r.action === 'delete'">{{ r.action }}</span></td>
              <td class="mono small">{{ r.dn }}</td>
              <td class="small">{{ r.details }}</td>
            </tr>
          } @empty {
            <tr><td colspan="5" class="muted">Nothing recorded{{ filtered() ? ' that matches' : ' yet' }}.</td></tr>
          }
        </tbody>
      </table>
    </div>
  `,
})
export class AuditPage {
  private readonly api = inject(Api);
  private readonly session = inject(Session);

  protected readonly actions = ACTIONS;
  protected readonly q = signal('');
  protected readonly who = signal('');
  protected readonly action = signal('');
  protected readonly from = signal('');
  protected readonly to = signal('');
  protected readonly records = signal<AuditRecord[]>([]);
  protected readonly loaded = signal(false);
  protected readonly error = signal('');
  /** Whether the records on screen were filtered (set when they are loaded, not as the form changes). */
  protected readonly filtered = signal(false);

  protected readonly people = signal<LookupItem[]>([]);
  protected readonly active = signal(-1);
  private readonly whoTerms = new Subject<string>();
  private readonly personKinds = computed(() =>
    this.session.kinds().filter((k) => k.group === 'People').map((k) => k.id));

  protected readonly summary = computed(() => {
    const n = this.records().length;
    const what = n === 1 ? '1 change' : `${n} changes`;
    return n >= AUDIT_LIMIT ? `Showing the newest ${AUDIT_LIMIT} changes. Narrow the filters to see older ones.`
      : what + (this.filtered() ? ' match the filters.' : '.');
  });

  constructor() {
    this.whoTerms.pipe(
      debounceTime(250),
      distinctUntilChanged(),
      switchMap((t) => t.trim().length < 2 || !this.personKinds().length ? of([] as LookupItem[])
        : this.api.lookup(this.personKinds(), t.trim()).pipe(catchError(() => of([] as LookupItem[])))),
      takeUntilDestroyed(),
    ).subscribe((r) => {
      this.people.set(r);
      this.active.set(-1);
    });
    this.load();
  }

  protected load(): void {
    const filter = this.filter();
    if (filter === null) return;
    this.error.set('');
    this.api.audit(filter).subscribe({
      next: (r) => {
        this.records.set(r);
        this.loaded.set(true);
        this.filtered.set(Object.keys(filter).some((k) => k !== 'limit'));
      },
      error: (e) => this.error.set(errorMessage(e)),
    });
  }

  /** The API filter from the form; null (with an error shown) when the range is back to front. */
  private filter(): AuditFilter | null {
    const out: AuditFilter = { limit: AUDIT_LIMIT };
    if (this.q().trim()) out.q = this.q().trim();
    if (this.who().trim()) out.actor = this.who().trim();
    if (this.action()) out.action = this.action();
    const from = this.from() ? new Date(this.from()) : null;
    // To is a minute: everything in it is included, so the API's exclusive bound is the next minute.
    const to = this.to() ? new Date(new Date(this.to()).getTime() + 60_000) : null;
    if (from && to && from >= to) {
      this.error.set('From must be before To.');
      return null;
    }
    if (from) out.from = from.toISOString();
    if (to) out.to = to.toISOString();
    return out;
  }

  protected clear(): void {
    for (const s of [this.q, this.who, this.action, this.from, this.to]) s.set('');
    this.people.set([]);
    this.load();
  }

  /** From the start of the day `days` days ago (0: today) until now, open-ended. */
  protected lastDays(days: number): void {
    const start = new Date();
    start.setHours(0, 0, 0, 0);
    start.setDate(start.getDate() - days);
    this.from.set(localInputValue(start));
    this.to.set('');
    this.load();
  }

  protected typeWho(v: string): void {
    this.who.set(v);
    this.whoTerms.next(v);
  }

  protected pick(p: LookupItem): void {
    this.who.set(uidOf(p.dn));
    this.people.set([]);
    this.whoTerms.next('');
  }

  protected whoKey(ev: KeyboardEvent): void {
    const n = this.people().length;
    if (!n) return;
    if (ev.key === 'ArrowDown' || ev.key === 'ArrowUp') {
      ev.preventDefault();
      this.active.set((this.active() + (ev.key === 'ArrowDown' ? 1 : n - 1)) % n);
    } else if (ev.key === 'Enter' && this.active() >= 0) {
      ev.preventDefault();
      this.pick(this.people()[this.active()]);
    } else if (ev.key === 'Escape') {
      this.people.set([]);
    }
  }

  /** Closes the suggestions when focus leaves the box (after a click on one has been handled). */
  protected closeSoon(): void {
    setTimeout(() => this.people.set([]), 150);
  }

  protected exportCsv(): void {
    const blob = new Blob([auditCsv(this.records(), (iso) => this.when(iso))], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = auditCsvName(new Date());
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }

  protected when(iso: string): string {
    return new Date(iso).toLocaleString();
  }
}
