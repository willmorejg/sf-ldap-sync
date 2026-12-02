import { AuditRecord } from '../core/api';
import { auditCsv, auditCsvName, csvField } from './audit-csv';

describe('audit CSV export', () => {
  it('quotes fields and doubles quotes', () => {
    expect(csvField('a "b", c')).toBe('"a ""b"", c"');
    expect(csvField(null)).toBe('""');
  });

  it('defuses spreadsheet formulas', () => {
    expect(csvField('=HYPERLINK("x")')).toBe('"\'=HYPERLINK(""x"")"');
    expect(csvField('-1')).toBe('"\'-1"');
    expect(csvField('cn=a,dc=b')).toBe('"cn=a,dc=b"');
  });

  it('writes a header, one row per record, CRLF and a BOM', () => {
    const r: AuditRecord = { id: 1, at: '2026-12-01T15:47:42Z', actor: 'csr.one', action: 'update', kind: 'agent',
      dn: 'uid=pdoe,ou=agents,ou=people,dc=acmeinsurance,dc=com', details: 'changed: mail, title' };
    const csv = auditCsv([r], () => 'LOCAL');
    expect(csv.startsWith('﻿"When (UTC)","When (local)","Who","Action","Kind","Entry","Details"\r\n')).toBe(true);
    expect(csv).toContain('"2026-12-01T15:47:42Z","LOCAL","csr.one","update","agent",'
      + '"uid=pdoe,ou=agents,ou=people,dc=acmeinsurance,dc=com","changed: mail, title"\r\n');
    expect(csv.split('\r\n')).toHaveLength(3);
  });

  it('names the file after the local time', () => {
    expect(auditCsvName(new Date(2026, 11, 1, 9, 5))).toBe('audit-log-20261201-0905.csv');
  });
});
