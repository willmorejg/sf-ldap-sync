import { expect, test } from '../support/test';

/** The query builder when the directory is Microsoft Entra ID. */
test.describe('query builder on Entra', () => {
  test.beforeEach(async ({ page, api }) => {
    api.me = { ...api.me, directory: 'entra', passwords: false };
    await page.goto('/query');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Query builder');
  });

  test('recommends checking the token, with code and nothing to run', async ({ page }) => {
    await expect(page.getByLabel('What do you want to know?')).toHaveValue('has');
    await expect(page.getByRole('button', { name: 'Run' })).toHaveCount(0);
    const code = page.locator('pre.java');
    await expect(code).toContainText('static final String FEATURE = "tester";');
    await page.getByLabel('Feature', { exact: true }).selectOption('directory.view-entries');
    await expect(code).toContainText('static final String FEATURE = "directory.view-entries";');
    await expect(page.getByRole('region', { name: 'What your application needs' })).toContainText('Nothing from Graph');
  });

  test('asks who has a feature, shows the answer and the code for it', async ({ page, api }) => {
    await page.getByLabel('What do you want to know?').selectOption('holders');
    const run = page.getByRole('button', { name: 'Run' });
    await expect(run).toBeDisabled();
    await page.getByRole('checkbox', { name: 'tester' }).check();
    await run.click();
    const results = page.getByRole('tabpanel', { name: /^Results/ });
    await expect(results).toContainText('1 result');
    await results.getByText('Jane Smith · tester').click();
    await expect(results).toContainText('jsmith');
    expect(api.seen('POST', '/api/query/run').at(-1)!.body).toMatchObject({
      path: '/servicePrincipals/99999999-0000-0000-0000-000000000000/appRoleAssignedTo',
      where: { property: 'appRoleId', in: ['r-tester'] } });

    await page.getByRole('tab', { name: 'Code' }).click();
    const code = page.locator('pre.java');
    await expect(code).toContainText('GraphServiceClient');
    await page.getByRole('button', { name: 'Java, HttpClient' }).click();
    await expect(code).toContainText('HttpClient.newBuilder()');
    await page.getByRole('button', { name: 'curl' }).click();
    await expect(code).toContainText('#!/usr/bin/env bash');
    await expect(page.getByRole('region', { name: 'What your application needs' })).toContainText('Application.Read.All');
  });

  test('picks a person for their accounts', async ({ page }) => {
    await page.getByLabel('What do you want to know?').selectOption('accounts');
    await expect(page.getByRole('button', { name: 'Run' })).toBeDisabled();
    await page.getByLabel('Person').fill('jsmith');
    await page.getByRole('listbox').getByRole('option').first().getByRole('button').click();
    await expect(page.getByRole('button', { name: 'Run' })).toBeEnabled();
    await expect(page.getByRole('region', { name: 'Graph request' })).toContainText('transitiveMembers');
  });

  test('searches with conditions, and saves and reopens the search', async ({ page, api }) => {
    await page.getByLabel('What do you want to know?').selectOption('search');
    await page.getByRole('button', { name: 'Add condition' }).click();
    await page.getByLabel('Property of condition 2').selectOption('surname');
    await page.getByLabel('Value of condition 2').fill("O'Brien");
    const request = page.getByRole('region', { name: 'Graph request' });
    await expect(request).toContainText("acmeUserType eq 'agent' and startswith(surname,'O''Brien')");

    page.once('dialog', (d) => d.accept('Brokers'));
    await page.getByRole('button', { name: 'Save…' }).click();
    await expect(page.getByRole('button', { name: 'Brokers', exact: true })).toBeVisible();
    expect(api.saved.at(-1)!.scope).toBe('search');
    await page.getByLabel('What do you want to know?').selectOption('has');
    await page.getByRole('button', { name: 'Brokers', exact: true }).click();
    await expect(page.getByLabel('Value of condition 2')).toHaveValue("O'Brien");
  });

  test('shows why a query was refused', async ({ page, api }) => {
    await page.getByLabel('What do you want to know?').selectOption('search');
    api.failures.set('POST /api/query/run', { status: 400, error: 'bad_request', message: 'not allowed here: $filter' });
    await page.getByRole('button', { name: 'Run' }).click();
    await expect(page.getByRole('alert')).toHaveText('not allowed here: $filter');
  });

  test('fits a phone @phone', async ({ page }) => {
    await page.getByLabel('What do you want to know?').selectOption('search');
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(overflow).toBeLessThanOrEqual(0);
  });
});
