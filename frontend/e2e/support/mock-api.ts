import type { Page, Request, Route } from '@playwright/test';
import type {
  AuditRecord, Entry, EntryList, EntrySummary, GraphSchema, LookupItem, Me, QueryRequest, QueryResult, SavedQuery,
  MigrationReport, SchemaInfo, SyncStatus,
} from '../../src/app/core/api';
import { BASE, KINDS, MockKind, publicKinds } from './kinds';

/** One directory entry held by the mock. */
interface StoredEntry {
  dn: string;
  kind: string;
  attributes: Record<string, string[]>;
  managedBy: string | null;
  locked: boolean;
  deactivated: string | null;
  passwordReset: boolean;
  parentDn: string | null;
}

/** A request the app sent to the API, for assertions. */
export interface SeenRequest {
  method: string;
  path: string;
  query: URLSearchParams;
  headers: Record<string, string>;
  body: unknown;
}

export const FULL_ACCESS = ['view-entries', 'edit-entries', 'run-queries'];
export const TEMP_PASSWORD = 'Temp-Pass-For-E2E-1234';

export const id = (dn: string): string => Buffer.from(dn, 'utf8').toString('base64url');
const fromId = (i: string): string => Buffer.from(i, 'base64url').toString('utf8');
const kindOf = (k: string): MockKind | undefined => KINDS.find((x) => x.id === k);
const rdnValue = (dn: string): string => dn.split(',')[0].split('=')[1];
const parentOf = (dn: string): string => dn.slice(dn.indexOf(',') + 1);

const EXT = 'extension_11111111222233334444555555555555_';
/** What /api/query/schema answers when the directory is Microsoft Entra ID (me.directory = 'entra'). */
const GRAPH_SCHEMA: GraphSchema = {
  apiAppId: '11111111-2222-3333-4444-555555555555', servicePrincipalId: '99999999-0000-0000-0000-000000000000',
  issuer: 'https://tenant.ciamlogin.com/tenant/v2.0', jwksUri: 'https://acme.ciamlogin.com/tenant/discovery/v2.0/keys',
  features: [{ id: 'r-view', value: 'directory.view-entries', displayName: 'View entries' },
    { id: 'r-tester', value: 'tester', displayName: 'Policy tester' }],
  users: [{ name: 'acmeUserType (extension)', property: `${EXT}acmeUserType` },
    { name: 'displayName', property: 'displayName' }, { name: 'surname', property: 'surname' }],
  groups: [{ name: 'acmeAccountLevel (extension)', property: `${EXT}acmeAccountLevel` },
    { name: 'displayName', property: 'displayName' }],
};

const MIGRATION: MigrationReport = {
  generated: '2026-12-12T12:00:00Z', entraChecked: true, total: 3, ready: 1,
  accounts: [{ kind: 'agency', ldap: 2, entra: 1 }, { kind: 'client', ldap: 1, entra: 0 }],
  people: [
    { uid: 'nomail', name: 'Nora Mail', kind: 'member', email: null, source: 'csv', disabled: false, inEntra: false,
      accounts: 0, features: 0, policies: 1, notes: [],
      problems: [{ code: 'no-email', message: 'No email address, so there is nowhere to send a sign-in code' }] },
    { uid: 'pdoe', name: 'Pat Doe', kind: 'agent', email: 'pat@contoso.example', source: null, disabled: true,
      inEntra: false, accounts: 1, features: 0, policies: 0, notes: [],
      problems: [{ code: 'shared-email', message: 'Also the address of jdoe; in Entra each person needs their own' }] },
    { uid: 'kbrown', name: 'Kim Brown', kind: 'internal', email: 'kim@acme-mail.net', source: 'csv', disabled: false,
      inEntra: true, accounts: 0, features: 1, policies: 0, problems: [],
      notes: [{ code: 'several-emails', message: 'Has 2 email addresses; Entra keeps one, the first' }] },
  ],
};

/**
 * An in-memory stand-in for the InsureDirectory API (backend/routes/directory-api.camel.yaml),
 * installed on a page with page.route. It keeps the backend's rules that the UI depends on:
 * X-Requested-With on writes, ownership of Salesforce/CSV entries, no unlock while deactivated.
 */
export class MockApi {
  me: Me = { username: 'csr.one', name: 'Casey Rep', permissions: [...FULL_ACCESS] };
  /** Answer GET /api/me with 401 (the session has ended). */
  signedOut = false;
  /** What /auth/logout names as the next stop (Entra's sign-out page); none with the token service. */
  signOutUrl?: string;
  /** Make the next request to this path (method + path, e.g. "POST /api/query/run") fail. */
  failures = new Map<string, { status: number; error: string; message: string }>();
  /** The Salesforce sync: a started run ends at the second look after it. */
  sync: SyncStatus = { enabled: true, dryRun: false, running: false, last: null };
  private looksLeft = 0;
  migration: MigrationReport = MIGRATION;
  readonly requests: SeenRequest[] = [];
  readonly entries = new Map<string, StoredEntry>();
  readonly saved: SavedQuery[] = [];
  readonly audit: AuditRecord[] = [];
  private nextId = 1;

  constructor() {
    this.seed();
  }

  /** Requests the app made, optionally only those of one method and path prefix. */
  seen(method: string, pathPrefix: string): SeenRequest[] {
    return this.requests.filter((r) => r.method === method && r.path.startsWith(pathPrefix));
  }

  entry(dn: string): StoredEntry {
    const e = this.entries.get(dn.toLowerCase());
    if (!e) throw new Error('No entry ' + dn);
    return e;
  }

  async install(page: Page): Promise<void> {
    await page.route('**/api/**', (route, request) => this.handle(route, request));
    await page.route('**/auth/logout', (route, request) => {
      this.record(request);
      return this.signOutUrl ? route.fulfill({ json: { signedOut: true, signOutUrl: this.signOutUrl } })
        : route.fulfill({ status: 204 });
    });
    // Where the app sends the browser to sign in: a stand-in for the token service's login page.
    await page.route('**/auth/login**', (route) =>
      route.fulfill({ contentType: 'text/html', body: '<!doctype html><title>Sign in</title><h1>Mock sign-in</h1>' }));
  }

  // ---------------------------------------------------------------- data

  private add(kind: string, dn: string, attributes: Record<string, string[]>,
              opts: Partial<Pick<StoredEntry, 'managedBy' | 'locked' | 'deactivated' | 'passwordReset'>> = {}): void {
    const k = kindOf(kind)!;
    this.entries.set(dn.toLowerCase(), {
      dn, kind, attributes: { [k.rdnAttribute]: [rdnValue(dn)], ...attributes }, managedBy: opts.managedBy ?? null,
      locked: opts.locked ?? false, deactivated: opts.deactivated ?? null, passwordReset: opts.passwordReset ?? false,
      parentDn: k.baseRdn ? null : parentOf(dn),
    });
  }

  private seed(): void {
    const agencies = `ou=agencies,ou=accounts,${BASE}`;
    const people = `ou=people,${BASE}`;
    const uw = `cn=acme-casualty,ou=underwritingCompanies,${BASE}`;
    const features = `ou=features,${BASE}`;

    this.add('underwritingCompany', uw, { displayName: ['Acme Casualty Company'] });
    this.add('underwritingCompany', `cn=acme-life,ou=underwritingCompanies,${BASE}`,
      { displayName: ['Acme Life Insurance Company'] });

    this.add('feature', `cn=directory,${features}`,
      { displayName: ['InsureDirectory'], description: ['Directory maintenance app'] });
    for (const p of FULL_ACCESS) this.add('permission', `cn=${p},cn=directory,${features}`, {});
    this.add('feature', `cn=quoting,${features}`, { displayName: ['Quoting'], description: ['Rating and quotes'] });
    this.add('permission', `cn=read-quotes,cn=quoting,${features}`,
      { displayName: ['Read quotes'], description: ['See premiums on saved quotes'] });

    this.add('agency', `cn=A100,${agencies}`, { displayName: ['Northwind Brokers'], acmeSalesforceId: ['001A100'] },
      { managedBy: 'salesforce' });
    this.add('agreement', `cn=A100-01,cn=A100,${agencies}`,
      { displayName: ['Commercial auto'], acmeUnderwritingCompanyDN: [uw] }, { managedBy: 'salesforce' });
    this.add('book', `cn=A100-01-B1,cn=A100-01,cn=A100,${agencies}`, { displayName: ['Fleet book'] },
      { managedBy: 'salesforce' });
    this.add('agency', `cn=A200,${agencies}`, { displayName: ['Contoso Agency'] });
    this.add('client', `cn=C9000,ou=clients,ou=accounts,${BASE}`, { displayName: ['Client 9000'] });

    this.add('agent', `uid=jsmith,ou=agents,${people}`, {
      givenName: ['Jane'], sn: ['Smith'], cn: ['Jane Smith'], mail: ['jsmith@northwind.example'],
      acmeAccountDN: [`cn=A100,${agencies}`], acmeSalesforceId: ['005JS'],
    }, { managedBy: 'salesforce' });
    this.add('agent', `uid=pdoe,ou=agents,${people}`, {
      givenName: ['Pat'], sn: ['Doe'], cn: ['Pat Doe'], mail: ['pdoe@contoso.example'],
    }, { locked: true });
    this.add('agent', `uid=gone,ou=agents,${people}`, { sn: ['Gone'], cn: ['Gone Agent'] },
      { managedBy: 'salesforce', locked: true, deactivated: '20261101000000Z' });
    this.add('internal', `uid=kbrown,ou=internal,${people}`, {
      givenName: ['Kim'], sn: ['Brown'], cn: ['Kim Brown'], mail: ['kbrown@acmeinsurance.example'],
    }, { managedBy: 'csv' });
    // Hand-made, so every field can be changed: one permission of the directory feature.
    this.add('internal', `uid=tlee,ou=internal,${people}`, {
      givenName: ['Toni'], sn: ['Lee'], cn: ['Toni Lee'],
      // Written in other capitals than the feature's own DN: the browser must still see it as held.
      acmeFeatureDN: [`CN=run-queries,cn=directory,${features}`],
    });
    this.add('member', `uid=m100001,ou=members,${people}`, {
      sn: ['Member'], cn: ['First Member'], acmePolicyNumber: ['P-1001', 'P-1002'],
    }, { managedBy: 'csv' });

    this.saved.push({
      id: this.nextId++, name: 'All agents', description: null, baseDn: `ou=agents,${people}`, scope: 'ONE',
      filter: '(objectClass=inetOrgPerson)', attributes: 'uid,mail', createdBy: 'dev.one',
      createdAt: '2026-11-21T10:00:00Z',
    });
    this.audit.push({
      id: this.nextId++, at: '2026-11-10T14:00:00Z', actor: 'former.csr', action: 'delete', kind: 'client',
      dn: `cn=C8000,ou=clients,ou=accounts,${BASE}`, details: null,
    });
    this.audit.push({
      id: this.nextId++, at: '2026-11-21T09:30:00Z', actor: 'csr.two', action: 'update', kind: 'agent',
      dn: `uid=pdoe,ou=agents,${people}`, details: 'mail',
    });
  }

  // ---------------------------------------------------------------- views

  private summary(e: StoredEntry): EntrySummary {
    const a = e.attributes;
    const uwDn = a['acmeUnderwritingCompanyDN']?.[0];
    // Entra lists features and permissions with their path as dn; the field holds their id.
    const entraRole = this.me.directory === 'entra' && ['feature', 'permission'].includes(e.kind);
    return {
      id: id(e.dn), dn: entraRole ? this.path(e) : e.dn, rdn: rdnValue(e.dn), cn: a['cn']?.[0] ?? null,
      displayName: a['displayName']?.[0] ?? null, mail: a['mail']?.[0] ?? null,
      description: a['description']?.[0] ?? null, managedBy: e.managedBy, locked: e.locked,
      deactivated: e.deactivated !== null, underwritingCompany: uwDn ? rdnValue(uwDn) : null,
    };
  }

  private path(e: StoredEntry): string {
    const parent = e.parentDn ? this.entries.get(e.parentDn.toLowerCase()) : undefined;
    return parent && parent.kind === 'feature' ? `${rdnValue(parent.dn)}/${rdnValue(e.dn)}` : rdnValue(e.dn);
  }

  private view(e: StoredEntry): Entry {
    const k = kindOf(e.kind)!;
    const editable = e.managedBy
      ? k.editableWhenManaged
      : k.fields.filter((f) => f.type !== 'READONLY').map((f) => f.attribute);
    const labels: Record<string, string> = {};
    for (const values of Object.values(e.attributes)) {
      for (const v of values) {
        const target = this.entries.get(v.toLowerCase());
        if (target) labels[v] = this.label(target);
      }
    }
    const parent = e.parentDn ? this.entries.get(e.parentDn.toLowerCase()) : undefined;
    return {
      id: id(e.dn), dn: e.dn, kind: e.kind, rdn: rdnValue(e.dn), label: this.label(e),
      ...(parent ? { parentId: id(parent.dn), parentLabel: this.label(parent) } : {}),
      managedBy: e.managedBy, editable, deletable: !e.managedBy,
      attributes: e.attributes, labels,
      ...(k.group === 'People' ? {
        status: {
          locked: e.locked, lockedUntilUnlocked: e.locked, passwordReset: e.passwordReset,
          deactivated: e.deactivated, passwordChanged: null,
        },
      } : {}),
      meta: { created: '20261120120000Z', modified: '20261121071359Z', modifiedBy: `cn=svc-sync,ou=services,${BASE}` },
    };
  }

  private label(e: StoredEntry): string {
    const name = e.attributes['displayName']?.[0] ?? e.attributes['cn']?.[0];
    const rdn = rdnValue(e.dn);
    return name && name !== rdn ? `${rdn} · ${name}` : rdn;
  }

  private ofKind(kind: string): StoredEntry[] {
    return [...this.entries.values()].filter((e) => e.kind === kind);
  }

  private matches(e: StoredEntry, q: string): boolean {
    const s = q.toLowerCase();
    return [rdnValue(e.dn), ...(e.attributes['cn'] ?? []), ...(e.attributes['displayName'] ?? []),
      ...(e.attributes['mail'] ?? [])].some((v) => v.toLowerCase().includes(s));
  }

  // ---------------------------------------------------------------- routing

  private record(request: Request): SeenRequest {
    const url = new URL(request.url());
    let body: unknown = null;
    const raw = request.postData();
    if (raw) {
      try {
        body = JSON.parse(raw);
      } catch {
        body = raw;
      }
    }
    const seen = { method: request.method(), path: url.pathname, query: url.searchParams, headers: request.headers(),
      body };
    this.requests.push(seen);
    return seen;
  }

  private async handle(route: Route, request: Request): Promise<void> {
    const r = this.record(request);
    const failure = this.failures.get(`${r.method} ${r.path}`);
    if (failure) {
      this.failures.delete(`${r.method} ${r.path}`);
      return json(route, failure.status, { error: failure.error, message: failure.message });
    }
    if (this.signedOut) return json(route, 401, { error: 'unauthenticated', message: 'Sign in first.' });
    if (r.method !== 'GET' && r.headers['x-requested-with'] !== 'InsureDirectory') {
      return json(route, 403, { error: 'csrf', message: 'Missing X-Requested-With.' });
    }
    try {
      const [status, body] = this.dispatch(r);
      return json(route, status, body);
    } catch (e) {
      if (e instanceof ApiError) return json(route, e.status, { error: e.code, message: e.message });
      throw e;
    }
  }

  private dispatch(r: SeenRequest): [number, unknown] {
    const p = r.path.replace(/^\/api/, '').split('/').filter(Boolean);
    const route = `${r.method} /${p[0] ?? ''}`;
    switch (route) {
      case 'GET /me':
        return [200, this.me];
      case 'GET /kinds':
        return [200, publicKinds()];
      case 'GET /lookup':
        return [200, this.lookup(r.query.get('kinds')?.split(',') ?? [], r.query.get('q') ?? '')];
      case 'GET /sync':
        this.need('run-sync');
        if (this.sync.running && --this.looksLeft <= 0) {
          this.sync = { ...this.sync, running: false, last: { sync: 'salesforce', started: '2026-12-12T12:00:00Z',
            seconds: 3.2, counts: { 'accounts.created': 2, 'accounts.skippedOtherTypes': 1, errors: 1 },
            errors: ['agent jdoe: Someone already signs in with jdoe@contoso.example'], warnings: [] } };
        }
        return [200, this.sync];
      case 'POST /sync':
        this.need('run-sync');
        if (!this.sync.enabled) throw new ApiError(409, 'sync_disabled', 'The Salesforce sync is turned off.');
        this.sync = { ...this.sync, running: true };
        this.looksLeft = 2;
        return [200, this.sync];
      case 'GET /migration':
        this.need('edit-entries');
        return [200, this.migration];
      case 'GET /audit': {
        // Same rules as AuditLog.recent: q substring, actor whole name (any case), action exact, [from, to).
        const q = (r.query.get('q') ?? '').toLowerCase();
        const actor = (r.query.get('actor') ?? '').toLowerCase();
        const action = r.query.get('action') ?? '';
        const from = r.query.get('from') ? Date.parse(r.query.get('from')!) : null;
        const to = r.query.get('to') ? Date.parse(r.query.get('to')!) : null;
        if (from !== null && to !== null && from >= to) throw new ApiError(400, 'bad_request', 'from must be before to.');
        const rows = [...this.audit].reverse()
          .filter((a) => !q || [a.actor, a.dn, a.action].some((v) => v.toLowerCase().includes(q)))
          .filter((a) => !actor || a.actor.toLowerCase() === actor)
          .filter((a) => !action || a.action === action)
          .filter((a) => from === null || Date.parse(a.at) >= from)
          .filter((a) => to === null || Date.parse(a.at) < to)
          .slice(0, Number(r.query.get('limit') ?? 200));
        return [200, rows];
      }
      case 'GET /query':
      case 'POST /query':
      case 'DELETE /query':
        this.need('run-queries');
        return this.query(r, p.slice(1));
      case 'GET /entries':
      case 'POST /entries':
      case 'PUT /entries':
      case 'DELETE /entries':
        return this.entriesApi(r, p.slice(1));
      default:
        throw new ApiError(404, 'not_found', `No route ${route}`);
    }
  }

  private need(permission: string): void {
    if (!this.me.permissions.includes(permission)) {
      throw new ApiError(403, 'forbidden', `You need the ${permission} permission.`);
    }
  }

  private entriesApi(r: SeenRequest, p: string[]): [number, unknown] {
    const k = kindOf(p[0]);
    if (!k) throw new ApiError(404, 'unknown_kind', 'Unknown kind of entry.');
    if (r.method === 'GET' && p.length === 1) return [200, this.list(k, r.query.get('q'), r.query.get('parent'))];
    if (r.method === 'POST' && p.length === 1) {
      this.need('edit-entries');
      const body = r.body as { attributes: Record<string, string[]>; parentId: string | null };
      return [201, this.view(this.create(k, normalizeAddress(body.attributes), body.parentId))];
    }
    const e = this.entries.get(fromId(p[1]).toLowerCase());
    if (!e || e.kind !== k.id) throw new ApiError(404, 'not_found', 'No such entry.');
    if (r.method === 'GET') return [200, this.view(e)];
    this.need('edit-entries');
    const action = `${r.method} ${p[2] ?? ''}`;
    switch (action) {
      case 'PUT ': {
        const attrs = normalizeAddress((r.body as { attributes: Record<string, string[]> }).attributes);
        const allowed = this.view(e).editable.map((a) => a.toLowerCase());
        const refused = Object.keys(attrs).filter((a) => !allowed.includes(a.toLowerCase()));
        if (refused.length) {
          throw new ApiError(409, 'managed', `Maintained by ${e.managedBy}: ${refused.join(', ')} cannot change here.`);
        }
        for (const [a, v] of Object.entries(attrs)) {
          if (v.length) e.attributes[a] = v;
          else delete e.attributes[a];
        }
        this.log('update', e, Object.keys(attrs).join(', '));
        return [200, this.view(e)];
      }
      case 'DELETE ':
        if (e.managedBy) throw new ApiError(409, 'managed', `Maintained by ${e.managedBy}; delete it there.`);
        this.entries.delete(e.dn.toLowerCase());
        this.log('delete', e, null);
        return [200, { deleted: true }];
      case 'POST lock':
        e.locked = true;
        this.log('lock', e, null);
        return [200, this.view(e)];
      case 'POST unlock':
        if (e.deactivated) throw new ApiError(409, 'deactivated', 'Deactivated by its source.');
        e.locked = false;
        this.log('unlock', e, null);
        return [200, this.view(e)];
      case 'POST password-reset':
        e.passwordReset = true;
        this.log('password-reset', e, null);
        return [200, { temporaryPassword: TEMP_PASSWORD, entry: this.view(e) }];
      default:
        throw new ApiError(404, 'not_found', `No route ${action}`);
    }
  }

  private list(k: MockKind, q: string | null, parent: string | null): EntryList {
    const parentDn = parent ? fromId(parent) : null;
    const parentEntry = parentDn ? this.entries.get(parentDn.toLowerCase()) : undefined;
    const items = this.ofKind(k.id)
      .filter((e) => !parentDn || e.parentDn?.toLowerCase() === parentDn.toLowerCase())
      .filter((e) => !q || this.matches(e, q))
      .map((e) => this.summary(e))
      .sort((a, b) => a.rdn.localeCompare(b.rdn));
    return { kind: k.id, parentId: parent, parentLabel: parentEntry ? this.label(parentEntry) : null,
      truncated: false, limit: 200, items };
  }

  private create(k: MockKind, attributes: Record<string, string[]>, parentId: string | null): StoredEntry {
    const rdn = attributes[k.rdnAttribute]?.[0];
    if (!rdn) throw new ApiError(400, 'invalid', `${k.rdnAttribute} is required.`);
    const missing = k.fields.filter((f) => f.required && !attributes[f.attribute]?.length).map((f) => f.label);
    if (missing.length) throw new ApiError(400, 'invalid', `Required: ${missing.join(', ')}.`);
    const container = k.baseRdn ? `${k.baseRdn},${BASE}` : parentId ? fromId(parentId) : null;
    if (!container) throw new ApiError(400, 'invalid', 'A parent is required.');
    const dn = `${k.rdnAttribute}=${rdn},${container}`;
    if (this.entries.has(dn.toLowerCase())) throw new ApiError(409, 'exists', `${rdn} already exists.`);
    const attrs = { ...attributes };
    if (k.group === 'People' && !attrs['cn']) attrs['cn'] = [[attrs['givenName']?.[0], attrs['sn']?.[0]].join(' ').trim()];
    this.add(k.id, dn, attrs);
    const e = this.entry(dn);
    this.log('create', e, Object.keys(attributes).join(', '));
    return e;
  }

  private lookup(kinds: string[], q: string): LookupItem[] {
    return [...this.entries.values()]
      .filter((e) => kinds.includes(e.kind) && this.matches(e, q))
      .map((e) => ({ id: id(e.dn), dn: e.dn, kind: e.kind, kindLabel: kindOf(e.kind)!.label, label: this.label(e),
        displayName: e.attributes['displayName']?.[0] ?? null }));
  }

  private query(r: SeenRequest, p: string[]): [number, unknown] {
    const action = `${r.method} ${p[0] ?? ''}`;
    if (this.me.directory === 'entra') {
      if (action === 'GET schema') return [200, GRAPH_SCHEMA];
      if (action === 'POST saved') {
        const b = r.body as { name: string; query: { kind: string } };
        const s: SavedQuery = { id: this.nextId++, name: b.name, description: null, baseDn: 'entra',
          scope: b.query.kind, filter: JSON.stringify(b.query), attributes: '', createdBy: this.me.username,
          createdAt: '2026-12-01T12:00:00Z' };
        this.saved.push(s);
        return [201, s];
      }
      if (action === 'POST run') {
        const result: QueryResult = { filter: '', count: 1, truncated: false, sizeLimit: 100, millis: 3,
          entries: [{ dn: 'Jane Smith · tester', attributes: { appRole: ['tester'], [`${EXT}uid`]: ['jsmith'] } }] };
        return [200, result];
      }
    }
    if (action === 'GET schema') {
      const schema: SchemaInfo = {
        baseDn: BASE,
        attributes: [
          { name: 'uid', description: 'User name', dn: false, singleValued: false },
          { name: 'mail', description: 'Email', dn: false, singleValued: false },
          { name: 'acmeUserType', description: 'Type of user', dn: false, singleValued: true },
          { name: 'acmeAccountDN', description: 'Account grant', dn: true, singleValued: false },
        ],
        objectClasses: ['inetOrgPerson', 'acmeUser', 'acmeAgencyAccount'],
      };
      return [200, schema];
    }
    if (action === 'GET saved') return [200, this.saved];
    if (action === 'POST saved') {
      const b = r.body as QueryRequest & { name: string };
      const s: SavedQuery = { id: this.nextId++, name: b.name, description: null, baseDn: b.baseDn,
        scope: b.scope.toUpperCase(), filter: b.filter, attributes: b.attributes.join(','), createdBy: this.me.username,
        createdAt: '2026-12-01T12:00:00Z' };
      this.saved.push(s);
      return [201, s];
    }
    if (action === 'DELETE saved') {
      const i = this.saved.findIndex((s) => s.id === Number(p[1]));
      if (i >= 0) this.saved.splice(i, 1);
      return [204, null];
    }
    if (action === 'POST run') {
      const b = r.body as QueryRequest;
      const m = b.filter.match(/^\(acmeUserType=(\w+)\)$/);
      const hits = [...this.entries.values()]
        .filter((e) => e.dn.toLowerCase().endsWith(b.baseDn.toLowerCase()))
        .filter((e) => (m ? kindOf(e.kind)?.userType === m[1] : true));
      const limit = b.sizeLimit ?? 100;
      const result: QueryResult = {
        filter: b.filter, count: Math.min(hits.length, limit), truncated: hits.length > limit, sizeLimit: limit,
        millis: 3,
        entries: hits.slice(0, limit).map((e) => ({
          dn: e.dn,
          attributes: b.attributes.length
            ? Object.fromEntries(b.attributes.filter((a) => e.attributes[a]).map((a) => [a, e.attributes[a]]))
            : e.attributes,
        })),
      };
      return [200, result];
    }
    throw new ApiError(404, 'not_found', `No route ${action}`);
  }

  private log(action: string, e: StoredEntry, details: string | null): void {
    this.audit.push({ id: this.nextId++, at: '2026-12-01T12:00:00Z', actor: this.me.username, action, kind: e.kind,
      dn: e.dn, details });
  }
}

class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) {
    super(message);
  }
}

function json(route: Route, status: number, body: unknown): Promise<void> {
  return status === 204 || body === null
    ? route.fulfill({ status })
    : route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
}

/** As EntryService.normalizeAddress: a two-letter state in capitals, ZIP code as 12345 or 12345-6789, otherwise 400. */
function normalizeAddress(attributes: Record<string, string[]>): Record<string, string[]> {
  const out = { ...attributes };
  if (out['st']?.length) {
    const st = out['st'][0].trim();
    out['st'] = [/^[A-Za-z]{2}$/.test(st) ? st.toUpperCase() : st];
  }
  if (out['postalCode']?.length) {
    const raw = out['postalCode'][0].trim();
    const m = raw.match(/^(\d{5})(?:\s*-?\s*(\d{4}))?$/);
    if (!m) throw new ApiError(400, 'bad_request', `ZIP code must be 12345 or 12345-6789, not '${raw}'.`);
    out['postalCode'] = [m[2] ? `${m[1]}-${m[2]}` : m[1]];
  }
  return out;
}
