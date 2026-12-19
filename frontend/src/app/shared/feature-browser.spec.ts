import { FeatureRow, filterFeatures } from './feature-browser';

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
