import { defineConfig, devices } from '@playwright/test';

/**
 * Browser tests against the running compose stack (backend on :8080, OpenLDAP in its container):
 * the real sign-in with its forced password change, ownership rules, the query builder and sign-out.
 * `npm run e2e:live`. They create a throwaway internal user (uid=e2e.tester) as the rootdn and delete it
 * at the end, so run them only against a development stack. LDAP_ADMIN_PASSWORD comes from the
 * environment or ../.env.
 */
export default defineConfig({
  testDir: 'e2e/live',
  workers: 1,
  reporter: 'list',
  globalSetup: './e2e/live/global-setup.ts',
  globalTeardown: './e2e/live/global-teardown.ts',
  use: {
    baseURL: process.env['E2E_BASE_URL'] ?? 'http://localhost:8080',
    locale: 'en-US',
    trace: 'retain-on-failure',
    ...devices['Desktop Chrome'],
  },
});
