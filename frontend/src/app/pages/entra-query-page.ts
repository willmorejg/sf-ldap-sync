import { Component, Injector, afterNextRender, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Api, GraphSchema, QueryResult, SavedQuery, errorMessage } from '../core/api';
import { DnPicker } from '../shared/dn-picker';
import { Condition, Flavour, GraphQuery, Op, code, permission, toRequest } from './graph-query';

type Kind = GraphQuery['kind'];
type Tab = 'results' | 'code';

const QUESTIONS: { id: Kind; label: string; help: string }[] = [
  { id: 'has', label: 'Does the signed-in person have a feature?',
    help: 'Answered by the access token itself: no call to Entra and no permission needed. Use this one when you can.' },
  { id: 'features', label: 'Which features does a person have?', help: 'Their app role assignments.' },
  { id: 'holders', label: 'Who has a feature?', help: 'Everyone assigned one of the app roles you pick.' },
  { id: 'accounts', label: 'Which accounts may a person see?',
    help: 'The agencies, agreements, books and clients they were granted, and everything below those.' },
  { id: 'search', label: 'Find people or accounts', help: 'Your own conditions on people or on accounts.' },
];

const OPS: { id: Op; label: string }[] = [
  { id: 'eq', label: 'equals' },
  { id: 'ne', label: 'is not' },
  { id: 'startswith', label: 'starts with' },
  { id: 'endswith', label: 'ends with' },
  { id: 'present', label: 'has a value' },
  { id: 'absent', label: 'is empty' },
];

const FLAVOURS: { id: Flavour; label: string }[] = [
  { id: 'sdk', label: 'Java, Graph SDK' },
  { id: 'http', label: 'Java, HttpClient' },
  { id: 'curl', label: 'curl' },
];

const PEOPLE = ['agent', 'member', 'internal', 'other'];

/** The query builder on Microsoft Entra ID: common feature lookups and searches, run here and as code for an app. */
@Component({
  selector: 'app-entra-query-page',
  imports: [FormsModule, DnPicker],
  template: `
    <header class="page-head">
      <div>
        <p class="eyebrow">Developer</p>
        <h1>Query builder</h1>
        <p class="muted">Ask Microsoft Entra ID a question, see the answer, and copy the code that asks it from another
          application.</p>
      </div>
    </header>

    @if (schema(); as s) {
      <div class="query-layout">
        <section class="card" aria-labelledby="build-h">
          <h2 id="build-h">Question</h2>
          <div class="form-grid">
            <div class="field wide">
              <label for="question">What do you want to know?</label>
              <select id="question" [ngModel]="kind()" (ngModelChange)="choose($event)">
                @for (q of questions; track q.id) {<option [value]="q.id">{{ q.label }}</option>}
              </select>
              <small class="help">{{ help() }}</small>
            </div>
            @switch (kind()) {
              @case ('has') {
                <div class="field wide">
                  <label for="role">Feature</label>
                  <select id="role" [ngModel]="role()" (ngModelChange)="role.set($event)">
                    @for (f of s.features; track f.id) {<option [value]="f.value">{{ f.value }}</option>}
                  </select>
                </div>
              }
              @case ('holders') {
                <fieldset class="field wide checks">
                  <legend>Features</legend>
                  @for (f of s.features; track f.id) {
                    <label class="inline"><input type="checkbox" [checked]="roles().includes(f.value)"
                      (change)="toggleRole(f.value)"> {{ f.value }}</label>
                  }
                </fieldset>
              }
              @case ('search') {
                <div class="field">
                  <label for="resource">Find</label>
                  <select id="resource" [ngModel]="resource()" (ngModelChange)="chooseResource($event)">
                    <option value="users">People</option>
                    <option value="groups">Accounts and underwriting companies</option>
                  </select>
                </div>
              }
              @default {
                <div class="field wide">
                  <label for="person">Person</label>
                  <app-dn-picker inputId="person" [kinds]="people" [multiple]="false" [labels]="personLabels()"
                                 [values]="person()" (valuesChange)="person.set($event)" />
                </div>
              }
            }
          </div>

          @if (kind() === 'search') {
            <fieldset class="conditions">
              <legend>Conditions
                <select [ngModel]="join()" (ngModelChange)="join.set($event)" aria-label="How conditions combine">
                  <option value="and">all must match (AND)</option>
                  <option value="or">any may match (OR)</option>
                </select>
              </legend>
              @for (c of conditions(); track $index; let i = $index) {
                <div class="condition">
                  <select [ngModel]="c.property" (ngModelChange)="change(i, { property: $event })"
                          [attr.aria-label]="'Property of condition ' + (i + 1)">
                    @for (p of properties(); track p.property) {<option [value]="p.property">{{ p.name }}</option>}
                  </select>
                  <select [ngModel]="c.op" (ngModelChange)="change(i, { op: $event })"
                          [attr.aria-label]="'Operator of condition ' + (i + 1)">
                    @for (o of ops; track o.id) {<option [value]="o.id">{{ o.label }}</option>}
                  </select>
                  <input [ngModel]="c.value" (ngModelChange)="change(i, { value: $event })" placeholder="value"
                         [disabled]="c.op === 'present' || c.op === 'absent'"
                         [attr.aria-label]="'Value of condition ' + (i + 1)">
                  <button type="button" class="icon" (click)="removeCondition(i)"
                          [attr.aria-label]="'Remove condition ' + (i + 1)">×</button>
                </div>
              }
              <button type="button" class="small" (click)="addCondition()">Add condition</button>
            </fieldset>
            <fieldset class="field wide checks">
              <legend>Return <small class="muted">(with the ID and display name)</small></legend>
              @for (p of properties(); track p.property) {
                @if (p.property !== 'displayName') {
                  <label class="inline"><input type="checkbox" [checked]="select().includes(p.property)"
                    (change)="toggleSelect(p.property)"> {{ p.name }}</label>
                }
              }
            </fieldset>
          }

          @if (kind() !== 'has') {
            <div class="form-grid">
              <div class="field">
                <label for="limit">Size limit</label>
                <input id="limit" type="number" min="1" max="500" [ngModel]="sizeLimit()" (ngModelChange)="setLimit($event)">
              </div>
            </div>
          }
          <div class="form-actions">
            @if (kind() !== 'has') {
              <button type="button" class="primary" (click)="run()" [disabled]="busy() || !request()">Run</button>
            }
            <button type="button" (click)="save()" [disabled]="busy() || !ready()">Save…</button>
          </div>
        </section>

        <aside class="side">
          <section class="card" aria-labelledby="perm-h">
            <h2 id="perm-h">What your application needs</h2>
            @if (permission(); as p) {
              <p class="small">Its own app registration in this tenant, with the Microsoft Graph <strong>application</strong>
                permission <code>{{ p }}</code> and an administrator's consent. Never use acme-directory-backend's
                secret: it can change everyone.</p>
            } @else {
              <p class="small">Nothing from Graph. People sign in to your application through Entra, and it asks for the
                scope <code>api://{{ s.apiAppId }}/access</code>.</p>
            }
          </section>
          @if (request(); as r) {
            <section class="card" aria-labelledby="req-h">
              <h2 id="req-h">Graph request</h2>
              <pre class="code">GET {{ decoded(r.path) }}</pre>
              @if (r.each) {<p class="small muted">then, for each result</p><pre class="code">GET {{ decoded(r.each) }}</pre>}
            </section>
          }
          <section class="card" aria-labelledby="saved-h">
            <h2 id="saved-h">Saved queries</h2>
            @if (saved().length) {
              <ul class="link-list">
                @for (q of saved(); track q.id) {
                  <li>
                    <button type="button" class="link" (click)="useSaved(q)">{{ q.name }}</button>
                    <small class="muted"> by {{ q.createdBy }}</small>
                    <button type="button" class="icon" (click)="deleteSaved(q)" [attr.aria-label]="'Delete ' + q.name">×</button>
                  </li>
                }
              </ul>
            } @else {
              <p class="muted small">None yet.</p>
            }
          </section>
        </aside>
      </div>

      <section class="card output-card" aria-label="Output">
        @if (error()) {<p class="alert error" role="alert">{{ error() }}</p>}
        <div class="tabs" role="tablist" aria-label="Output" (keydown)="tabKey($event)">
          @for (t of tabs(); track t) {
            <button type="button" role="tab" [id]="'tab-' + t" [attr.aria-controls]="'panel-' + t"
                    [attr.aria-selected]="shown() === t" [tabindex]="shown() === t ? 0 : -1" (click)="tab.set(t)">
              {{ t === 'results' ? 'Results' : 'Code' }}
              @if (t === 'results' && result(); as r) {<span class="count">{{ r.count }}</span>}
            </button>
          }
        </div>

        <div id="panel-results" role="tabpanel" aria-labelledby="tab-results" [hidden]="shown() !== 'results'">
          @if (result(); as r) {
            <h2 class="results-head">{{ r.count }} {{ r.count === 1 ? 'result' : 'results' }}
              <small class="muted">in {{ r.millis }} ms{{ r.truncated ? ' · stopped at the size limit (' + r.sizeLimit + ')' : '' }}</small></h2>
            @for (e of r.entries; track $index) {
              <details class="result">
                <summary>{{ e.dn }}</summary>
                <dl class="facts small">
                  @for (a of attrs(e.attributes); track a[0]) {
                    <dt>{{ shortName(a[0]) }}</dt><dd>@for (v of a[1]; track $index) {<div class="mono">{{ v }}</div>}</dd>
                  }
                </dl>
              </details>
            } @empty {
              <p class="muted">Nothing matches.</p>
            }
          } @else if (busy()) {
            <p class="muted">Asking Entra…</p>
          } @else if (!error()) {
            <p class="muted">Run the query to see the answer here. The Code tab has the same query for your application.</p>
          }
        </div>

        <div id="panel-code" role="tabpanel" aria-labelledby="tab-code" [hidden]="shown() !== 'code'">
          @if (ready()) {
            @if (kind() !== 'has') {
              <div class="java-bar">
                <div class="segmented" role="group" aria-label="Code for">
                  @for (f of flavours; track f.id) {
                    <button type="button" class="small" [attr.aria-pressed]="flavour() === f.id"
                            (click)="flavour.set(f.id)">{{ f.label }}</button>
                  }
                </div>
              </div>
            }
            <pre class="code java">{{ generated() }}</pre>
            <button type="button" class="small" (click)="copy(generated())">Copy code</button>
          } @else {
            <p class="muted">{{ kind() === 'holders' ? 'Pick a feature first.' : 'Pick a person first.' }}</p>
          }
        </div>
      </section>
    } @else if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    } @else {
      <p class="muted">Loading…</p>
    }
  `,
  styles: `
    .checks { border: 0; padding: 0; margin: 0 0 12px; display: flex; flex-wrap: wrap; gap: 6px 18px; }
    @media (min-width: 701px) {
      .condition { grid-template-columns: minmax(120px, 1.4fr) minmax(110px, 0.8fr) minmax(120px, 1.2fr) auto; }
    }
    .checks legend { font-weight: 600; padding: 0; margin-bottom: 6px; }
  `,
})
export class EntraQueryPage {
  private readonly api = inject(Api);
  private readonly injector = inject(Injector);

  protected readonly questions = QUESTIONS;
  protected readonly ops = OPS;
  protected readonly flavours = FLAVOURS;
  protected readonly people = PEOPLE;

  protected readonly schema = signal<GraphSchema | null>(null);
  protected readonly saved = signal<SavedQuery[]>([]);
  protected readonly result = signal<QueryResult | null>(null);
  protected readonly error = signal('');
  protected readonly busy = signal(false);

  protected readonly kind = signal<Kind>('has');
  protected readonly role = signal('');
  protected readonly roles = signal<string[]>([]);
  protected readonly person = signal<string[]>([]);
  protected readonly personLabels = signal<Record<string, string>>({});
  protected readonly resource = signal<'users' | 'groups'>('users');
  protected readonly join = signal<'and' | 'or'>('and');
  protected readonly conditions = signal<Condition[]>([]);
  protected readonly select = signal<string[]>([]);
  protected readonly sizeLimit = signal(100);
  protected readonly flavour = signal<Flavour>('sdk');
  protected readonly tab = signal<Tab>('results');

  protected readonly help = computed(() => QUESTIONS.find((q) => q.id === this.kind())!.help);
  protected readonly properties = computed(() => this.schema()?.[this.resource()] ?? []);
  protected readonly query = computed<GraphQuery>(() => {
    const kind = this.kind();
    const userId = this.person()[0] ?? '';
    switch (kind) {
      case 'has': return { kind, role: this.role() };
      case 'holders': return { kind, roles: this.roles() };
      case 'search': return { kind, resource: this.resource(), join: this.join(), conditions: this.conditions(),
        select: this.select() };
      default: return { kind, userId, label: this.personLabels()[userId] ?? '' };
    }
  });
  protected readonly request = computed(() => {
    const s = this.schema();
    return s ? toRequest(this.query(), s, this.sizeLimit()) : null;
  });
  protected readonly ready = computed(() => this.kind() === 'has' ? !!this.role() : !!this.request());
  protected readonly permission = computed(() => permission(this.query()));
  protected readonly generated = computed(() => {
    const s = this.schema();
    return s && this.ready() ? code(this.query(), s, this.sizeLimit(), this.flavour()) : '';
  });
  /** A token check has nothing to run. */
  protected readonly tabs = computed<Tab[]>(() => this.kind() === 'has' ? ['code'] : ['results', 'code']);
  protected readonly shown = computed<Tab>(() => this.kind() === 'has' ? 'code' : this.tab());

  constructor() {
    this.api.graphSchema().subscribe({
      next: (s) => {
        this.role.set((s.features.find((f) => f.value === 'tester') ?? s.features[0])?.value ?? '');
        this.conditions.set([this.startingCondition(s, 'users')]);
        this.schema.set(s);
      },
      error: (e) => this.error.set(errorMessage(e)),
    });
    this.loadSaved();
  }

  private startingCondition(s: GraphSchema, resource: 'users' | 'groups'): Condition {
    const end = resource === 'users' ? '_acmeUserType' : '_acmeAccountLevel';
    return { property: s[resource].find((p) => p.property.endsWith(end))?.property ?? 'displayName', op: 'eq',
      value: resource === 'users' ? 'agent' : 'agency' };
  }

  protected choose(kind: Kind): void {
    this.kind.set(kind);
    this.clearOutput();
  }

  protected chooseResource(resource: 'users' | 'groups'): void {
    this.resource.set(resource);
    this.conditions.set([this.startingCondition(this.schema()!, resource)]);
    this.select.set([]);
    this.clearOutput();
  }

  private clearOutput(): void {
    this.result.set(null);
    this.error.set('');
  }

  protected toggleRole(value: string): void {
    this.roles.update((r) => r.includes(value) ? r.filter((x) => x !== value) : [...r, value]);
  }

  protected toggleSelect(property: string): void {
    this.select.update((r) => r.includes(property) ? r.filter((x) => x !== property) : [...r, property]);
  }

  protected change(i: number, to: Partial<Condition>): void {
    this.conditions.update((all) => all.map((c, j) => j === i ? { ...c, ...to } : c));
  }

  protected addCondition(): void {
    this.conditions.update((c) => [...c, { property: 'displayName', op: 'startswith', value: '' }]);
  }

  protected removeCondition(i: number): void {
    this.conditions.update((c) => c.filter((_, j) => j !== i));
  }

  protected setLimit(n: number | null): void {
    this.sizeLimit.set(Math.min(500, Math.max(1, Math.trunc(Number(n)) || 1)));
  }

  protected run(): void {
    const r = this.request();
    if (!r) return;
    this.busy.set(true);
    this.clearOutput();
    this.tab.set('results');
    this.api.runGraphQuery(r).subscribe({
      next: (found) => {
        this.busy.set(false);
        this.result.set(found);
        this.revealOutput();
      },
      error: (e) => {
        this.busy.set(false);
        this.error.set(errorMessage(e));
        this.revealOutput();
      },
    });
  }

  private revealOutput(): void {
    afterNextRender(() => document.querySelector('.output-card')?.scrollIntoView({ block: 'nearest' }),
      { injector: this.injector });
  }

  protected save(): void {
    const name = prompt('Name for this query');
    if (!name?.trim()) return;
    this.api.saveGraphQuery({ name: name.trim(), query: this.query() }).subscribe({
      next: () => this.loadSaved(),
      error: (e) => this.error.set(errorMessage(e)),
    });
  }

  protected useSaved(s: SavedQuery): void {
    const q = JSON.parse(s.filter) as GraphQuery;
    this.choose(q.kind);
    if (q.kind === 'has') this.role.set(q.role);
    else if (q.kind === 'holders') this.roles.set(q.roles);
    else if (q.kind === 'search') {
      this.resource.set(q.resource);
      this.join.set(q.join);
      this.conditions.set(q.conditions);
      this.select.set(q.select);
    } else {
      this.personLabels.set({ [q.userId]: q.label || s.name });
      this.person.set([q.userId]);
    }
  }

  protected deleteSaved(s: SavedQuery): void {
    if (!confirm(`Delete the saved query “${s.name}”?`)) return;
    this.api.deleteSavedQuery(s.id).subscribe({ next: () => this.loadSaved(), error: (e) => this.error.set(errorMessage(e)) });
  }

  private loadSaved(): void {
    this.api.savedQueries().subscribe({ next: (s) => this.saved.set(s), error: () => this.saved.set([]) });
  }

  /** Arrow keys, Home and End move between tabs (WAI-ARIA tabs pattern, automatic activation). */
  protected tabKey(ev: KeyboardEvent): void {
    const to: Record<string, Tab> = { ArrowRight: 'code', End: 'code', ArrowLeft: 'results', Home: 'results' };
    const next = to[ev.key];
    if (!next || !this.tabs().includes(next)) return;
    ev.preventDefault();
    this.tab.set(next);
    document.getElementById('tab-' + next)?.focus();
  }

  protected attrs(a: Record<string, string[]>): [string, string[]][] {
    return Object.entries(a);
  }

  /** extension_0123…_acmeUserType reads better as acmeUserType. */
  protected shortName(property: string): string {
    return property.replace(/^extension_[0-9a-f]{32}_/, '');
  }

  protected decoded(path: string): string {
    return decodeURIComponent(path);
  }

  protected copy(text: string): void {
    navigator.clipboard?.writeText(text);
  }
}
