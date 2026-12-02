import { AuditRecord } from '../core/api';

/**
 * The audit records on screen as CSV (RFC 4180): a UTF-8 byte order mark so spreadsheet programs
 * read accents right, CRLF line ends, and every field quoted. A field starting with = + - @ or a
 * tab/CR is prefixed with ' so a spreadsheet does not run it as a formula (CSV injection).
 */
export const AUDIT_CSV_HEADER = ['When (UTC)', 'When (local)', 'Who', 'Action', 'Kind', 'Entry', 'Details'];

export function csvField(v: string | null | undefined): string {
  let s = v ?? '';
  if (/^[=+\-@\t\r]/.test(s)) s = "'" + s;
  return '"' + s.replace(/"/g, '""') + '"';
}

export function auditCsv(records: AuditRecord[], local: (iso: string) => string): string {
  const rows = [AUDIT_CSV_HEADER, ...records.map((r) =>
    [r.at, local(r.at), r.actor, r.action, r.kind, r.dn, r.details ?? ''])];
  return '﻿' + rows.map((row) => row.map(csvField).join(',')).join('\r\n') + '\r\n';
}

/** audit-log-20261201-1047.csv, in local time. */
export function auditCsvName(now: Date): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `audit-log-${now.getFullYear()}${p(now.getMonth() + 1)}${p(now.getDate())}`
    + `-${p(now.getHours())}${p(now.getMinutes())}.csv`;
}
