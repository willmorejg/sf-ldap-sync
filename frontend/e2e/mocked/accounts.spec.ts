import { BASE } from '../support/kinds';
import { id } from '../support/mock-api';
import { expect, test } from '../support/test';

const A100 = `cn=A100,ou=agencies,ou=accounts,${BASE}`;
const A100_01 = `cn=A100-01,${A100}`;
const A200 = `cn=A200,ou=agencies,ou=accounts,${BASE}`;

test.describe('agencies, agreements and books', () => {
  test('browses the tree column by column', async ({ page }) => {
    await page.goto('/accounts/agencies');
    const agencies = page.getByRole('region', { name: 'Agencies' });
    const agreements = page.getByRole('region', { name: 'Agreements' });
    const books = page.getByRole('region', { name: 'Books' });
    await expect(agencies.getByRole('listitem')).toHaveCount(2);
    await expect(agreements).toContainText('Choose an agency.');
    await expect(books).toContainText('Choose an agreement.');

    await agencies.getByRole('button', { name: /A100/ }).click();
    await expect(page).toHaveURL(`/accounts/agencies?agency=${id(A100)}`);
    await expect(agencies.getByRole('button', { name: /A100/ })).toHaveAttribute('aria-pressed', 'true');
    const agreement = agreements.getByRole('button', { name: /A100-01/ });
    await expect(agreement).toContainText('Commercial auto');
    await expect(agreement).toContainText('UW: acme-casualty');
    await expect(agreement).toContainText('salesforce');

    await agreement.click();
    await expect(books.getByRole('button', { name: /A100-01-B1/ })).toContainText('Fleet book');
    // The selection survives a reload: it is in the URL.
    await page.reload();
    await expect(books.getByRole('button', { name: /A100-01-B1/ })).toBeVisible();

    await books.getByRole('button', { name: /A100-01-B1/ }).click();
    await expect(page).toHaveURL(/\/entry\/book\//);
    await expect(page.getByRole('navigation', { name: 'Breadcrumb' })).toContainText('A100-01 · Commercial auto');
  });

  test('an agency with nothing under it says so', async ({ page }) => {
    await page.goto(`/accounts/agencies?agency=${id(A200)}`);
    await expect(page.getByRole('region', { name: 'Agreements' })).toContainText('None.');
  });

  test('searches agencies', async ({ page }) => {
    await page.goto('/accounts/agencies');
    await page.getByRole('searchbox', { name: 'Search agencies' }).fill('contoso');
    await page.getByRole('button', { name: 'Search' }).click();
    await expect(page.getByRole('region', { name: 'Agencies' }).getByRole('listitem')).toHaveCount(1);
  });

  test('creates an agreement under an agency and names its underwriting company', async ({ page, api }) => {
    await page.goto(`/accounts/agencies?agency=${id(A200)}`);
    await page.getByRole('region', { name: 'Agreements' }).getByRole('link', { name: 'New' }).click();
    await expect(page).toHaveURL(`/entry/agreement/new?parent=${id(A200)}`);
    await expect(page.getByRole('navigation', { name: 'Breadcrumb' })).toContainText('A200 · Contoso Agency');

    await page.getByLabel('Account number').fill('A200-01');
    await page.getByLabel('Name', { exact: true }).fill('Homeowners');
    const company = page.locator('#f-acmeUnderwritingCompanyDN');
    await company.fill('life');
    await page.getByRole('option', { name: /acme-life/ }).click();
    // Single-valued: once chosen, the search box goes away until the chip is removed.
    await expect(company).toHaveCount(0);
    await page.getByRole('button', { name: 'Create agreement' }).click();

    const dn = `cn=A200-01,${A200}`;
    await expect(page).toHaveURL(`/entry/agreement/${id(dn)}`);
    expect(api.seen('POST', '/api/entries/agreement')[0].body).toEqual({
      attributes: { cn: ['A200-01'], displayName: ['Homeowners'],
        acmeUnderwritingCompanyDN: [`cn=acme-life,ou=underwritingCompanies,${BASE}`] },
      parentId: id(A200),
    });
    await expect(page.locator('.chip', { hasText: 'acme-life · Acme Life Insurance Company' })).toBeVisible();
    // Its parent links back, and it lists its (empty) books.
    await expect(page.getByRole('region', { name: 'Books' })).toContainText('None yet.');
  });

  test('a Salesforce agreement only lets the underwriting company change', async ({ page, api }) => {
    await page.goto(`/entry/agreement/${id(A100_01)}`);
    await expect(page.locator('#f-displayName')).toBeDisabled();
    await page.getByRole('button', { name: /Remove acme-casualty/ }).click();
    await page.locator('#f-acmeUnderwritingCompanyDN').fill('acme-l');
    await page.getByRole('option', { name: /acme-life/ }).click();
    await page.getByRole('button', { name: 'Save changes' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Saved.');
    expect(api.entry(A100_01).attributes['acmeUnderwritingCompanyDN'])
      .toEqual([`cn=acme-life,ou=underwritingCompanies,${BASE}`]);
  });

  test('a feature lists its permissions', async ({ page }) => {
    await page.goto('/reference/feature');
    await page.getByRole('link', { name: 'directory', exact: true }).click();
    const permissions = page.getByRole('region', { name: 'Permissions' });
    await expect(permissions.getByRole('listitem')).toHaveText(['edit-entries', 'run-queries', 'view-entries']);
  });
});
