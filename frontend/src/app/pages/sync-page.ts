import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { Api, SyncStatus, errorMessage } from '../core/api';

/** How often the page asks about a run in progress. */
const POLL_MS = 2000;

/** "accounts.skippedOtherTypes" as "Accounts: skipped other types". */
export function countLabel(key: string): string {
  const words = key.replace('.', ': ').replace(/([a-z])([A-Z])/g, (_, a: string, b: string) => `${a} ${b.toLowerCase()}`);
  return words.charAt(0).toUpperCase() + words.slice(1);
}

/** Starts the Salesforce sync and shows how the last run went. */
@Component({
  selector: 'app-sync-page',
  template: `
    <header class="page-head">
      <div>
        <p class="eyebrow">Tools</p>
        <h1>Salesforce sync</h1>
        <p class="muted">Compares every agency, agreement, book and agent in Salesforce with the directory and changes
          what differs. It also runs by itself every night.</p>
      </div>
      <button type="button" class="primary" (click)="start()" [disabled]="!canStart()">
        {{ running() ? 'Running…' : 'Run sync' }}</button>
    </header>

    @if (error()) {<p class="alert error" role="alert">{{ error() }}</p>}
    @if (status(); as s) {
      @if (!s.enabled) {
        <p class="card">The Salesforce sync is turned off on this server (<code>SF_ENABLED=false</code>), so it cannot
          be run. CSV files are still loaded from the inbox.</p>
      } @else if (s.dryRun) {
        <p class="card"><span class="badge warn">Dry run</span> This server only writes to its log what it would change
          (<code>DRY_RUN=true</code>). The directory stays as it is.</p>
      }
      <p role="status" class="muted">{{ summary() }}</p>
      @if (s.last; as r) {
        <section class="card" aria-labelledby="last-run">
          <h2 id="last-run">Last run</h2>
          <dl class="facts">
            <dt>Started</dt><dd>{{ when(r.started) }}</dd>
            <dt>Took</dt><dd>{{ r.seconds }} seconds</dd>
            @for (c of counts(); track c.label) {<dt>{{ c.label }}</dt><dd>{{ c.value }}</dd>}
          </dl>
          @if (r.errors.length) {
            <h3>Errors</h3>
            <ul>@for (m of r.errors; track $index) {<li>{{ m }}</li>}</ul>
          }
          @if (r.warnings.length) {
            <h3>Warnings</h3>
            <ul>@for (m of r.warnings; track $index) {<li>{{ m }}</li>}</ul>
          }
          @if (r.messagesNotShown) {<p class="muted">{{ r.messagesNotShown }} more messages are not shown.</p>}
        </section>
      }
    }
  `,
})
export class SyncPage {
  private readonly api = inject(Api);
  private timer: ReturnType<typeof setTimeout> | undefined;

  protected readonly status = signal<SyncStatus | null>(null);
  protected readonly error = signal('');
  private readonly starting = signal(false);

  protected readonly running = computed(() => this.starting() || (this.status()?.running ?? false));
  protected readonly canStart = computed(() => !this.running() && (this.status()?.enabled ?? false));
  protected readonly counts = computed(() =>
    Object.entries(this.status()?.last?.counts ?? {}).map(([k, value]) => ({ label: countLabel(k), value })));
  protected readonly summary = computed(() => {
    const s = this.status();
    if (!s) return '';
    if (this.running()) return 'A sync is running. You can leave this page; it carries on.';
    if (!s.last) return s.enabled ? 'No run since the server started.' : '';
    const n = s.last.errors.length;
    return n ? `The last run finished with ${n === 1 ? '1 error' : `${n} errors`}.` : 'The last run finished without errors.';
  });

  constructor() {
    inject(DestroyRef).onDestroy(() => clearTimeout(this.timer));
    this.load();
  }

  protected start(): void {
    this.starting.set(true);
    this.error.set('');
    this.api.startSync().subscribe({ next: (s) => this.show(s), error: (e) => this.fail(e) });
  }

  private load(): void {
    this.api.syncStatus().subscribe({ next: (s) => this.show(s), error: (e) => this.fail(e) });
  }

  private show(s: SyncStatus): void {
    this.starting.set(false);
    this.error.set('');
    this.status.set(s);
    clearTimeout(this.timer);
    if (s.running) this.timer = setTimeout(() => this.load(), POLL_MS);
  }

  private fail(e: unknown): void {
    this.starting.set(false);
    this.error.set(errorMessage(e));
    // A run in progress goes on whether or not this answer arrived: keep asking.
    if (this.status()?.running) this.timer = setTimeout(() => this.load(), POLL_MS);
  }

  protected when(iso: string): string {
    return new Date(iso).toLocaleString();
  }
}
