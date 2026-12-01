import { readFile } from 'node:fs/promises';
import { BASE } from '../support/kinds';
import { id } from '../support/mock-api';
import { expect, test } from '../support/test';

// The tests run in UTC (playwright.config.ts), so the datetime-local fields are UTC too.

test.describe('audit log', () => {
  test('lists changes newest first, including the ones just made', async ({ page }) => {
    await page.goto(`/entry/agent/${id(`uid=pdoe,ou=agents,ou=people,${BASE}`)}`);
    await page.getByRole('button', { name: 'Unlock' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Unlocked.');

    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Audit log' }).click();
    const rows = page.getByRole('row');
    await expect(rows).toHaveCount(4);
    await expect(rows.nth(1)).toContainText('csr.one');
    await expect(rows.nth(1)).toContainText('unlock');
    await expect(rows.nth(2)).toContainText('11/21/2026, 9:30:00 AM');
    await expect(rows.nth(2)).toContainText('csr.two');
    await expect(page.getByRole('status')).toHaveText('3 changes.');
  });

  test('searches freely', async ({ page, api }) => {
    await page.goto('/audit');
    await page.getByRole('searchbox', { name: 'Search' }).fill('nobody');
    await page.getByRole('button', { name: 'Filter', exact: true }).click();
    await expect(page.getByText('Nothing recorded that matches.')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Export CSV' })).toBeDisabled();
    expect(api.seen('GET', '/api/audit').at(-1)!.query.get('q')).toBe('nobody');
  });

  test('finds who from the directory, by mouse or keyboard', async ({ page, api }) => {
    await page.goto('/audit');
    const who = page.getByRole('combobox', { name: 'Who' });
    await who.fill('pat');
    await page.getByRole('option', { name: /pdoe · Pat Doe/ }).click();
    await expect(who).toHaveValue('pdoe');
    await expect(page.getByRole('listbox', { name: 'People' })).toHaveCount(0);
    expect(api.seen('GET', '/api/lookup').at(-1)!.query.get('kinds')).toBe('member,agent,internal,other');

    await who.fill('kim');
    const people = page.getByRole('listbox', { name: 'People' }).getByRole('option');
    await expect(people).toHaveCount(1);
    await who.press('ArrowDown');
    await expect(people.first()).toHaveAttribute('aria-selected', 'true');
    await expect(who).toHaveAttribute('aria-activedescendant', 'who-0');
    await who.press('Enter');
    await expect(who).toHaveValue('kbrown');
    await page.getByRole('button', { name: 'Filter', exact: true }).click();
    await expect(page.getByText('Nothing recorded that matches.')).toBeVisible();
    expect(api.seen('GET', '/api/audit').at(-1)!.query.get('actor')).toBe('kbrown');
  });

  test('finds a user who is no longer in the directory by typing the name', async ({ page }) => {
    await page.goto('/audit');
    await page.getByRole('combobox', { name: 'Who' }).fill('former.csr');
    await page.getByRole('combobox', { name: 'Who' }).press('Enter');
    const rows = page.getByRole('row');
    await expect(rows).toHaveCount(2);
    await expect(rows.nth(1)).toContainText(`cn=C8000,ou=clients,ou=accounts,${BASE}`);
    await expect(page.getByRole('status')).toHaveText('1 change match the filters.');
  });

  test('filters by action', async ({ page, api }) => {
    await page.goto('/audit');
    await page.getByLabel('Action').selectOption('delete');
    await page.getByRole('button', { name: 'Filter', exact: true }).click();
    await expect(page.getByRole('row')).toHaveCount(2);
    await expect(page.getByRole('row').nth(1)).toContainText('former.csr');
    expect(api.seen('GET', '/api/audit').at(-1)!.query.get('action')).toBe('delete');
  });

  test('filters by a time range, including the whole To minute', async ({ page, api }) => {
    await page.goto('/audit');
    await page.getByLabel('From').fill('2026-11-21T00:00');
    await page.getByLabel('To').fill('2026-11-21T09:30');
    await page.getByRole('button', { name: 'Filter', exact: true }).click();
    await expect(page.getByRole('row')).toHaveCount(2);
    await expect(page.getByRole('row').nth(1)).toContainText('csr.two');
    const sent = api.seen('GET', '/api/audit').at(-1)!.query;
    expect(sent.get('from')).toBe('2026-11-21T00:00:00.000Z');
    expect(sent.get('to')).toBe('2026-11-21T09:31:00.000Z');
  });

  test('refuses a range that ends before it starts', async ({ page, api }) => {
    await page.goto('/audit');
    await expect(page.getByRole('row')).toHaveCount(3);
    const before = api.seen('GET', '/api/audit').length;
    await page.getByLabel('From').fill('2026-11-22T00:00');
    await page.getByLabel('To').fill('2026-11-21T00:00');
    await page.getByRole('button', { name: 'Filter', exact: true }).click();
    await expect(page.getByRole('alert')).toHaveText('From must be before To.');
    expect(api.seen('GET', '/api/audit')).toHaveLength(before);
  });

  test('quick ranges start at midnight some days back', async ({ page }) => {
    await page.clock.setFixedTime(new Date('2026-12-01T12:00:00Z'));
    await page.goto('/audit');
    const range = page.getByRole('group', { name: 'Quick range' });
    await range.getByRole('button', { name: '7 days' }).click();
    await expect(page.getByLabel('From')).toHaveValue('2026-11-24T00:00');
    await expect(page.getByText('Nothing recorded that matches.')).toBeVisible();
    await range.getByRole('button', { name: '30 days' }).click();
    await expect(page.getByLabel('From')).toHaveValue('2026-11-01T00:00');
    await expect(page.getByRole('row')).toHaveCount(3);
    await range.getByRole('button', { name: 'Today' }).click();
    await expect(page.getByLabel('From')).toHaveValue('2026-12-01T00:00');
  });

  test('clears every filter', async ({ page }) => {
    await page.goto('/audit');
    await page.getByLabel('Action').selectOption('delete');
    await page.getByRole('combobox', { name: 'Who' }).fill('former.csr');
    await page.getByLabel('From').fill('2026-11-01T00:00');
    await page.getByRole('button', { name: 'Filter', exact: true }).click();
    await expect(page.getByRole('row')).toHaveCount(2);
    await page.getByRole('button', { name: 'Clear' }).click();
    await expect(page.getByRole('row')).toHaveCount(3);
    await expect(page.getByLabel('Action')).toHaveValue('');
    await expect(page.getByRole('combobox', { name: 'Who' })).toHaveValue('');
    await expect(page.getByLabel('From')).toHaveValue('');
  });

  test('exports the rows on screen as CSV', async ({ page }) => {
    await page.clock.setFixedTime(new Date('2026-12-01T10:47:00Z'));
    await page.goto('/audit');
    await page.getByLabel('Action').selectOption('update');
    await page.getByRole('button', { name: 'Filter', exact: true }).click();
    await expect(page.getByRole('row')).toHaveCount(2);

    const [download] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name: 'Export CSV' }).click(),
    ]);
    expect(download.suggestedFilename()).toBe('audit-log-20261201-1047.csv');
    const csv = await readFile((await download.path())!, 'utf8');
    expect(csv.split('\r\n')).toEqual([
      '﻿"When (UTC)","When (local)","Who","Action","Kind","Entry","Details"',
      `"2026-11-21T09:30:00Z","11/21/2026, 9:30:00 AM","csr.two","update","agent",`
        + `"uid=pdoe,ou=agents,ou=people,${BASE}","mail"`,
      '',
    ]);
  });
});
