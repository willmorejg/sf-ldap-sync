import { Page, expect, test } from '@playwright/test';
import { randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { BASE, E2E_NAME, E2E_UID, deleteEntry } from './directory-user';

// One browser session for the whole file: signing in is part of what is tested, and doing it once
// keeps the user clear of the lockout and the password history.
test.describe.configure({ mode: 'serial' });

let page: Page;
const client = 'E2E-' + randomBytes(3).toString('hex').toUpperCase();
const clientDn = `cn=${client},ou=clients,ou=accounts,${BASE}`;

test.beforeAll(async ({ browser }) => {
  page = await browser.newPage();
});

test.afterAll(async () => {
  await page?.close();
  deleteEntry(clientDn);
});

test('signs in, changing the password an administrator set', async () => {
  await page.goto('/');
  await expect(page).toHaveURL(/\/oauth2\/authorize/);
  await expect(page.getByRole('heading', { name: 'Sign in' })).toBeVisible();
  await page.getByLabel('Username').fill(E2E_UID);
  await page.getByLabel('Password', { exact: true }).fill(process.env['E2E_INITIAL_PASSWORD']!);
  await page.getByRole('button', { name: 'Sign in' }).click();

  await expect(page.getByRole('heading', { name: 'Change your password' })).toBeVisible();
  await page.getByLabel('Current password').fill(process.env['E2E_INITIAL_PASSWORD']!);
  await page.getByLabel('New password', { exact: true }).fill(process.env['E2E_PASSWORD']!);
  await page.getByLabel('Repeat new password').fill(process.env['E2E_PASSWORD']!);
  await page.getByRole('button', { name: 'Change password and sign in' }).click();

  await expect(page.getByRole('heading', { level: 1 })).toHaveText(`Hello, ${E2E_NAME}`);
  await expect(page.getByRole('link', { name: /Query builder/ }).first()).toBeVisible();
});

test('shows CSV-owned people read-only', async () => {
  await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Internal users' }).click();
  const search = page.getByRole('searchbox', { name: 'Search internal users' });
  await search.fill('kbrown');
  await page.getByRole('button', { name: 'Search' }).click();
  await expect(search).toHaveValue('kbrown');
  await expect(page.getByRole('row')).toHaveCount(2); // header + kbrown
  await page.getByRole('link', { name: 'kbrown', exact: true }).click();
  await expect(page.getByText('Maintained by csv')).toBeVisible();
  await expect(page.locator('#f-mail')).toBeDisabled();
  await expect(page.getByRole('button', { name: /^Delete/ })).toHaveCount(0);
});

test('creates, edits and deletes a hand-made client, and audits it', async () => {
  await page.goto('/accounts/client');
  await page.getByRole('link', { name: 'New client' }).click();
  await page.getByLabel('Account number').fill(client);
  await page.getByLabel('Name', { exact: true }).fill('Playwright client');
  await page.getByRole('button', { name: 'Create client' }).click();
  await expect(page.locator('.dn')).toHaveText(clientDn);
  await expect(page.getByText('Hand-made')).toBeVisible();

  await page.getByLabel('Description').fill('Made by the live e2e tests');
  await page.getByRole('button', { name: 'Save changes' }).click();
  await expect(page.locator('p.alert.ok')).toHaveText('Saved.');
  await page.reload();
  await expect(page.getByLabel('Description')).toHaveValue('Made by the live e2e tests');

  page.once('dialog', (d) => d.accept());
  await page.getByRole('button', { name: 'Delete client' }).click();
  await expect(page).toHaveURL('/accounts/client');
  await expect(page.getByRole('link', { name: client })).toHaveCount(0);

  await page.goto('/audit');
  await page.getByRole('searchbox', { name: 'Search' }).fill(client);
  const filter = page.getByRole('button', { name: 'Filter', exact: true });
  await filter.click();
  const rows = page.getByRole('row').filter({ hasText: E2E_UID });
  await expect(rows).toHaveCount(3);
  await expect(rows.locator('.badge')).toHaveText(['delete', 'update', 'create']);

  // The backend's own filters: who (picked from the directory), action, and a range ending before now.
  const who = page.getByRole('combobox', { name: 'Who' });
  await who.fill('E2E Test');
  await page.getByRole('listbox', { name: 'People' }).getByRole('option', { name: new RegExp(E2E_UID) }).click();
  await expect(who).toHaveValue(E2E_UID);
  await page.getByLabel('Action').selectOption('delete');
  await filter.click();
  await expect(page.getByRole('row')).toHaveCount(2);
  await page.getByRole('group', { name: 'Quick range' }).getByRole('button', { name: 'Today' }).click();
  await expect(page.getByRole('row')).toHaveCount(2);
  await page.getByLabel('To').fill('2000-01-01T00:00');
  await page.getByLabel('From').fill('1999-12-31T00:00');
  await filter.click();
  await expect(page.getByText('Nothing recorded that matches.')).toBeVisible();

  await page.getByRole('button', { name: 'Clear' }).click();
  await page.getByRole('searchbox', { name: 'Search' }).fill(client);
  await filter.click();
  await expect(rows).toHaveCount(3);
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByRole('button', { name: 'Export CSV' }).click(),
  ]);
  const csv = await readFile((await download.path())!, 'utf8');
  expect(csv.trim().split('\r\n')).toHaveLength(4);
  expect(csv).toContain(`"${E2E_UID}","delete","client","${clientDn}"`);
});

test('runs a query and finds the signed-in user', async () => {
  await page.goto('/query');
  await page.getByLabel('Base DN').fill(`ou=internal,ou=people,${BASE}`);
  await page.getByLabel('Value of condition 1').fill('internal');
  await page.getByLabel('Return attributes').fill('uid,cn');
  await page.getByRole('button', { name: 'Run search' }).click();
  const results = page.getByRole('tabpanel', { name: /^Results/ });
  await expect(results.getByText(`uid=${E2E_UID},ou=internal,ou=people,${BASE}`)).toBeVisible();
});

test('signs out, and the next visit asks to sign in again', async () => {
  await page.goto('/');
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByText('You have signed out.')).toBeVisible();
  await page.goto('/people/member');
  await expect(page.getByRole('heading', { name: 'Sign in' })).toBeVisible();
});
