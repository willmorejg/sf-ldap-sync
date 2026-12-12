import { FULL_ACCESS } from '../support/mock-api';
import { expect, test } from '../support/test';

test.describe('Salesforce sync', () => {
  test.beforeEach(({ api }) => {
    api.me.permissions = [...FULL_ACCESS, 'run-sync'];
  });

  test('runs the sync and shows its report', async ({ page, api }) => {
    await page.goto('/');
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Salesforce sync' }).click();
    await expect(page.getByRole('status')).toHaveText('No run since the server started.');

    await page.getByRole('button', { name: 'Run sync' }).click();
    await expect(page.getByRole('button', { name: 'Running…' })).toBeDisabled();
    await expect(page.getByRole('status')).toContainText('A sync is running.');
    await expect(page.getByRole('status')).toHaveText('The last run finished with 1 error.', { timeout: 10_000 });
    await expect(page.getByRole('button', { name: 'Run sync' })).toBeEnabled();
    await expect(page.getByText('Accounts: skipped other types')).toBeVisible();
    await expect(page.getByText(/Someone already signs in/)).toBeVisible();
    expect(api.seen('POST', '/api/sync/salesforce')).toHaveLength(1);
  });

  test('picks up a run somebody else started', async ({ page, api }) => {
    api.sync = { ...api.sync, running: true };
    await page.goto('/salesforce-sync');
    await expect(page.getByRole('heading', { name: 'Last run' })).toBeVisible();
    expect(api.seen('POST', '/api/sync')).toHaveLength(0);
  });

  test('says when the sync is turned off or only a dry run', async ({ page, api }) => {
    api.sync = { ...api.sync, enabled: false };
    await page.goto('/salesforce-sync');
    await expect(page.getByText(/turned off on this server/)).toBeVisible();
    await expect(page.getByRole('button', { name: 'Run sync' })).toBeDisabled();
    api.sync = { ...api.sync, enabled: true, dryRun: true };
    await page.reload();
    await expect(page.getByText('Dry run')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Run sync' })).toBeEnabled();
  });

  test('shows why a run could not start', async ({ page, api }) => {
    api.failures.set('POST /api/sync/salesforce', { status: 409, error: 'sync_disabled', message: 'It is turned off.' });
    await page.goto('/salesforce-sync');
    await page.getByRole('button', { name: 'Run sync' }).click();
    await expect(page.getByRole('alert')).toHaveText('It is turned off.');
    await expect(page.getByRole('button', { name: 'Run sync' })).toBeEnabled();
  });

  test('is hidden without run-sync', async ({ page, api }) => {
    api.me.permissions = [...FULL_ACCESS];
    await page.goto('/salesforce-sync');
    await expect(page.getByRole('link', { name: 'Audit log' })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Salesforce sync' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Run sync' })).toHaveCount(0);
  });
});

test.describe('move to Entra', () => {
  test('lists who needs attention and why', async ({ page }) => {
    await page.goto('/');
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Move to Entra' }).click();
    await expect(page.getByRole('status')).toHaveText(/1 of 3 people are ready to copy\. 2 need attention first\./);
    const people = page.getByRole('table', { name: 'People in OpenLDAP' });
    await expect(people.getByRole('row', { name: /Nora Mail/ })).toContainText('nowhere to send a sign-in code');
    await expect(people.getByRole('row', { name: /Pat Doe/ })).toContainText('Locked: arrives disabled');
    await expect(people.getByRole('row', { name: /Kim Brown/ })).toContainText('Already in Entra');
    await expect(page.getByRole('table', { name: 'Accounts' }).getByRole('row', { name: /Agenc/ })).toContainText('2');

    await page.getByRole('checkbox', { name: /only people who need attention/ }).check();
    await expect(people.getByRole('row')).toHaveCount(3);
    await expect(people.getByText('Kim Brown')).toHaveCount(0);
  });

  test('says when there is no tenant to compare with', async ({ page, api }) => {
    api.migration = { ...api.migration, entraChecked: false, accounts: [{ kind: 'agency', ldap: 2, entra: null }] };
    await page.goto('/entra-migration');
    await expect(page.getByText(/only OpenLDAP was checked/)).toBeVisible();
    await expect(page.getByText('not checked')).toBeVisible();
  });

  test('is hidden from people who cannot edit', async ({ page, api }) => {
    api.me.permissions = ['view-entries'];
    await page.goto('/entra-migration');
    await expect(page.getByRole('link', { name: 'Audit log' })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Move to Entra' })).toHaveCount(0);
    expect(api.seen('GET', '/api/migration')).toHaveLength(0);
  });
});
