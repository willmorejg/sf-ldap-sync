import { BASE } from '../support/kinds';
import { id } from '../support/mock-api';
import { expect, test } from '../support/test';

test.describe('audit log', () => {
  test('lists changes newest first, including the ones just made', async ({ page }) => {
    await page.goto(`/entry/agent/${id(`uid=pdoe,ou=agents,ou=people,${BASE}`)}`);
    await page.getByRole('button', { name: 'Unlock' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Unlocked.');

    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Audit log' }).click();
    const rows = page.getByRole('row');
    await expect(rows).toHaveCount(3);
    await expect(rows.nth(1)).toContainText('csr.one');
    await expect(rows.nth(1)).toContainText('unlock');
    await expect(rows.nth(2)).toContainText('11/21/2026, 9:30:00 AM');
    await expect(rows.nth(2)).toContainText('csr.two');
  });

  test('filters', async ({ page, api }) => {
    await page.goto('/audit');
    await page.getByRole('searchbox', { name: 'Filter' }).fill('nobody');
    await page.getByRole('button', { name: 'Filter' }).click();
    await expect(page.getByText('Nothing recorded that matches.')).toBeVisible();
    expect(api.seen('GET', '/api/audit').at(-1)!.query.get('q')).toBe('nobody');
  });
});
