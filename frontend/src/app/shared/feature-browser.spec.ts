import { FeatureRow, chosenValues, filterFeatures, keyOf, valueOf } from './feature-browser';

const ROWS: FeatureRow[] = [
  { value: 'f1', name: 'directory', displayName: 'InsureDirectory', description: 'Directory maintenance app',
    permissions: [
      { value: 'p1', name: 'view-entries', displayName: 'View entries', description: null },
      { value: 'p2', name: 'run-queries', displayName: 'Run directory queries', description: 'LDAP or Graph' },
    ] },
  { value: 'f2', name: 'quoting', displayName: null, description: null, permissions: [] },
];

describe('filterFeatures', () => {
  it('keeps everything for an empty filter', () => {
    expect(filterFeatures(ROWS, '  ')).toBe(ROWS);
  });

  it('matches a feature by name, display name or description, with all its permissions', () => {
    for (const q of ['QUOT', 'insuredirectory', 'maintenance']) {
      const out = filterFeatures(ROWS, q);
      expect(out).toHaveLength(1);
    }
    expect(filterFeatures(ROWS, 'maintenance')[0].permissions).toHaveLength(2);
  });

  it('shows a matching permission under its feature, without the others', () => {
    const out = filterFeatures(ROWS, 'graph');
    expect(out.map((f) => f.name)).toEqual(['directory']);
    expect(out[0].permissions.map((p) => p.name)).toEqual(['run-queries']);
    expect(ROWS[0].permissions).toHaveLength(2);
  });

  it('finds nothing when nothing matches', () => {
    expect(filterFeatures(ROWS, 'billing')).toEqual([]);
  });
});

describe('the values the field holds', () => {
  const summary = { id: 'feature:claims', dn: 'claims', rdn: 'claims', cn: 'claims', displayName: null, mail: null,
    description: null, managedBy: null, locked: false, deactivated: false, underwritingCompany: null };

  it('are IDs with Entra and DNs with OpenLDAP', () => {
    expect(valueOf(summary, true)).toBe('feature:claims');
    expect(valueOf({ ...summary, id: 'Y249Y2xhaW1z', dn: 'cn=claims,ou=features,dc=x' }, false))
      .toBe('cn=claims,ou=features,dc=x');
  });

  it('keep held values as written and in place, add new ones once, and ignore case', () => {
    const before = ['CN=A,ou=f', 'unlisted'];
    const chosen = new Set(['cn=a,ou=f', 'unlisted', 'f1', 'p1'].map(keyOf));
    expect(chosenValues(before, chosen, ROWS)).toEqual(['CN=A,ou=f', 'unlisted', 'f1', 'p1']);
  });

  it('drop what is no longer chosen', () => {
    expect(chosenValues(['f1', 'f2'], new Set(['f2']), ROWS)).toEqual(['f2']);
  });
});
