import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

/**
 * The throwaway user the live tests sign in as, created in the running stack's OpenLDAP as the rootdn
 * (inside the openldap container, since the host has no ldap-utils) and deleted afterwards.
 * Passwords are generated per run and never printed.
 */
export const BASE = 'dc=acmeinsurance,dc=com';
export const E2E_UID = 'e2e.tester';
export const E2E_NAME = 'E2E Tester';
export const E2E_DN = `uid=${E2E_UID},ou=internal,ou=people,${BASE}`;
const CONTAINER = process.env['E2E_LDAP_CONTAINER'] ?? 'sf-ldap-sync_openldap_1';

/** Meets the internal policy: 15+ characters, several character classes. */
export function newPassword(): string {
  return 'E2e-' + randomBytes(18).toString('base64url') + '-9z';
}

function adminPassword(): string {
  if (process.env['LDAP_ADMIN_PASSWORD']) return process.env['LDAP_ADMIN_PASSWORD'];
  const env = readFileSync(resolve(__dirname, '../../../.env'), 'utf8');
  const line = env.split('\n').find((l) => l.startsWith('LDAP_ADMIN_PASSWORD='));
  if (!line) throw new Error('LDAP_ADMIN_PASSWORD is neither set nor in ../.env');
  return line.slice('LDAP_ADMIN_PASSWORD='.length).trim().replace(/^(['"])(.*)\1$/, '$2');
}

/** Runs an ldap tool as the rootdn in the openldap container; the password goes through the environment. */
function ldap(tool: 'ldapadd' | 'ldapdelete', args: string[], input?: string): { status: number | null; err: string } {
  const r = spawnSync('podman', ['exec', '-i', '-e', 'P', CONTAINER, 'sh', '-c',
    `${tool} -x -H ldap://localhost:1389 -D cn=admin,${BASE} -w "$P" "$@"`, tool, ...args],
  { input, env: { ...process.env, P: adminPassword() }, encoding: 'utf8' });
  return { status: r.status, err: (r.stderr ?? '') + (r.error?.message ?? '') };
}

export function deleteEntry(dn: string): void {
  const r = ldap('ldapdelete', [dn]);
  if (r.status !== 0 && r.status !== 32) throw new Error(`ldapdelete ${dn} failed: ${r.err}`); // 32: no such object
}

/** Creates the user with the directory feature (all three permissions), the given password and pwdReset. */
export function createUser(password: string): void {
  deleteEntry(E2E_DN);
  const ldif = [
    `dn: ${E2E_DN}`,
    'objectClass: inetOrgPerson', 'objectClass: acmeUser', 'objectClass: acmeFeatureAccess',
    `uid: ${E2E_UID}`, `cn: ${E2E_NAME}`, 'sn: Tester', 'acmeUserType: internal',
    `pwdPolicySubentry: cn=internal,ou=policies,${BASE}`,
    `acmeFeatureDN: cn=directory,ou=features,${BASE}`,
    `userPassword: ${password}`,
    // ldapadd alone does not set pwdReset (ppolicy sets it on an administrator's later change),
    // so set it here: the first sign-in must go through the forced password change.
    'pwdReset: TRUE',
    '',
  ].join('\n');
  const r = ldap('ldapadd', [], ldif);
  if (r.status !== 0) throw new Error(`ldapadd ${E2E_DN} failed: ${r.err}`);
}
