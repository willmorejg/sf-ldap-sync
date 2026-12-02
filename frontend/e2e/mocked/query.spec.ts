import { BASE } from '../support/kinds';
import { expect, test } from '../support/test';

const AGENTS = `ou=agents,ou=people,${BASE}`;

test.describe('query builder', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/query');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Query builder');
  });

  test('builds the filter from conditions', async ({ page }) => {
    const filter = page.getByLabel(/^Filter/);
    await expect(filter).toHaveValue('(acmeUserType=agent)');

    await page.getByLabel('Object class').fill('inetOrgPerson');
    await page.getByRole('button', { name: 'Add condition' }).click();
    await page.getByLabel('Attribute of condition 2').fill('cn');
    await page.getByLabel('Operator of condition 2').selectOption('contains');
    await page.getByLabel('Value of condition 2').fill('O*(Brien)');
    await expect(filter).toHaveValue('(&(objectClass=inetOrgPerson)(acmeUserType=agent)(cn=*O\\2a\\28Brien\\29*))');

    await page.getByLabel('How conditions combine').selectOption('|');
    await page.getByRole('checkbox', { name: 'not' }).first().check();
    await expect(filter).toHaveValue(
      '(|(objectClass=inetOrgPerson)(!(acmeUserType=agent))(cn=*O\\2a\\28Brien\\29*))');

    await page.getByLabel('Operator of condition 2').selectOption('present');
    await expect(page.getByLabel('Value of condition 2')).toBeDisabled();
    await page.getByRole('button', { name: 'Remove condition 1' }).click();
    await expect(filter).toHaveValue('(|(objectClass=inetOrgPerson)(cn=*))');
  });

  test('shows the search as an ldapsearch command, an LDAP URL and Java', async ({ page }) => {
    await page.getByLabel('Base DN').fill(AGENTS);
    await page.getByLabel('Scope').selectOption('one');
    await page.getByLabel('Return attributes').fill('uid, mail');
    await page.getByLabel('Size limit').fill('25');

    const copy = page.getByRole('region', { name: 'Copy' });
    await expect(copy.locator('pre').first()).toHaveText(
      `ldapsearch -x -H ldap://localhost:1389 -D 'cn=…,ou=services,${BASE}' -W \\\n`
      + `  -b '${AGENTS}' -s one -z 25 \\\n  '(acmeUserType=agent)' uid mail`);
    await expect(copy.locator('pre').nth(1)).toHaveText(
      `ldap://localhost:1389/${AGENTS}?uid,mail?one?(acmeUserType=agent)`);

    const java = page.locator('pre.java');
    await expect(java).toBeHidden(); // results come first
    await page.getByRole('tab', { name: 'Java code' }).click();
    await expect(java).toContainText(`static final String BASE_DN = "${AGENTS}";`);
    await expect(java).toContainText('static final SearchScope SCOPE = SearchScope.ONE;');
    await expect(java).toContainText('static final String[] ATTRIBUTES = {"uid", "mail"};');
    await expect(java).toContainText('static final int SIZE_LIMIT = 25;');
    await expect(page.getByRole('button', { name: 'UnboundID LDAP SDK' })).toHaveAttribute('aria-pressed', 'true');

    await page.getByRole('button', { name: 'JNDI (no dependency)' }).click();
    await expect(page.getByRole('button', { name: 'JNDI (no dependency)' })).toHaveAttribute('aria-pressed', 'true');
    await expect(java).toContainText('controls.setSearchScope(SearchControls.ONELEVEL_SCOPE);');
    await expect(java).not.toContainText('unboundid');
  });

  test('copies the Java code', async ({ page, context }) => {
    await context.grantPermissions(['clipboard-read', 'clipboard-write']);
    await page.getByRole('tab', { name: 'Java code' }).click();
    await page.getByRole('button', { name: 'Copy Java' }).click();
    const copied = await page.evaluate(() => navigator.clipboard.readText());
    expect(copied).toContain('public final class LdapQuery');
    expect(copied).toContain('static final String FILTER = "(acmeUserType=agent)";');
  });

  test('runs the search and shows the entries', async ({ page, api }) => {
    await page.getByLabel('Base DN').fill(AGENTS);
    await page.getByLabel('Return attributes').fill('uid,mail');
    await page.getByRole('button', { name: 'Run search' }).click();

    const results = page.getByRole('tabpanel', { name: /^Results/ });
    await expect(results.getByRole('heading')).toContainText('3 entries');
    await expect(page.getByRole('tab', { name: /^Results/ })).toHaveText('Results 3');
    await results.getByText(`uid=jsmith,${AGENTS}`).click();
    await expect(results.getByText('jsmith@northwind.example')).toBeVisible();
    expect(api.seen('POST', '/api/query/run')[0].body).toEqual({
      baseDn: AGENTS, scope: 'sub', filter: '(acmeUserType=agent)', attributes: ['uid', 'mail'], sizeLimit: 100,
    });
  });

  test('says when the size limit stopped the search', async ({ page }) => {
    await page.getByLabel('Size limit').fill('1');
    await page.getByRole('button', { name: 'Run search' }).click();
    await expect(page.getByRole('tabpanel', { name: /^Results/ }).getByRole('heading'))
      .toContainText('1 entry in 3 ms · stopped at the size limit (1)');
  });

  test('shows results first, and brings them back when a search runs', async ({ page }) => {
    const results = page.getByRole('tab', { name: /^Results/ });
    const java = page.getByRole('tab', { name: 'Java code' });
    await expect(results).toHaveAttribute('aria-selected', 'true');
    await expect(page.getByRole('tabpanel', { name: /^Results/ })).toContainText('Run the search to see');

    await java.click();
    await expect(java).toHaveAttribute('aria-selected', 'true');
    await expect(page.getByRole('tabpanel', { name: 'Java code' })).toBeVisible();
    await expect(page.getByRole('tabpanel', { name: /^Results/ })).toBeHidden();

    await page.getByRole('button', { name: 'Run search' }).click();
    await expect(results).toHaveAttribute('aria-selected', 'true');
    await expect(page.getByRole('tabpanel', { name: /^Results/ }).getByRole('heading')).toContainText('entries');
  });

  test('moves between tabs with the arrow keys', async ({ page }) => {
    const results = page.getByRole('tab', { name: /^Results/ });
    const java = page.getByRole('tab', { name: 'Java code' });
    await expect(java).toHaveAttribute('tabindex', '-1'); // one tab stop for the whole tab list
    await results.focus();
    await page.keyboard.press('ArrowRight');
    await expect(java).toBeFocused();
    await expect(java).toHaveAttribute('aria-selected', 'true');
    await page.keyboard.press('ArrowRight'); // wraps around
    await expect(results).toBeFocused();
    await page.keyboard.press('End');
    await expect(java).toHaveAttribute('aria-selected', 'true');
  });

  test('shows a refused search', async ({ page, api }) => {
    api.failures.set('POST /api/query/run', { status: 400, error: 'bad_filter', message: 'The filter is not valid.' });
    await page.getByLabel(/^Filter/).fill('(broken');
    await page.getByRole('button', { name: 'Run search' }).click();
    await expect(page.getByRole('alert')).toHaveText('The filter is not valid.');
  });

  test('saves, reuses and deletes queries', async ({ page, api }) => {
    const saved = page.getByRole('region', { name: 'Saved queries' });
    await expect(saved.getByRole('listitem')).toHaveCount(1);

    await saved.getByRole('button', { name: 'All agents', exact: true }).click();
    await expect(page.getByLabel('Base DN')).toHaveValue(AGENTS);
    await expect(page.getByLabel('Scope')).toHaveValue('one');
    await expect(page.getByLabel(/^Filter/)).toHaveValue('(objectClass=inetOrgPerson)');
    await expect(page.getByLabel('Return attributes')).toHaveValue('uid,mail');

    page.once('dialog', (d) => d.accept('Agents with mail'));
    await page.getByRole('button', { name: 'Save…' }).click();
    await expect(saved.getByRole('listitem')).toHaveCount(2);
    expect(api.saved.at(-1)).toMatchObject({ name: 'Agents with mail', scope: 'ONE', createdBy: 'csr.one' });

    page.once('dialog', (d) => d.dismiss());
    await page.getByRole('button', { name: 'Save…' }).click();
    await expect(saved.getByRole('listitem')).toHaveCount(2);

    page.once('dialog', (d) => d.accept());
    await saved.getByRole('button', { name: 'Delete All agents' }).click();
    await expect(saved.getByRole('listitem')).toHaveCount(1);
    await expect(saved).not.toContainText('All agents');
  });
});
