# Microsoft Entra ID as the directory (`DIRECTORY=entra`)

Entra ID replaces OpenLDAP as the directory and as the sign-in service. The backend reaches it through
[Microsoft Graph](https://learn.microsoft.com/graph/overview), Microsoft's web API for Entra. Entra has no LDAP on its
free tier and cannot load our LDIF schema, so Graph is the way in, and the LDIF content is mapped onto Entra's own
objects below.

The move is not finished: the people and accounts in OpenLDAP have not been copied, so `DIRECTORY=ldap` is still the
default when nothing is set, and both can be run from the same code. They do not share data: a change made in one does
not reach the other.

## Plan and status

| Step | What | State |
|---|---|---|
| 1 | `entra/setup.sh`: app registrations, app roles, extensions, permissions, secrets | Run against the sample External ID tenant on 2026-12-11 |
| 2 | `DIRECTORY=ldap\|entra` for InsureDirectory (people, accounts, grants, lock, reset), the Salesforce sync and the CSV intake | Done for InsureDirectory: tested against a fake Graph, and run live against the tenant on 2026-12-11 (agency › agreement › book, member with policies, agent with grants, grant changes, lookup, lock, unlock, reset; 11/11 checks). The Salesforce sync, its trigger and the CSV intake: tested against a fake Graph, and run live against the tenant on 2026-12-12 with made-up Salesforce records and CSV files; no real Salesforce org yet |
| 3 | Sign-in through Entra for InsureDirectory and insure-ldap-sample: Entra issues the tokens, people sign in with an emailed one-time code | InsureDirectory: signed in for real with an emailed code on 2026-12-11. insure-ldap-sample: a member added in InsureDirectory signed in and saw their policies on 2026-12-12 |
| 4 | Query builder and code generator for Graph (feature lookups to plug into apps) | Built. Every kind of generated code compiled and run against the tenant on 2026-12-12 (15 combinations, plus the token check with local tokens) |
| 5 | Migration job: OpenLDAP to Entra | The report is built and was run on 2026-12-12: none of the 11 people are ready, all having placeholder or local email addresses. The copy itself is not started |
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
| An agreement's `acmeUnderwritingCompanyDN` | Group extension holding the company group's ID | Nothing clears it when the company is deleted, as refint did: the agreement keeps the old ID until another company is picked |
| `acmeAccountDN` (account grants) | Membership of the account's group | Deleting a group drops its members, as refint did. Not in tokens: applications ask Graph |
| Features and permissions (`ou=features`) | App roles of acme-insurance-api: `feature.permission`, or the feature alone when it has none (`tester`) | Defined in `entra/tenant.json`, read-only in InsureDirectory |
| `acmeFeatureDN` (feature grants) | App role assignments | Granting a feature assigns all its roles; InsureDirectory shows the feature when all are held |
| Lock (`pwdAccountLockedTime`) | `accountEnabled: false` | |
| Passwords, resets and ppolicy (`userPassword`, `pwdReset`, lockout, history) | None: a one-time code by email | Graph wants a password for a new user, so the backend sets a random one that nobody sees |
| OAuth clients (`ou=oauth-clients`) | App registrations | `clientApps` in `entra/tenant.json` |
| Service accounts and ACLs (svc-sync, svc-directory, svc-auth) | One app registration, acme-directory-backend, with Graph permissions | The sync and InsureDirectory are no longer kept apart by the directory |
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
   It prints an address: open it in a browser on the same machine and sign in as the tenant's administrator.
   (Device codes do not work: Entra's [security
   defaults](https://learn.microsoft.com/entra/fundamentals/security-defaults) block them, with error AADSTS530035.)
   The sign-in is kept in the `entra-az-cli` podman volume for re-runs.
3. **Switch the backend** when you want it on Entra: `DIRECTORY=entra` in `.env`, then rebuild and recreate the
   backend container. `DIRECTORY=ldap` switches back. In insure-ldap-sample, set `SAMPLE_AUTH=entra`.

What the setup creates (all named in `entra/tenant.json`):

- **acme-insurance-api**: the 12 app roles (every feature and permission of the LDIF files, plus `tester`), the 11
  directory extensions, an `access` scope for the sign-in apps of step 3, and its service principal.
- **acme-directory-backend**: the backend's identity for Graph, with these application permissions, consented:
  `User.ReadWrite.All`, `User-PasswordProfile.ReadWrite.All`, `Group.ReadWrite.All`, `GroupMember.ReadWrite.All`,
  `AppRoleAssignment.ReadWrite.All`, `Application.Read.All`; and the **User Administrator** directory role, which an
  app needs before Graph lets it reset passwords. These are broad: anyone holding its client secret can change any
  user or group in the tenant, so the secret lives only in `.env`.
- **insure-directory** and **insure-sample**: sign-in apps (redirect URIs `http://localhost:8080/auth/callback`,
  `http://localhost:4200/auth/callback`, `http://localhost:8086/callback`) for step 3. When the apps are on Azure
  ([azure.md](azure.md)), their addresses there are added, from `AZURE_DIRECTORY_URL` and `AZURE_SAMPLE_URL` in `.env`.
  Any other redirect URI is removed.
- In `sf-ldap-sync/.env`: `ENTRA_TENANT_ID`, `ENTRA_DOMAIN`, `ENTRA_API_APP_ID`, `ENTRA_CLIENT_ID`,
  `ENTRA_CLIENT_SECRET`, `ENTRA_DIRECTORY_CLIENT_ID`, `ENTRA_DIRECTORY_CLIENT_SECRET`. In
  `insure-ldap-sample/.env`: `ENTRA_SAMPLE_CLIENT_ID`, `ENTRA_SAMPLE_CLIENT_SECRET`. Client secrets last a year;
  `--rotate` replaces them.

Re-running is safe. App roles removed from `tenant.json` are disabled, not deleted, so their IDs are never reused.
Graph cannot change an extension's type in place; the setup warns instead.

## Step 3: signing in through Entra

People sign in on Entra's page with a **one-time code emailed to them**: nobody has a password, so InsureDirectory
shows no Reset password button in Entra mode (`/api/me` says `passwords: false`) and the API refuses one. Entra
issues the access tokens both apps trust; the token service is no longer used for sign-in when `DIRECTORY=entra`
(sf-ldap-sync) or `SAMPLE_AUTH=entra` (insure-ldap-sample).

What `entra/setup.sh` adds for it (`signIn` in `entra/tenant.json`):

- **The sign-in flow** `acme-sign-in`: email one-time passcode, sign-up off (only people InsureDirectory or the setup
  created can sign in), linked to insure-directory and insure-sample.
- **acme-insurance-api** issues version 2 access tokens (issuer `https://{tenant}.ciamlogin.com/{tenant}/v2.0`,
  audience its app ID) and accepts mapped claims.
- **The claims-mapping policy** `acme-insurance-claims` on acme-insurance-api puts our attributes into its access
  tokens: `uid`, `user_type`, `policies`, `address_line2` (extensions) and `name`, `email`, `phone_number`,
  `street_address`, `locality`, `region`, `postal_code`. The features come by themselves, as `roles`
  (`directory.view-entries`, `tester`, ...).
- **Consent** for both sign-in apps to ask for acme-insurance-api's `access` scope and `openid offline_access profile
  email`, for everyone, so nobody is asked.
- `ENTRA_AUTHORITY` in both `.env` files.
- `--staff EMAIL "NAME"` adds the first staff member: an internal user with an email sign-in and the three
  `directory.*` roles. Everyone else is added in InsureDirectory.

The apps:

- **InsureDirectory** (`directory/auth/EntraSignIn`): the browser goes to Entra's authorize endpoint (code + PKCE,
  scope `openid offline_access api://{api}/access`); the backend redeems the code and refreshes with the
  insure-directory secret, verifies the access token against Entra's published keys (issuer from discovery, audience
  acme-insurance-api), and reads the permissions from `roles` (`directory.*`) and the user name from `uid`.
- **Sign out** in either app ends the app's own session, then sends the browser to Entra's sign-out page. Entra keeps
  a session of its own in the browser; without that step the next sign-in would go through unasked. Entra comes back
  to the app's registered redirect URI, without a code. The other app's own session, if it has one, stays open.
- **insure-ldap-sample**: `SAMPLE_AUTH=entra` reads Entra's discovery document, asks for the same scope, and checks
  tokens of type `JWT` for acme-insurance-api. It reads `uid`, `roles` (as features: `tester` and `feature.permission`),
  `policies` (a list or one string) and the flat address claims.

**Lifetimes.** Entra's access tokens last
[60 to 90 minutes](https://learn.microsoft.com/entra/identity-platform/configurable-token-lifetimes) by default, against
15 minutes for the token service's. Both apps refresh a token shortly before it expires, and only then does a changed
grant or a lock reach someone who is already signed in. Signing in anew always uses the current state. If 90 minutes is
too long, Entra allows a shorter lifetime through a token lifetime policy; the setup does not set one.

**Accounts are not in the token.** Read them from Graph (step 4). Features and policies are.

The flow as a diagram: [sequence/entra-sign-in.md](sequence/entra-sign-in.md).

A staff member created through Graph with an email identity signs in with the one-time code (2026-12-11).
A member added in InsureDirectory signs in to insure-ldap-sample the same way and sees their policies, so the
`policies` extension reaches the token (2026-12-12).

To try it: add yourself as staff, restart the backend, and sign in at http://localhost:8080 with the code Entra
emails you.

```bash
entra/setup.sh sampleacmeinsurance.onmicrosoft.com --staff you+staff@example.com "Your Name"
```

### Email addresses

Each person needs **their own** address: it is how Entra knows them. Entra refuses a second user with the same one, in
any case (tried on 2026-12-12), and InsureDirectory answers 409. To give several test accounts one mailbox, use tagged
addresses, which Gmail, Outlook.com and others deliver to the same inbox: `you+member@example.com`,
`you+agent@example.com`. To Entra they are different people.

Never give anyone the address of the tenant's **administrator**: External ID has a
[known issue](https://learn.microsoft.com/entra/external-id/customers/troubleshooting-known-issues) where that can
keep the administrator from signing in to the tenant. `--staff` refuses it for the administrator who is signed in.

**Administrator access needs a backup.** Entra asks the administrator for multifactor authentication, so losing that
one device can lock everyone out of the tenant. For this sample, add a second sign-in method at
`https://mysignins.microsoft.com/security-info?tenantId={tenant ID}` (the tenant ID matters: without it the page can
open the personal Microsoft account). A production tenant needs a second administrator account with its own sign-in
method.

Changing a person's Email in InsureDirectory changes the address they sign in with. It cannot be emptied.

## Step 4: the query builder

With `DIRECTORY=entra`, the Query builder page asks Microsoft Graph instead of LDAP. It starts from a question:

| Question | Asks | Permission for your application |
|---|---|---|
| Does the signed-in person have a feature? | Nobody: the `roles` claim of their access token | None. Prefer this one |
| Which features does a person have? | Their app role assignments | `Directory.Read.All` |
| Who has a feature? | acme-insurance-api's assignments | `Application.Read.All` |
| Which accounts may a person see? | Their direct group memberships, then everything below each | `Directory.Read.All` |
| Find people or accounts | Users or groups, with a filter | `User.Read.All` or `Group.Read.All` |

The permissions are the smallest Microsoft documents for each request. The generated code was run with the backend's
broader ones, so try it with your application's own registration before relying on them.

- The browser builds the request (`frontend/src/app/pages/graph-query.ts`); the code and Run use the same one. Code
  comes for the Graph SDK for Java, for Java's HttpClient (with Jackson) and for curl (with jq; first page only).
- `directory/service/EntraQueryService` runs it. The backend can change everyone in the tenant, so it accepts only
  the read-only paths above, takes the query string apart and rebuilds it.
- Graph has no "contains". Requests send `$count=true` and `ConsistencyLevel: eventual`, which "is not", "is empty"
  and filters on descriptions need.
- Queries are saved in the same table as LDAP ones; the page lists those of the directory in use.

**Account grants must be read from direct memberships.** A book's group is a member of its agreement's, and that of
its agency's, so a person's *transitive* memberships, and a token's `groups` claim, also name every account *above* a
grant. Reading those would turn access to one book into access to the agency. Read `memberOf`, then go down with
`transitiveMembers`, as InsureDirectory and the generated code do.

## Step 5: the migration report

**Tools › Move to Entra** in InsureDirectory (for people with `edit-entries`; `GET /api/migration/report`) reads
OpenLDAP and the tenant, whatever `DIRECTORY` is, and lists what would stop people signing in after a copy. It writes
nothing. `sync/migration/MigrationChecks` holds the rules:

| Finding | Meaning |
|---|---|
| `no-email`, `invalid-email` | No address, or not a complete one |
| `undeliverable-email` | A placeholder or local domain (`example.com`, `.example`, `localhost`, ...): the sign-in code cannot arrive |
| `shared-email` | Another person in OpenLDAP has the same address, in any case |
| `email-in-entra` | Somebody else in the tenant has it, the administrators included |
| `name-clash` | Two uids would get the same sign-in name once refused characters become `_`, or Entra already uses it |
| `other-kind-in-entra` | Entra has the uid with another user type |
| `several-emails`, `unknown-feature` (notes) | Entra keeps the first address; a feature without an app role would be lost |

Passwords cannot be copied, and nobody needs one: people sign in with an emailed code.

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

### The Salesforce sync and the CSV intake

They follow the same switch: with `DIRECTORY=entra` they write to Entra **and no longer to OpenLDAP**. Schedules,
the inbox folders, the safety limits, ownership by source and `DRY_RUN` work as before.

- `sync/SyncTarget` is the directory as the two see it, with `sync/ldap` (the former code, unchanged in behaviour) and
  `sync/entra`.
- A CSV file's `accounts` column takes `sf:<Salesforce ID>`, `client:<client ID>` or a group's object ID, and its
  `features` column `feature` or `feature/permission`. DNs are refused: Entra has none.
- A person needs an email address to sign in. One without it is created with a warning. An empty email in the source
  keeps the address Entra has, and an address somebody else signs in with fails that row or agent only.
- People who leave Salesforce, and CSV rows with `active=false`, are disabled (`accountEnabled: false`) and marked
  `acmeDeactivated`.
- `/sync/salesforce` needs Entra's access token for acme-insurance-api with `sync.run-sync` among its `roles`. The app
  role can only be given to people, and the apps keep their tokens on the server, so there is no ready way to get such
  a token for curl. Use InsureDirectory instead: **Tools › Salesforce sync › Run sync**, for people with the
  `sync` feature's `run-sync` (sign in again after it is granted). It starts the same run in the background.

**Runs that follow each other quickly.** The sync compares with what Graph shows, which can be behind (searches
most of all). So it remembers the groups it made or deleted for an hour (`RecentGroups`) and
the people it wrote for 15 minutes (`RecentPeople`), in memory. Someone the sync just wrote and you then delete in the
Entra admin center is therefore missed until that time is over or the backend restarts.

**A grant only seconds old can refuse to be taken away.** Graph answers 404 and the grant stays (seen on the tenant on
2026-12-12, for memberships and app roles). `EntraObjects` retries for about 15 seconds, and if the grant is still
listed it reports an error: a 404 is never taken for "already gone" by itself.

Lists and searches read up to 5,000 users or groups and match names in the backend, which is fine for a sample tenant;
a large tenant would want Graph's `$search` instead.
