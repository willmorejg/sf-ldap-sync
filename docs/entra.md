# Microsoft Entra ID as the directory (`DIRECTORY=entra`)

Branch `feat/use-entra`. Entra ID replaces OpenLDAP as the directory and, from step 3, as the sign-in service. The
backend reaches it through [Microsoft Graph](https://learn.microsoft.com/graph/overview), Microsoft's web API for
Entra. Entra has no LDAP on its free tier and cannot load our LDIF schema, so Graph is the way in, and the
LDIF content is mapped onto Entra's own objects below.

`DIRECTORY=ldap` (the default) keeps everything on OpenLDAP, so both run side by side while the move happens.

## Plan and status

| Step | What | State |
|---|---|---|
| 1 | `entra/setup.sh`: app registrations, app roles, extensions, permissions, secrets | Run against the sample External ID tenant on 2026-12-11 |
| 2 | `DIRECTORY=ldap\|entra` for InsureDirectory (people, accounts, grants, lock, reset) | Done for InsureDirectory: tested against a fake Graph, and run live against the tenant on 2026-12-11 (agency › agreement › book, member with policies, agent with grants, grant changes, lookup, lock, unlock, reset; 11/11 checks). The Salesforce sync and CSV intake still write to LDAP |
| 3 | Sign-in through Entra for InsureDirectory and insure-ldap-sample; the token service retired | Not started |
| 4 | Query builder and code generator for Graph (feature lookups to plug into apps) | Not started |
| 5 | Migration job: OpenLDAP to Entra | Not started |
| 6 | Retire OpenLDAP, phpLDAPadmin and the token service | Not started |

## Which tenant, and what is free

One **External ID tenant** (Entra's tenant type for customers and partners) holds everyone: members, agents and
staff. Its core features are free for the first 50,000 monthly active users
([pricing](https://learn.microsoft.com/entra/external-id/external-identities-pricing)). Text-message sign-in codes are
a paid add-on; email one-time codes are free. Entra's own audit and sign-in logs are kept for 7 days on the free
tier; InsureDirectory's audit log (SQLite) is unaffected.

A regular (workforce) tenant works too: set `ENTRA_EMAIL_SIGN_IN=false`, and people sign in with their user principal
name (`uid@domain`).

## How the LDIF content maps onto Entra

| OpenLDAP | Entra | Notes |
|---|---|---|
| People (`ou=members`, `ou=agents`, `ou=internal`, `ou=other`) | Users | The kind is the `acmeUserType` extension, not a folder. The sign-in name is `uid@<tenant domain>`; with an email, an email sign-in identity too |
| `givenName`, `sn`, `cn`, `mail`, `telephoneNumber`, `mobile`, `street`, `l`, `st`, `postalCode`, `title`, `employeeNumber`, `departmentNumber` | `givenName`, `surname`, `displayName`, `mail`, `businessPhones`, `mobilePhone`, `streetAddress`, `city`, `state`, `postalCode`, `jobTitle`, `employeeId`, `department` | Graph's own user properties |
| `uid`, `displayName`, `acmeUserType`, `acmeAddressLine2`, `acmePolicyNumber` (several values), `acmeDeactivated`, `acmeSalesforceId`, `acmeSource` | Directory extensions on users | Named `extension_<api app ID>_<name>`, owned by acme-insurance-api |
| Agencies, agreements, books, clients, underwriting companies | Security groups | `acmeAccountLevel` (agency, agreement, book, client, underwriting-company), `cn` (the account number), `acmeSalesforceId`, `acmeSource` as group extensions. An agreement is a member of its agency, a book of its agreement |
| An agreement's `acmeUnderwritingCompanyDN` | Group extension holding the company group's ID | |
| `acmeAccountDN` (account grants) | Membership of the account's group | Deleting a group drops its members, as refint did |
| Features and permissions (`ou=features`) | App roles of acme-insurance-api: `feature.permission`, or the feature alone when it has none (`tester`) | Defined in `entra/tenant.json`, read-only in InsureDirectory |
| `acmeFeatureDN` (feature grants) | App role assignments | Granting a feature assigns all its roles; InsureDirectory shows the feature when all are held |
| Lock (`pwdAccountLockedTime`) | `accountEnabled: false` | |
| Password reset (`userPassword` + `pwdReset`) | `passwordProfile` with `forceChangePasswordNextSignIn` | |
| ppolicy (lockout, history, per-type rules) | Entra's built-in password rules and smart lockout | One policy for everyone |
| Constraint overlay (allowed user types, ZIP format, feature DNs) | The backend's own checks (`EntryRules`, `MailingAddress`, the Entra store) | |
| `entryUUID` (the token's `sub`) | The user's object ID | |

InsureDirectory's screens and JSON are unchanged: the Entra store answers in LDAP attribute names. Ids in URLs are
Entra object IDs instead of base64url DNs, and features are `feature:<name>`.

## Step 1: preparing the tenant

1. **Create the tenant** (once, in a browser). Sign in to the [Entra admin center](https://entra.microsoft.com)
   with your account. Under **Entra ID › Overview › Manage tenants › Create**, choose **External**, give it a name
   (for example Acme Insurance) and a domain prefix (for example `acmeinsurance`, giving
   `acmeinsurance.onmicrosoft.com`). An External tenant is linked to an Azure subscription (your free Azure account's
   works). The External ID core is free up to 50,000 monthly active users, so nothing here should be billed; the
   subscription's Cost Management page shows it if anything ever is.
2. **Run the setup**, which signs in with the Azure CLI in a container (no install on the host):
   ```bash
   entra/setup.sh acmeinsurance.onmicrosoft.com --dry-run
   entra/setup.sh acmeinsurance.onmicrosoft.com
   ```
   It prints a device code: open the address it shows, enter the code and sign in as the tenant's administrator.
   The sign-in is kept in the `entra-az-cli` podman volume for re-runs.
3. **Switch the backend** when you want it on Entra: `DIRECTORY=entra` in `.env`, then rebuild and recreate the
   backend container. `DIRECTORY=ldap` switches back.

What the setup creates (all named in `entra/tenant.json`):

- **acme-insurance-api**: the 12 app roles (every feature and permission of the LDIF files, plus `tester`), the 11
  directory extensions, an `access` scope for the sign-in apps of step 3, and its service principal.
- **acme-directory-backend**: the backend's identity for Graph, with these application permissions, consented:
  `User.ReadWrite.All`, `User-PasswordProfile.ReadWrite.All`, `Group.ReadWrite.All`, `GroupMember.ReadWrite.All`,
  `AppRoleAssignment.ReadWrite.All`, `Application.Read.All`; and the **User Administrator** directory role, which an
  app needs before Graph lets it reset passwords. These are broad: anyone holding its client secret can change any
  user or group in the tenant, so the secret lives only in `.env`.
- **insure-directory** and **insure-sample**: sign-in apps (redirect URIs `http://localhost:8080/auth/callback`,
  `http://localhost:4200/auth/callback`, `http://localhost:8086/callback`) for step 3.
- In `sf-ldap-sync/.env`: `ENTRA_TENANT_ID`, `ENTRA_DOMAIN`, `ENTRA_API_APP_ID`, `ENTRA_CLIENT_ID`,
  `ENTRA_CLIENT_SECRET`, `ENTRA_DIRECTORY_CLIENT_ID`, `ENTRA_DIRECTORY_CLIENT_SECRET`. In
  `insure-ldap-sample/.env`: `ENTRA_SAMPLE_CLIENT_ID`, `ENTRA_SAMPLE_CLIENT_SECRET`. Client secrets last a year;
  `--rotate` replaces them.

Re-running is safe. App roles removed from `tenant.json` are disabled, not deleted, so their IDs are never reused.
Graph cannot change an extension's type in place; the setup warns instead.

## Step 2: the directory switch

- `common/graph/GraphClient`: the backend's Graph client (client credentials, token cached, paging, retries on 429,
  503 and 504). `common/graph/EntraConfig`: the `entra.*` settings.
- `directory/service/EntryStore`, with `LdapEntryStore` (the former `EntryService`, unchanged in behaviour) and
  `EntraEntryStore`. `EntryService` is what the API routes call; it picks the store from `DIRECTORY`.
  `EntryRules` holds what both follow: editable fields, ownership by source, required fields, temporary passwords.
- Graph failures reach the API as the same status for 400, 403, 404 and 409, and 502 otherwise
  (`graph_<code>` in the error body).
- Tests: `EntraEntryStoreTest` runs the store against `FakeGraph`, an in-memory stand-in for Graph and the token
  endpoint, so builds never need a tenant.

**Entra is eventually consistent.** For a few seconds after a write, a read can reach a replica that has not seen
it: a new group is "not found", a new group cannot yet be made a member of its parent, a disabled account still reads
as enabled, a deleted book still shows under its agreement. The Entra store therefore re-reads after each write until
the change shows (about 7 seconds at most), and retries adding a member that names a new object (about 20 seconds);
an agreement or book whose parent link still fails is deleted again. Deleting a parent straight after its last child
can still be refused for a few seconds ("has entries below it"); trying again shortly after works. `FakeGraph.lag(n)`
imitates this in the tests. The setup script retries the same way when it creates a service principal for a new app.

Not yet on Entra: the Salesforce sync and CSV intake (they still write to OpenLDAP), the query builder (step 4), and
sign-in (InsureDirectory still signs staff in through the token service, which reads OpenLDAP; step 3). Lists and
searches read up to 5,000 users or groups and match names in the backend, which is fine for a sample tenant;
a large tenant would want Graph's `$search` instead.
