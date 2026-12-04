import type { FieldDef, KindDef } from '../../src/app/core/api';

/**
 * The entry kinds as GET /api/kinds returns them, mirroring backend Kinds.java.
 * When a kind or field changes there, change it here too.
 */

const BASE = 'dc=acmeinsurance,dc=com';

const text = (attribute: string, label: string, help: string | null = null): FieldDef =>
  ({ attribute, label, type: 'TEXT', required: false, dnKinds: null, help });
const required = (attribute: string, label: string, help: string | null = null): FieldDef =>
  ({ ...text(attribute, label, help), required: true });
const list = (attribute: string, label: string, help: string | null = null): FieldDef =>
  ({ ...text(attribute, label, help), type: 'TEXT_LIST' });
const dnList = (attribute: string, label: string, dnKinds: string[], help: string | null = null): FieldDef =>
  ({ ...text(attribute, label, help), type: 'DN_LIST', dnKinds });
const dn = (attribute: string, label: string, dnKinds: string[]): FieldDef =>
  ({ ...text(attribute, label), type: 'DN', dnKinds });
const readOnly = (attribute: string, label: string, help: string): FieldDef =>
  ({ ...text(attribute, label, help), type: 'READONLY' });

const accounts = dnList('acmeAccountDN', 'Account access', ['agency', 'agreement', 'book', 'client'],
  'Agencies, agreements, books or clients this person may see');
const features = dnList('acmeFeatureDN', 'Features', ['feature', 'permission'],
  'A feature grants all of its permissions');
const policies = list('acmePolicyNumber', 'Policy numbers', 'One policy number per line');
const title = text('title', 'Job title');
const sfId = readOnly('acmeSalesforceId', 'Salesforce ID', 'Set by the Salesforce sync');

/** Kind definition plus the attributes Salesforce/CSV-owned entries may still change (not sent by the API). */
export interface MockKind extends KindDef {
  editableWhenManaged: string[];
}

function person(id: string, label: string, plural: string, description: string, userType: string, rdn: string,
                policy: string | null, access: string[], extra: FieldDef[], editableWhenManaged: string[] = []): MockKind {
  return {
    id, label, plural, group: 'People', description, structuralClass: 'inetOrgPerson',
    objectClasses: ['inetOrgPerson', 'acmeUser', ...access], rdnAttribute: 'uid', baseRdn: `${rdn},ou=people`,
    parentKind: null, childKind: null, sourceTracked: true, userType, passwordPolicy: policy,
    fields: [
      required('uid', 'User name', 'Sign-in name; cannot be changed later'),
      text('givenName', 'First name'),
      required('sn', 'Last name'),
      text('cn', 'Full name', 'Left empty: first and last name'),
      text('displayName', 'Display name'),
      text('mail', 'Email'),
      text('telephoneNumber', 'Phone'),
      text('mobile', 'Mobile'),
      text('street', 'Address line 1', 'Mailing address'),
      text('acmeAddressLine2', 'Address line 2'),
      text('l', 'City'),
      text('st', 'State', 'Two-letter code, for example OH'),
      text('postalCode', 'ZIP code', '12345 or 12345-6789'),
      ...extra,
    ],
    editableWhenManaged,
  };
}

function account(id: string, label: string, plural: string, description: string, objectClass: string,
                 baseRdn: string | null, parentKind: string | null, childKind: string | null, extra: FieldDef[],
                 editableWhenManaged: string[] = []): MockKind {
  return {
    id, label, plural, group: 'Accounts', description, structuralClass: objectClass, objectClasses: [objectClass],
    rdnAttribute: 'cn', baseRdn, parentKind, childKind, sourceTracked: true, userType: null, passwordPolicy: null,
    fields: [required('cn', 'Account number', 'Cannot be changed later'), text('displayName', 'Name'),
      text('description', 'Description'), ...extra],
    editableWhenManaged,
  };
}

function reference(id: string, label: string, plural: string, description: string, objectClass: string,
                   baseRdn: string | null, parentKind: string | null, childKind: string | null): MockKind {
  return {
    id, label, plural, group: 'Reference data', description, structuralClass: objectClass,
    objectClasses: [objectClass], rdnAttribute: 'cn', baseRdn, parentKind, childKind, sourceTracked: false,
    userType: null, passwordPolicy: null,
    fields: [required('cn', 'Name', 'Cannot be changed later'), text('displayName', 'Display name'),
      text('description', 'Description')],
    editableWhenManaged: [],
  };
}

export const KINDS: MockKind[] = [
  person('member', 'Member', 'Members', 'Insureds: they see their own policies', 'member', 'ou=members', null,
    ['acmeMemberAccess'], [policies]),
  person('agent', 'Agent', 'Agents', 'Brokers and agents, mostly maintained from Salesforce', 'agent', 'ou=agents',
    'ou=agents', ['acmeAccountAccess', 'acmeFeatureAccess'], [title, accounts, features, sfId], ['acmeFeatureDN']),
  person('internal', 'Internal user', 'Internal users', 'Home office staff', 'internal', 'ou=internal', 'internal',
    ['acmeFeatureAccess', 'acmeAccountAccess'],
    [title, text('employeeNumber', 'Employee number'), text('departmentNumber', 'Department'), features, accounts]),
  person('other', 'Other user', 'Other users', 'Auditors, partners and anyone else', 'other', 'ou=other', null,
    ['acmeFeatureAccess', 'acmeAccountAccess', 'acmeMemberAccess'], [title, features, accounts, policies]),
  account('agency', 'Agency', 'Agencies', 'Brokers and MGAs: the top of the account tree', 'acmeAgencyAccount',
    'ou=agencies,ou=accounts', null, 'agreement', [sfId]),
  account('agreement', 'Agreement', 'Agreements', 'Contracts or product lines within an agency',
    'acmeAgreementAccount', null, 'agency', 'book',
    [dn('acmeUnderwritingCompanyDN', 'Underwriting company', ['underwritingCompany']), sfId],
    ['acmeUnderwritingCompanyDN']),
  account('book', 'Book', 'Books', 'Portfolios of policies within an agreement', 'acmeBookAccount', null,
    'agreement', null, [sfId]),
  account('client', 'Client', 'Clients', 'Internally generated client IDs, outside the agency tree',
    'acmeClientAccount', 'ou=clients,ou=accounts', null, null, []),
  reference('underwritingCompany', 'Underwriting company', 'Underwriting companies',
    'The companies an agreement may name', 'acmeUnderwritingCompany', 'ou=underwritingCompanies', null, null),
  reference('feature', 'Feature', 'Features', 'Application features; granting one grants its permissions',
    'acmeFeature', 'ou=features', null, 'permission'),
  reference('permission', 'Permission', 'Permissions', 'One permission within a feature', 'acmePermission', null,
    'feature', null),
];

export { BASE };

/** What GET /api/kinds sends: the definitions without the mock's own field. */
export function publicKinds(): KindDef[] {
  return KINDS.map(({ editableWhenManaged: _, ...k }) => k);
}
