import { GraphSchema } from '../core/api';
import { GraphQuery, buildFilter, code, conditionFilter, isMultiValued, permission, toRequest } from './graph-query';

const X = 'extension_11111111222233334444555555555555_';
const schema: GraphSchema = {
  apiAppId: '11111111-2222-3333-4444-555555555555', servicePrincipalId: 'sp-1', issuer: 'https://issuer/v2.0',
  jwksUri: 'https://keys', features: [{ id: 'r-1', value: 'tester', displayName: null },
    { id: 'r-2', value: 'directory.view-entries', displayName: null }], users: [], groups: [],
};
const search = (over: Partial<Extract<GraphQuery, { kind: 'search' }>> = {}): Extract<GraphQuery, { kind: 'search' }> =>
  ({ kind: 'search', resource: 'users', join: 'and', conditions: [], select: [], ...over });

describe('query builder for Microsoft Graph', () => {
  it('writes conditions, doubling quotes and using any() for lists', () => {
    const f = (property: string, op: Parameters<typeof conditionFilter>[0]['op'], value = '') =>
      conditionFilter({ property, op, value }, isMultiValued);
    expect(f('surname', 'eq', "O'Brien")).toBe("surname eq 'O''Brien'");
    expect(f('mail', 'endswith', '.com')).toBe("endswith(mail,'.com')");
    expect(f('mail', 'present')).toBe('mail ne null');
    expect(f('accountEnabled', 'eq', 'True')).toBe('accountEnabled eq true');
    expect(f(X + 'acmePolicyNumber', 'eq', 'P-1')).toBe(`${X}acmePolicyNumber/any(v:v eq 'P-1')`);
    expect(f(X + 'acmePolicyNumber', 'ne', 'P-1')).toBe(`not(${X}acmePolicyNumber/any(v:v eq 'P-1'))`);
  });

  it('leaves out unfinished conditions and joins the rest', () => {
    expect(buildFilter(search({ join: 'or', conditions: [{ property: 'city', op: 'eq', value: 'Dayton' },
      { property: 'city', op: 'eq', value: '' }, { property: 'mail', op: 'absent', value: '' }] }), isMultiValued))
      .toBe("city eq 'Dayton' or mail eq null");
    expect(toRequest(search(), schema, 10)!.path).toBe('/users?$select=id%2CdisplayName&$count=true&$top=10');
  });

  it('asks for grants directly and expands them downwards, never through transitive memberships of the person', () => {
    const r = toRequest({ kind: 'accounts', userId: 'u-1', label: '' }, schema, 10)!;
    expect(r.path).toContain('/users/u-1/memberOf/microsoft.graph.group?');
    expect(r.each).toContain('/groups/{id}/transitiveMembers/microsoft.graph.group?');
    for (const flavour of ['sdk', 'http', 'curl'] as const) {
      const c = code({ kind: 'accounts', userId: 'u-1', label: '' }, schema, 10, flavour);
      expect(c).not.toContain('transitiveMemberOf');
      expect(c).toMatch(/transitiveMembers/);
    }
  });

  it('waits for what is missing', () => {
    expect(toRequest({ kind: 'features', userId: '', label: '' }, schema, 10)).toBeNull();
    expect(toRequest({ kind: 'holders', roles: [] }, schema, 10)).toBeNull();
    expect(toRequest({ kind: 'has', role: 'tester' }, schema, 10)).toBeNull();
  });

  it('names the smallest permission, and takes every credential from the environment', () => {
    const queries: GraphQuery[] = [{ kind: 'features', userId: 'u-1', label: '' }, { kind: 'holders', roles: ['tester'] }, search()];
    expect(queries.map(permission)).toEqual(['Directory.Read.All', 'Application.Read.All', 'User.Read.All']);
    expect(permission({ kind: 'has', role: 'tester' })).toBeNull();
    for (const q of queries) {
      for (const flavour of ['sdk', 'http', 'curl'] as const) {
        const c = code(q, schema, 25, flavour);
        expect(c).toContain(permission(q)!);
        expect(c).toContain('ENTRA_CLIENT_SECRET');
        expect(c).not.toContain('acme-directory-backend');
      }
    }
  });

  it('checks the signed-in person from their token alone', () => {
    const c = code({ kind: 'has', role: 'tester' }, schema, 10, 'sdk');
    expect(c).toContain('static final String FEATURE = "tester";');
    expect(c).toContain('.setExpectedIssuer(ISSUER)');
    expect(c).toContain('.setExpectedAudience(AUDIENCE)');
    expect(c).not.toContain('ENTRA_CLIENT_SECRET');
  });
});
