import { BASE } from '../support/kinds';
import { TEMP_PASSWORD, id } from '../support/mock-api';
import { expect, test } from '../support/test';

const JSMITH = `uid=jsmith,ou=agents,ou=people,${BASE}`;
const PDOE = `uid=pdoe,ou=agents,ou=people,${BASE}`;
const GONE = `uid=gone,ou=agents,ou=people,${BASE}`;
const TLEE = `uid=tlee,ou=internal,ou=people,${BASE}`;
const FEATURES = `ou=features,${BASE}`;

test.describe('lists of people', () => {
  test('shows each person with their source and status', async ({ page }) => {
    await page.goto('/people/agent');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Agents');
    const rows = page.getByRole('row');
    await expect(rows).toHaveCount(4); // header + 3 agents
    const jsmith = rows.filter({ hasText: 'jsmith' });
    await expect(jsmith).toContainText('Jane Smith');
    await expect(jsmith).toContainText('jsmith@northwind.example');
    await expect(jsmith.locator('.badge')).toHaveText(['salesforce']);
    await expect(rows.filter({ hasText: 'pdoe' }).locator('.badge')).toHaveText(['locked']);
    // Deactivated wins over locked.
    await expect(rows.filter({ hasText: 'gone' }).locator('.badge')).toHaveText(['salesforce', 'deactivated']);
  });

  test('searches', async ({ page, api }) => {
    await page.goto('/people/agent');
    await page.getByRole('searchbox', { name: 'Search agents' }).fill('jane');
    await page.getByRole('button', { name: 'Search' }).click();
    await expect(page.getByRole('row')).toHaveCount(2);
    expect(api.seen('GET', '/api/entries/agent').at(-1)!.query.get('q')).toBe('jane');

    await page.getByRole('searchbox', { name: 'Search agents' }).fill('nobody');
    await page.getByRole('searchbox', { name: 'Search agents' }).press('Enter');
    await expect(page.getByText('No agents match “nobody”.')).toBeVisible();
  });

  test('says so when the list is empty', async ({ page }) => {
    await page.goto('/people/other');
    await expect(page.getByText('No other users yet.')).toBeVisible();
  });

  test('shows API errors', async ({ page, api }) => {
    api.failures.set('GET /api/entries/member', { status: 503, error: 'ldap', message: 'The directory is unavailable.' });
    await page.goto('/people/member');
    await expect(page.getByRole('alert')).toHaveText('The directory is unavailable.');
  });
});

test.describe('people', () => {
  test('creates a member', async ({ page, api }) => {
    await page.goto('/people/member');
    await page.getByRole('link', { name: 'New member' }).click();
    await expect(page).toHaveURL('/entry/member/new');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('New member');

    await page.getByLabel('User name').fill('m200001');
    await page.getByLabel('First name').fill('Robin');
    await page.getByLabel('Last name').fill('Insured');
    await page.getByLabel('Email').fill('robin@example.com');
    await page.getByLabel('Policy numbers').fill('P-2001\n\nP-2002 \n');
    await page.getByRole('button', { name: 'Create member' }).click();

    const dn = `uid=m200001,ou=members,ou=people,${BASE}`;
    await expect(page).toHaveURL(`/entry/member/${id(dn)}`);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Robin Insured');
    await expect(page.locator('.dn')).toHaveText(dn);
    await expect(page.getByText('Hand-made')).toBeVisible();

    const post = api.seen('POST', '/api/entries/member')[0];
    expect(post.headers['x-requested-with']).toBe('InsureDirectory');
    expect(post.body).toEqual({
      attributes: { uid: ['m200001'], givenName: ['Robin'], sn: ['Insured'], mail: ['robin@example.com'],
        acmePolicyNumber: ['P-2001', 'P-2002'] },
      parentId: null,
    });
  });

  test('stores a mailing address, with the ZIP code in the directory\'s form', async ({ page, api }) => {
    await page.goto('/entry/member/new');
    await page.getByLabel('User name').fill('m200002');
    await page.getByLabel('Last name').fill('Addressed');
    await page.getByLabel('Address line 1').fill('12 Elm Street');
    await page.getByLabel('Address line 2').fill('Apt 4B');
    await page.getByLabel('City').fill('Columbus');
    await page.getByLabel('State').fill('oh');
    await page.getByLabel('ZIP code').fill('4321');
    await page.getByRole('button', { name: 'Create member' }).click();
    await expect(page.getByRole('alert')).toHaveText("ZIP code must be 12345 or 12345-6789, not '4321'.");

    await page.getByLabel('ZIP code').fill('432151234');
    await page.getByRole('button', { name: 'Create member' }).click();
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Addressed');
    await expect(page.getByLabel('State')).toHaveValue('OH');
    await expect(page.getByLabel('ZIP code')).toHaveValue('43215-1234');
    expect(api.seen('POST', '/api/entries/member')[1].body).toMatchObject({
      attributes: { street: ['12 Elm Street'], acmeAddressLine2: ['Apt 4B'], l: ['Columbus'], st: ['oh'],
        postalCode: ['432151234'] },
    });
  });

  test('reports a refused create and keeps the form', async ({ page }) => {
    await page.goto('/entry/member/new');
    await page.getByLabel('User name').fill('m100001');
    await page.getByLabel('Last name').fill('Again');
    await page.getByRole('button', { name: 'Create member' }).click();
    await expect(page.getByRole('alert')).toHaveText('m100001 already exists.');
    await expect(page.getByLabel('Last name')).toHaveValue('Again');
  });

  test('saves only what changed on a hand-made person, and can discard', async ({ page, api }) => {
    await page.goto(`/entry/agent/${id(PDOE)}`);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Pat Doe');
    const save = page.getByRole('button', { name: 'Save changes' });
    await expect(save).toBeDisabled();
    // The user name is the RDN: never editable.
    await expect(page.getByLabel(/User name/)).toBeDisabled();

    await page.getByLabel('Job title').fill('Producer');
    await page.getByRole('button', { name: 'Discard changes' }).click();
    await expect(page.getByLabel('Job title')).toHaveValue('');
    await expect(save).toBeDisabled();

    await page.getByLabel('Job title').fill('Producer');
    await page.getByLabel('Email').fill('');
    await save.click();
    await expect(page.locator('p.alert.ok')).toHaveText('Saved.');
    expect(api.seen('PUT', '/api/entries/agent').at(-1)!.body).toEqual({ attributes: { title: ['Producer'], mail: [] } });
    expect(api.entry(PDOE).attributes['mail']).toBeUndefined();
  });

  test('locks fields that Salesforce maintains, but lets features be granted', async ({ page, api }) => {
    await page.goto(`/entry/agent/${id(JSMITH)}`);
    await expect(page.getByText('Maintained by salesforce')).toBeVisible();
    await expect(page.getByText(/Most details come from salesforce/)).toBeVisible();
    for (const label of ['First name', 'Last name', 'Email', 'Job title']) {
      await expect(page.getByLabel(label)).toBeDisabled();
    }
    // Granted accounts are read-only chips; the Salesforce ID is shown, not edited.
    await expect(page.locator('.chip', { hasText: 'A100 · Northwind Brokers' })).toBeVisible();
    await expect(page.getByRole('button', { name: /Remove A100/ })).toHaveCount(0);
    await expect(page.locator('output#f-acmeSalesforceId')).toHaveText('005JS');
    // Not deletable: the source owns it.
    await expect(page.getByRole('button', { name: /Delete agent/ })).toHaveCount(0);

    const features = page.locator('#f-acmeFeatureDN');
    await features.fill('dir');
    await page.getByRole('option', { name: /directory · InsureDirectory/ }).click();
    await expect(page.locator('.chip', { hasText: 'directory · InsureDirectory' })).toBeVisible();
    await page.getByRole('button', { name: 'Save changes' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Saved.');
    expect(api.seen('GET', '/api/lookup').at(-1)!.query.get('kinds')).toBe('feature,permission');
    expect(api.entry(JSMITH).attributes['acmeFeatureDN']).toEqual([`cn=directory,ou=features,${BASE}`]);
  });

  test('locks and unlocks', async ({ page, api }) => {
    await page.goto(`/entry/agent/${id(PDOE)}`);
    const signIn = page.getByRole('region', { name: 'Sign-in' });
    await expect(signIn.getByText('Locked')).toBeVisible();
    await signIn.getByRole('button', { name: 'Unlock' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Unlocked.');
    await expect(signIn.getByText('Active')).toBeVisible();
    await signIn.getByRole('button', { name: 'Lock' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Locked: they cannot sign in until unlocked.');
    expect(api.entry(PDOE).locked).toBe(true);
  });

  test('cannot unlock a person their source deactivated', async ({ page }) => {
    await page.goto(`/entry/agent/${id(GONE)}`);
    const signIn = page.getByRole('region', { name: 'Sign-in' });
    await expect(signIn.getByText('Deactivated')).toBeVisible();
    await expect(signIn.getByRole('button', { name: 'Unlock' })).toBeDisabled();
  });

  test('resets a password after confirming, and shows the temporary one once', async ({ page, api }) => {
    await page.goto(`/entry/agent/${id(PDOE)}`);
    const reset = page.getByRole('button', { name: 'Reset password' });

    page.once('dialog', (d) => d.dismiss());
    await reset.click();
    expect(api.seen('POST', '/api/entries/agent')).toHaveLength(0);

    page.once('dialog', (d) => d.accept());
    await reset.click();
    await expect(page.locator('code.big')).toHaveText(TEMP_PASSWORD);
    await expect(page.getByText('Must be changed at next sign-in')).toBeVisible();
    await page.getByRole('button', { name: 'Done' }).click();
    await expect(page.locator('code.big')).toHaveCount(0);
  });

  test('deletes a hand-made person after confirming', async ({ page, api }) => {
    await page.goto(`/entry/agent/${id(PDOE)}`);
    page.once('dialog', (d) => {
      expect(d.message()).toBe('Delete pdoe · Pat Doe? This cannot be undone.');
      return d.accept();
    });
    await page.getByRole('button', { name: 'Delete agent' }).click();
    await expect(page).toHaveURL('/people/agent');
    await expect(page.getByRole('row')).toHaveCount(3);
    expect(api.entries.has(PDOE.toLowerCase())).toBe(false);
  });

  test('view-only users see entries but cannot change them', async ({ page, api }) => {
    api.me.permissions = ['view-entries'];
    await page.goto('/people/agent');
    await expect(page.getByRole('row')).toHaveCount(4);
    await expect(page.getByRole('link', { name: 'New agent' })).toHaveCount(0);

    await page.getByRole('link', { name: 'pdoe' }).click();
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Pat Doe');
    await expect(page.getByLabel(/Email/)).toBeDisabled();
    await expect(page.getByRole('button', { name: 'Save changes' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: /Unlock|Lock|Reset password|Delete/ })).toHaveCount(0);
  });
});

test.describe('browsing features', () => {
  test('lists every feature with its description, filters, and grants the chosen ones', async ({ page, api }) => {
    await page.goto(`/entry/internal/${id(TLEE)}`);
    await page.getByRole('button', { name: 'Browse features…' }).click();
    const dialog = page.getByRole('dialog', { name: 'Features' });
    await expect(dialog).toBeVisible();
    await expect(dialog.getByRole('searchbox', { name: 'Filter features' })).toBeFocused();
    await expect(dialog.getByText('Directory maintenance app')).toBeVisible();
    await expect(dialog.getByText('See premiums on saved quotes')).toBeVisible();
    // The held permission is ticked; the features are not.
    await expect(dialog.getByRole('checkbox', { name: /^run-queries/ })).toBeChecked();
    await expect(dialog.getByRole('checkbox', { name: /^directory/ })).not.toBeChecked();
    await expect(dialog.getByRole('status')).toHaveText('1 selected');

    // The filter looks at descriptions too, and shows a matching permission with its feature.
    const filter = dialog.getByRole('searchbox', { name: 'Filter features' });
    await filter.fill('premiums');
    await expect(dialog.getByRole('checkbox')).toHaveCount(2);
    await expect(dialog.getByRole('checkbox', { name: /^quoting/ })).toBeVisible();
    await expect(dialog.getByRole('checkbox', { name: /^read-quotes/ })).toBeVisible();
    await filter.fill('nothing like this');
    await expect(dialog.getByText('No feature matches the filter.')).toBeVisible();
    await filter.fill('');

    // Granting a feature covers its permissions, so the separate grant goes.
    await dialog.getByRole('checkbox', { name: /^directory/ }).check();
    const runQueries = dialog.getByRole('checkbox', { name: /^run-queries/ });
    await expect(runQueries).toBeChecked();
    await expect(runQueries).toBeDisabled();
    await expect(dialog.getByRole('status')).toHaveText('1 selected');
    await dialog.getByRole('checkbox', { name: /^quoting/ }).check();
    await dialog.getByRole('button', { name: 'Apply' }).click();
    await expect(dialog).toBeHidden();

    await expect(page.locator('.chip', { hasText: /^directory/ })).toBeVisible();
    await expect(page.locator('.chip', { hasText: /^quoting/ })).toBeVisible();
    await expect(page.locator('.chip', { hasText: 'run-queries' })).toHaveCount(0);
    await page.getByRole('button', { name: 'Save changes' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Saved.');
    expect(api.entry(TLEE).attributes['acmeFeatureDN']).toEqual(
      [`cn=directory,${FEATURES}`, `cn=quoting,${FEATURES}`]);
  });

  test('does not add a held feature twice', async ({ page, api }) => {
    await page.goto(`/entry/internal/${id(TLEE)}`);
    await page.getByRole('button', { name: 'Browse features…' }).click();
    const dialog = page.getByRole('dialog', { name: 'Features' });
    // Held in other capitals; unticking and ticking it again must not make a second copy.
    const runQueries = dialog.getByRole('checkbox', { name: /^run-queries/ });
    await runQueries.uncheck();
    await runQueries.check();
    await dialog.getByRole('button', { name: 'Apply' }).click();
    await expect(page.locator('.chip')).toHaveCount(1);
    // The value is the one held, as written, so there is nothing to save.
    await expect(page.getByRole('button', { name: 'Save changes' })).toBeDisabled();
    expect(api.seen('PUT', `/api/entries/internal/${id(TLEE)}`)).toHaveLength(0);
    expect(api.entry(TLEE).attributes['acmeFeatureDN']).toEqual([`CN=run-queries,cn=directory,${FEATURES}`]);
  });

  test('changes nothing when cancelled', async ({ page, api }) => {
    await page.goto(`/entry/internal/${id(TLEE)}`);
    await page.getByRole('button', { name: 'Browse features…' }).click();
    const dialog = page.getByRole('dialog', { name: 'Features' });
    await dialog.getByRole('checkbox', { name: /^quoting/ }).check();
    await dialog.getByRole('checkbox', { name: /^run-queries/ }).uncheck();
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await expect(dialog).toBeHidden();
    await expect(page.locator('.chip', { hasText: /quoting/ })).toHaveCount(0);
    await expect(page.locator('.chip', { hasText: 'run-queries' })).toBeVisible();

    // Escape closes it the same way.
    await page.getByRole('button', { name: 'Browse features…' }).click();
    await dialog.getByRole('checkbox', { name: /^quoting/ }).check();
    await page.keyboard.press('Escape');
    await expect(dialog).toBeHidden();
    await expect(page.locator('.chip', { hasText: /quoting/ })).toHaveCount(0);
    expect(api.seen('PUT', `/api/entries/internal/${id(TLEE)}`)).toHaveLength(0);
  });

  test('on Entra, holds features by ID: what is held is ticked, and nothing is added twice', async ({ page, api }) => {
    api.me = { ...api.me, directory: 'entra', passwords: false };
    const directory = id(`cn=directory,${FEATURES}`);
    api.entry(TLEE).attributes['acmeFeatureDN'] = [directory];
    await page.goto(`/entry/internal/${id(TLEE)}`);
    await page.getByRole('button', { name: 'Browse features…' }).click();
    const dialog = page.getByRole('dialog', { name: 'Features' });
    await expect(dialog.getByRole('checkbox', { name: /^directory/ })).toBeChecked();
    await expect(dialog.getByRole('checkbox', { name: /^run-queries/ })).toBeDisabled();
    await expect(dialog.getByRole('status')).toHaveText('1 selected');
    await dialog.getByRole('checkbox', { name: /^read-quotes/ }).check();
    await dialog.getByRole('button', { name: 'Apply' }).click();
    await page.getByRole('button', { name: 'Save changes' }).click();
    await expect(page.locator('p.alert.ok')).toHaveText('Saved.');
    expect(api.entry(TLEE).attributes['acmeFeatureDN']).toEqual(
      [directory, id(`cn=read-quotes,cn=quoting,${FEATURES}`)]);
  });

  test('is not offered where features cannot be changed', async ({ page }) => {
    await page.goto(`/entry/internal/${id(`uid=kbrown,ou=internal,ou=people,${BASE}`)}`);
    await expect(page.getByLabel('Features')).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Browse features…' })).toHaveCount(0);
  });
});
