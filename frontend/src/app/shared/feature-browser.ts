import { Component, ElementRef, computed, inject, input, output, signal, viewChild } from '@angular/core';
import { forkJoin, map, of, switchMap } from 'rxjs';
import { Api, EntrySummary } from '../core/api';
import { Session } from '../core/session';

/** A feature with its permissions, as the window shows them. */
export interface FeatureRow {
  value: string;
  name: string;
  displayName: string | null;
  description: string | null;
  permissions: PermissionRow[];
}

export interface PermissionRow {
  value: string;
  name: string;
  displayName: string | null;
  description: string | null;
}

/** What the window hands back on Apply: the grants, and labels for the ones it added. */
export interface FeatureChoice {
  values: string[];
  labels: Record<string, string>;
}

/**
 * Every feature and its permissions in a window, with their descriptions and a filter, for granting features
 * without knowing their names. Nothing changes until Apply; the entry is saved with the form as usual.
 */
@Component({
  selector: 'app-feature-browser',
  template: `
    <dialog #dialog class="modal feature-browser" aria-labelledby="fb-title" (cancel)="cancel($event)">
      <header class="modal-head">
        <h2 id="fb-title">Features</h2>
        <p class="muted small">Granting a feature grants all of its permissions.</p>
      </header>
      <label class="sr-only" for="fb-filter">Filter features</label>
      <input #filterBox id="fb-filter" type="search" placeholder="Filter by name or description…" autocomplete="off"
             [value]="filter()" (input)="filter.set($any($event.target).value)">
      <div class="modal-body">
        @if (loading()) {
          <p class="muted">Loading features…</p>
        } @else if (failed()) {
          <p class="alert error" role="alert">{{ failed() }}</p>
        } @else if (!shown().length) {
          <p class="muted">{{ rows().length ? 'No feature matches the filter.' : 'There are no features.' }}</p>
        } @else {
          <ul class="feature-list">
            @for (f of shown(); track f.value) {
              <li>
                <label class="feature-row">
                  <input type="checkbox" [checked]="has(f.value)" (change)="toggleFeature(f)">
                  <span>
                    <strong>{{ f.name }}</strong>
                    @if (f.displayName && f.displayName !== f.name) {<span class="muted"> · {{ f.displayName }}</span>}
                    @if (f.description) {<span class="desc">{{ f.description }}</span>}
                  </span>
                </label>
                @if (f.permissions.length) {
                  <ul class="permission-list" [attr.aria-label]="'Permissions of ' + f.name">
                    @for (p of f.permissions; track p.value) {
                      <li>
                        <label class="feature-row">
                          <input type="checkbox" [disabled]="has(f.value)"
                                 [checked]="has(f.value) || has(p.value)"
                                 (change)="togglePermission(p)">
                          <span>
                            {{ p.name }}
                            @if (p.displayName && p.displayName !== p.name) {
                              <span class="muted"> · {{ p.displayName }}</span>
                            }
                            @if (p.description) {<span class="desc">{{ p.description }}</span>}
                            @if (has(f.value)) {<span class="desc">Included in the feature</span>}
                          </span>
                        </label>
                      </li>
                    }
                  </ul>
                }
              </li>
            }
          </ul>
        }
      </div>
      <footer class="modal-foot">
        <span class="muted small" role="status">{{ chosenCount() }} selected</span>
        <button type="button" (click)="close()">Cancel</button>
        <button type="button" class="primary" (click)="apply()" [disabled]="loading() || !!failed()">Apply</button>
      </footer>
    </dialog>
  `,
})
export class FeatureBrowser {
  private readonly api = inject(Api);
  private readonly session = inject(Session);
  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');
  private readonly filterBox = viewChild.required<ElementRef<HTMLInputElement>>('filterBox');

  /** The values the field holds now. */
  readonly values = input<string[]>([]);
  readonly applied = output<FeatureChoice>();

  protected readonly rows = signal<FeatureRow[]>([]);
  protected readonly loading = signal(false);
  protected readonly failed = signal<string | null>(null);
  protected readonly filter = signal('');
  /** The chosen grants, by key: see keyOf. */
  protected readonly chosen = signal<Set<string>>(new Set());

  protected readonly shown = computed(() => filterFeatures(this.rows(), this.filter()));
  protected readonly chosenCount = computed(() => {
    const known = new Set(this.rows().flatMap((f) => [f.value, ...f.permissions.map((p) => p.value)]).map(keyOf));
    return [...this.chosen()].filter((k) => known.has(k)).length;
  });

  /** Opens the window with the field's current values, reading the features each time (they can change). */
  open(): void {
    this.chosen.set(new Set(this.values().map(keyOf)));
    const entra = this.session.entra();
    this.filter.set('');
    this.failed.set(null);
    this.loading.set(true);
    this.dialog().nativeElement.showModal();
    this.filterBox().nativeElement.focus();
    this.api.list('feature').pipe(
      switchMap((features) => (features.items.length
        ? forkJoin(features.items.map((f) => this.api.list('permission', undefined, f.id).pipe(
          map((perms) => toRow(f, perms.items, entra)))))
        : of([] as FeatureRow[]))),
    ).subscribe({
      next: (rows) => {
        this.rows.set(rows);
        this.loading.set(false);
      },
      error: () => {
        this.failed.set('The features could not be read. Close this window and try again.');
        this.loading.set(false);
      },
    });
  }

  protected has(value: string): boolean {
    return this.chosen().has(keyOf(value));
  }

  protected toggleFeature(f: FeatureRow): void {
    const next = new Set(this.chosen());
    if (next.has(keyOf(f.value))) {
      next.delete(keyOf(f.value));
    } else {
      next.add(keyOf(f.value));
      // The feature grants them all: separate grants of its permissions would only be clutter.
      f.permissions.forEach((p) => next.delete(keyOf(p.value)));
    }
    this.chosen.set(next);
  }

  protected togglePermission(p: PermissionRow): void {
    const next = new Set(this.chosen());
    if (next.has(keyOf(p.value))) next.delete(keyOf(p.value));
    else next.add(keyOf(p.value));
    this.chosen.set(next);
  }

  protected apply(): void {
    const labels: Record<string, string> = {};
    for (const f of this.rows()) {
      labels[f.value] = f.name;
      f.permissions.forEach((p) => (labels[p.value] = `${f.name} / ${p.name}`));
    }
    this.applied.emit({ values: chosenValues(this.values(), this.chosen(), this.rows()), labels });
    this.close();
  }

  protected cancel(event: Event): void {
    event.preventDefault();
    this.close();
  }

  protected close(): void {
    this.dialog().nativeElement.close();
  }
}

/**
 * The value the Features field holds for a listed feature or permission, as the type-ahead stores it: the DN with
 * OpenLDAP, the ID with Entra (feature:name, or the app role's ID). An Entra listing's dn is only a label.
 */
export function valueOf(e: EntrySummary, entra: boolean): string {
  return entra ? e.id : e.dn;
}

/** Values compared as the directory compares them: DNs and Entra IDs ignore case. */
export function keyOf(value: string): string {
  return value.toLowerCase();
}

/**
 * The field's values after Apply: held values still chosen stay as written and in their place (also any the window
 * does not list), then the newly chosen ones. A value never appears twice.
 */
export function chosenValues(before: string[], chosen: Set<string>, rows: FeatureRow[]): string[] {
  const out: string[] = [];
  const seen = new Set<string>();
  const listed = rows.flatMap((f) => [f.value, ...f.permissions.map((p) => p.value)]);
  for (const v of [...before, ...listed]) {
    const k = keyOf(v);
    if (chosen.has(k) && !seen.has(k)) {
      seen.add(k);
      out.push(v);
    }
  }
  return out;
}

function toRow(f: EntrySummary, perms: EntrySummary[], entra: boolean): FeatureRow {
  return {
    value: valueOf(f, entra), name: f.rdn, displayName: f.displayName, description: f.description,
    permissions: perms.map((p) => ({ value: valueOf(p, entra), name: p.rdn, displayName: p.displayName,
      description: p.description })),
  };
}

/** Features matching the filter, in name, display name or description; a permission's match shows its feature. */
export function filterFeatures(rows: FeatureRow[], filter: string): FeatureRow[] {
  const q = filter.trim().toLowerCase();
  if (!q) return rows;
  const hit = (r: { name: string; displayName: string | null; description: string | null }): boolean =>
    [r.name, r.displayName, r.description].some((s) => s?.toLowerCase().includes(q));
  return rows.flatMap((f) => {
    if (hit(f)) return [f];
    const perms = f.permissions.filter(hit);
    return perms.length ? [{ ...f, permissions: perms }] : [];
  });
}
