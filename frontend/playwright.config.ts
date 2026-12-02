import { defineConfig, devices } from '@playwright/test';

/**
 * Browser tests of the InsureDirectory UI with the API mocked in the browser (e2e/support/mock-api.ts),
 * so they need neither the backend nor OpenLDAP. `npm run e2e`. The tests against the running stack
 * are in playwright.live.config.ts.
 */
const PORT = 4300;

export default defineConfig({
  testDir: 'e2e/mocked',
  fullyParallel: true,
  forbidOnly: !!process.env['CI'],
  retries: process.env['CI'] ? 1 : 0,
  reporter: process.env['CI'] ? [['list'], ['html', { open: 'never' }]] : 'list',
  use: {
    baseURL: `http://localhost:${PORT}`,
    locale: 'en-US',
    timezoneId: 'UTC',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'] }, grepInvert: /@phone/ },
    { name: 'phone', use: { ...devices['Pixel 7'] }, grep: /@phone/ },
  ],
  webServer: {
    // The production build, as the backend serves it, behind a small static server with the SPA fallback.
    command: `npm run build && node e2e/support/static-server.mjs dist ${PORT}`,
    url: `http://localhost:${PORT}/`,
    reuseExistingServer: !process.env['CI'],
    timeout: 180_000,
  },
});
