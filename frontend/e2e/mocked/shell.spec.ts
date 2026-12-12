import { expect, test } from '../support/test';

test.describe('sign-in and navigation', () => {
  test('greets the user and lists what can be maintained', async ({ page }) => {
    await page.goto('/');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Hello, Casey Rep');
    await expect(page.getByRole('heading', { name: 'People' }).first()).toBeVisible();
    const main = page.getByRole('main');
    await expect(main.getByRole('link', { name: /Agencies, agreements and books/ })).toBeVisible();
    await expect(main.getByRole('link', { name: /Query builder/ })).toBeVisible();
    // Agreements, books and permissions live under their parents, not as tiles of their own.
    await expect(main.getByRole('link', { name: /^Agreements/ })).toHaveCount(0);
    await expect(main.getByRole('link', { name: /^Permissions/ })).toHaveCount(0);

    const nav = page.getByRole('navigation', { name: 'Main' });
    for (const name of ['Members', 'Agents', 'Internal users', 'Other users', 'Agencies & books', 'Clients',
      'Underwriting companies', 'Features', 'Query builder', 'Audit log']) {
      await expect(nav.getByRole('link', { name, exact: true })).toBeVisible();
    }
  });

  test('navigates from the sidebar and marks the current page', async ({ page }) => {
    await page.goto('/');
    const nav = page.getByRole('navigation', { name: 'Main' });
    await nav.getByRole('link', { name: 'Clients' }).click();
    await expect(page).toHaveURL('/accounts/client');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Clients');
    await expect(nav.getByRole('link', { name: 'Clients' })).toHaveClass(/active/);
    await expect(page).toHaveTitle('Accounts · InsureDirectory');
  });

  test('hides the query builder without run-queries', async ({ page, api }) => {
    api.me.permissions = ['view-entries'];
    await page.goto('/');
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await expect(page.getByRole('link', { name: /Query builder/ })).toHaveCount(0);
    await page.goto('/query');
    await expect(page.getByRole('heading', { name: 'Query builder' })).toHaveCount(0);
  });

  test('sends the browser to sign in when the session has ended', async ({ page, api }) => {
    api.signedOut = true;
    await page.goto('/people/agent');
    await expect(page).toHaveURL(/\/auth\/login\?returnTo=%2Fpeople%2Fagent$/);
    await expect(page.getByRole('heading', { name: 'Mock sign-in' })).toBeVisible();
  });

  test('signs out', async ({ page, api }) => {
    await page.goto('/');
    await page.getByRole('button', { name: 'Sign out' }).click();
    await expect(page).toHaveURL('/signed-out');
    await expect(page.getByText('You have signed out.')).toBeVisible();
    await expect(page.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', '/auth/login?returnTo=%2F');
    expect(api.seen('POST', '/auth/logout')[0].headers['x-requested-with']).toBe('InsureDirectory');
  });

  test('signs out of Entra too, when the API says where', async ({ page, api }) => {
    api.signOutUrl = '/signed-out?from=entra';
    await page.goto('/');
    await page.getByRole('button', { name: 'Sign out' }).click();
    await expect(page).toHaveURL('/signed-out?from=entra');
    await expect(page.getByText('You have signed out.')).toBeVisible();
  });

  test('explains why sign-in was refused', async ({ page, api }) => {
    await page.goto('/signed-out?reason=forbidden');
    await expect(page.getByText(/does not have access to InsureDirectory/)).toBeVisible();
    // The signed-out page needs no session: it never asks the API who is signed in.
    expect(api.seen('GET', '/api/me')).toHaveLength(0);
  });

  test('unknown paths go to the start page', async ({ page }) => {
    await page.goto('/no/such/page');
    await expect(page).toHaveURL('/');
  });
});

test.describe('on a phone @phone', () => {
  test('opens the menu from the header', async ({ page, isMobile }) => {
    test.skip(!isMobile, 'phone layout only');
    await page.goto('/');
    const toggle = page.getByRole('button', { name: 'Menu' });
    await expect(toggle).toHaveAttribute('aria-expanded', 'false');
    await toggle.click();
    await expect(toggle).toHaveAttribute('aria-expanded', 'true');
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Members' }).click();
    await expect(page).toHaveURL('/people/member');
    await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  });

  test('running a query brings the results into view', async ({ page, isMobile }) => {
    test.skip(!isMobile, 'phone layout only');
    await page.goto('/query');
    const results = page.getByRole('tab', { name: /^Results/ });
    await expect(results).not.toBeInViewport();
    await page.getByRole('button', { name: 'Run search' }).click();
    await expect(results).toHaveText('Results 3');
    await expect(results).toBeInViewport();
  });

  for (const path of ['/', '/people/agent', '/accounts/agencies', '/query', '/audit', '/entra-migration',
    '/salesforce-sync']) {
    test(`no sideways scrolling on ${path}`, async ({ page, api, isMobile }) => {
      api.me.permissions.push('run-sync');
      test.skip(!isMobile, 'phone layout only');
      await page.goto(path);
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
      expect(overflow).toBeLessThanOrEqual(0);
    });
  }
});
