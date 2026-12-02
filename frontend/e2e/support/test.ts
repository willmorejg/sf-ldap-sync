import { test as base, expect } from '@playwright/test';
import { MockApi } from './mock-api';

/**
 * Tests against the Angular app with the API mocked (no backend, no LDAP). Each test gets a fresh
 * MockApi already installed on the page; change it (permissions, failures) before the first goto.
 */
export const test = base.extend<{ api: MockApi }>({
  // auto: installed even in tests that never name it, so no request reaches a real server.
  api: [async ({ page }, use) => {
    const api = new MockApi();
    await api.install(page);
    await use(api);
  }, { auto: true }],
});

export { expect };
