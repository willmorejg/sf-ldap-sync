# Acme Insurance directory: sync, InsureDirectory and sign-in

<center><sm><b>SonarQube:</b></sm></center>

[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=willmorejg_sf-ldap-sync&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=willmorejg_sf-ldap-sync)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=willmorejg_sf-ldap-sync&metric=coverage)](https://sonarcloud.io/summary/overall?id=willmorejg_sf-ldap-sync)
[![Maintainability Rating](https://sonarcloud.io/api/project_badges/measure?project=willmorejg_sf-ldap-sync&metric=sqale_rating)](https://sonarcloud.io/summary/overall?id=willmorejg_sf-ldap-sync)
[![Reliability Rating](https://sonarcloud.io/api/project_badges/measure?project=willmorejg_sf-ldap-sync&metric=reliability_rating)](https://sonarcloud.io/summary/overall?id=willmorejg_sf-ldap-sync)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=willmorejg_sf-ldap-sync&metric=security_rating)](https://sonarcloud.io/summary/overall?id=willmorejg_sf-ldap-sync)

Keeps the Acme Insurance directory in step with its sources, gives staff a web app to maintain it, and signs people in
to applications with their features and policies in an OAuth 2.0 access token.

**The directory is Microsoft Entra ID.** It replaces OpenLDAP, which is still in this project: `DIRECTORY` in `.env`
picks one of the two, and everything below follows it.

| | `DIRECTORY=entra` | `DIRECTORY=ldap` |
|---|---|---|
| Role | The directory we are moving to | The former directory, kept until the move is finished |
| Where people, accounts and features live | A Microsoft Entra External ID tenant, reached through Microsoft Graph | The `openldap` container |
| Who signs people in | Entra: a one-time code sent to their email address | This project's token service: user name and password |
| Who issues access tokens | Entra | The token service |
| By-hand administration | InsureDirectory, Entra admin center | InsureDirectory, phpLDAPadmin |

Still to do: copying the people and accounts in OpenLDAP to Entra, then retiring OpenLDAP, phpLDAPadmin and the token
service. Until then **`ldap` is still the default when `DIRECTORY` is not set**, and the `openldap` container must run
in both modes (the backend waits for it). Setup, mapping and status: [docs/entra.md](docs/entra.md).

| What | In Entra | In OpenLDAP | Source | How |
|---|---|---|---|---|
| Agency > agreement > book tree | Nested security groups | `ou=agencies,ou=accounts` | Salesforce Account record types | Camel route, nightly and on change |
| Brokers and agents | Users, `acmeUserType` agent | `ou=agents,ou=people` | Salesforce User | Camel route, nightly and on change |
| Internal users, members, others | Users, by `acmeUserType` | `ou=internal`, `ou=members`, `ou=other` | Not in Salesforce | CSV drop folder for now |
| Clients (internal client IDs) | Security groups | `ou=clients,ou=accounts` | By hand | InsureDirectory |
| Features and permissions | App roles | `ou=features` | By hand | Entra: `entra/tenant.json`. OpenLDAP: InsureDirectory |

It is a Podman Compose project with two containers:

- **backend**: one Camel Quarkus app on http://localhost:8080/ with three parts:
  - the **sync**. Its YAML routes decide *when* a sync runs; Java code decides *what* to write.
  - **InsureDirectory**, a directory maintenance app for customer service and developers: its API, and the Angular app
    from `frontend/` (see [InsureDirectory](#insuredirectory)).
  - the **token service**, the OAuth 2.0 authorization server used with OpenLDAP (see
    [Token service](#token-service-openldap-only)). With Entra, nothing uses it to sign in.

  With Entra, the sync and InsureDirectory reach Microsoft Graph as one app registration, acme-directory-backend. With
  OpenLDAP, each part binds as its own service account (svc-sync, svc-directory, svc-auth).
- **openldap**: OpenLDAP 2.6 with phpLDAPadmin (nginx + php-fpm) at http://localhost:8090/.

Further documentation, including sequence diagrams of every flow, is in [docs/](docs/index.md).

```
.
├── compose.yaml, .env.example
├── docs/
│   ├── index.md                      documentation index + system overview
│   ├── entra.md                      Entra ID: the tenant, the mapping, sign-in, queries, what is left of the move
│   ├── LDAP_Schema_Definition.md     directory definition: user types and what each may hold, in Entra and OpenLDAP
│   ├── business/                     executive summary and onboarding walkthrough (PDF)
│   └── sequence/                     Mermaid sequence diagrams (sign-in, sync, CSV, OAuth flows, startup)
├── entra/
│   ├── setup.sh, setup_tenant.py      prepares the Entra tenant and writes the ENTRA_* values to .env
│   └── tenant.json                    app roles (features), extensions, app registrations, sign-in flow, claims
├── azure/                             deploy.sh, deploy.py, main.bicep: both apps on Azure Container Apps
├── openldap/                          the former directory
│   ├── Containerfile, entrypoint.sh   first start builds cn=config + tree from ldif/
│   ├── smoke-test.sh                  checks the overlays/ACLs the sync relies on
│   ├── migrations/                    one-off scripts that bring an existing server up to date
│   ├── phpldapadmin/                  config.php, nginx site, php.ini for the web UI
│   └── ldif/
│       ├── 00-config-global.ldif      modules
│       ├── 01-acmeinsurance-schema.ldif   acmeUser, acmeAccountAccess, acmeMemberAccess, acmeAccount...,
│       │                                  acmeUnderwritingCompany, acmeUnderwritingCompanyDN (agreements)
│       ├── 02-acmeinsurance-sync-schema.ldif  NEW: acmeSource, acmeDeactivated, acmeSyncManaged
│       ├── 03-acmeinsurance-auth-schema.ldif  NEW: acmeFeature, acmePermission, acmeFeatureDN, acmeOAuthClient
│       ├── 10-config-db.ldif          mdb, indexes, limits, ACLs, ppolicy/unique/refint/constraint
│       ├── 20-dit.ldif                OUs, service accounts, password policies
│       ├── 30-sample-clients.ldif     two made-up client IDs (LOAD_SAMPLES=true)
│       ├── 31-sample-agencies.ldif    AG0042 sample tree + one agent (LOAD_SAMPLE_AGENCIES=true; not with the sync)
│       ├── 32-sample-features.ldif    quoting > read-quotes, write-quotes
│       ├── 33-sample-oauth-public.ldif        demo-spa (PKCE) client (LOAD_SAMPLES=true)
│       ├── 34-sample-oauth-confidential.ldif  demo-app client (LOAD_SAMPLES=true + OAUTH_DEMO_CLIENT_SECRET)
│       ├── 35-sample-underwriting-companies.ldif  two companies (LOAD_SAMPLES or LOAD_SAMPLE_AGENCIES)
│       ├── 36-insure-directory.ldif   the "directory" feature: view-entries, edit-entries, run-queries
│       ├── 37-oauth-insure-directory.ldif  the insure-directory OAuth client (DIRECTORY_CLIENT_SECRET)
│       └── 38-sync-feature.ldif       the "sync" feature: run-sync (the HTTP trigger)
├── backend/                         the Quarkus app (one Gradle build; Containerfile, build context: the repo root)
│   └── src/main/
│       ├── resources/application.properties   all settings: ldap.*, auth.*, sync.*, directory.*
│       ├── resources/routes/*.camel.yaml      common (REST and error config), csv-intake, salesforce-sync,
│       │                                      directory-api
│       ├── resources/templates/, META-INF/openapi.yaml   login page; base OpenAPI document of the token service
│       └── java/com/acmeinsurance/
│           ├── common/      Constants, graph/ (Microsoft Graph client), ldap/ (config, pools, DN helpers), web/, log/
│           ├── sync/        core/ (pure logic), entra/ and ldap/ (the two targets), salesforce/, csv/, migration/, web/
│           ├── auth/        the token service (OpenLDAP only): ldap/, token/, web/ (/oauth2, metadata, JWKS)
│           └── directory/   auth/ (sign-in, sessions, guard), model/ (kinds of entry), service/, db/ (SQLite), ldap/
├── frontend/                          InsureDirectory's Angular 22 app (standalone components, signals, CSS grid)
└── samples/csv/{internal,members,other}/   example files for the inbox
```

## Quick start

### On Microsoft Entra ID

```sh
cp .env.example .env          # set the passwords (the openldap container needs them in both modes);
                              # SF_ENABLED=false until Salesforce values are in

# Once: prepare the tenant (creating one: docs/entra.md, step 1). It signs in through your browser, and writes the
# ENTRA_* values and secrets to .env. Try it with --dry-run first.
entra/setup.sh acmeinsurance.onmicrosoft.com
entra/setup.sh acmeinsurance.onmicrosoft.com --staff you+staff@example.com "Your Name"   # the first staff member

# In .env: DIRECTORY=entra
podman compose up --build -d

# InsureDirectory: http://localhost:8080/ (sign in with the code Entra emails you)
podman compose logs -f backend
```

Everyone else is added in InsureDirectory, by the CSV intake or by the Salesforce sync. Each person needs their own
email address, because that is what they sign in with. The files in `samples/csv/` carry made-up addresses, so
no code can reach those people, and the internal and other samples name clients (100234, 100877) that must exist first.

**Run the Salesforce sync** in InsureDirectory, under **Tools › Salesforce sync** (needs the `sync` feature's
`run-sync`). Keep `DRY_RUN=true` for the first run: it logs the writes instead of making them. When the report looks
right, set `DRY_RUN=false` and recreate `backend`. The HTTP trigger, `/sync/salesforce`, then wants Entra's access token
with the `sync.run-sync` role.

### On Azure

`azure/deploy.sh` puts the backend and the sample member portal on Azure Container Apps, with Entra as the directory. For
occasional use that costs about $0 a month, because the apps stop when nobody uses them. What to prepare, and what
does not work that way (the nightly sync, the CSV folder, a lasting audit log): [docs/azure.md](docs/azure.md).

### On OpenLDAP

```sh
cp .env.example .env          # set passwords; SF_ENABLED=false until Salesforce values are in; DIRECTORY=ldap
podman compose up --build -d

# Smoke test, run inside the openldap container (it has ldap-utils)
set -a; . ./.env; set +a
podman cp openldap/smoke-test.sh sf-ldap-sync_openldap_1:/tmp/smoke-test.sh
podman exec -e SVC_SYNC_PASSWORD -e SVC_AUTH_PASSWORD -e SVC_DIRECTORY_PASSWORD \
  sf-ldap-sync_openldap_1 sh /tmp/smoke-test.sh

# InsureDirectory: http://localhost:8080/ (sign in as a user holding the "directory" feature)

# Load the sample people (needs LOAD_SAMPLES=true for the client IDs)
cp -r samples/csv/* inbox/
podman compose logs -f backend

# Salesforce: dry run first (DRY_RUN=true in .env logs writes instead of making them).
# The trigger needs an access token whose features claim holds sync: run-sync
# (grant acmeFeatureDN: cn=run-sync,cn=sync,ou=features,dc=acmeinsurance,dc=com).
TOKEN=$(curl -s -u demo-app:$OAUTH_DEMO_CLIENT_SECRET -d grant_type=password -d username=... \
  --data-urlencode password=... localhost:8080/oauth2/token | jq -r .access_token)
curl -X POST -H "Authorization: Bearer $TOKEN" localhost:8080/sync/salesforce   # run now, returns the report
curl -H "Authorization: Bearer $TOKEN" localhost:8080/sync/salesforce           # last report
```

### In both modes

Without a valid token the trigger answers 401, and without `run-sync` 403 (both with a `WWW-Authenticate: Bearer`
challenge).

`DRY_RUN` covers every write, including the CSV intake. With `SF_ENABLED=false` the Salesforce routes are not created at
all (`/sync/salesforce` answers 503 with a `disabled` status), so the app runs on CSV files alone.

**API documentation (OpenAPI).** The backend serves two documents:

| Document | URL | Generated from |
|---|---|---|
| Camel REST APIs: `/sync`, `/auth`, `/api` | http://localhost:8080/openapi (`/openapi.yaml` for YAML) | the REST DSL in `routes/*.camel.yaml` |
| Token service (OpenLDAP only): `/oauth2`, `/.well-known` | http://localhost:8080/q/openapi (`?format=json` for JSON) | annotations in `auth/web/` + `META-INF/openapi.yaml` |

- Camel builds the first one at runtime (`camel-quarkus-openapi-java`), so it always matches the routes. The sync
  operations are always listed; with `SF_ENABLED=false` they answer 503 `{"status": "disabled: ..."}`. Title and
  description are in `routes/common.camel.yaml`. `BACKEND_API_HOST` sets the server shown (default `localhost:8080`).
- Swagger UI is only in dev mode (`./gradlew quarkusDev`): with OpenLDAP this app is the production login service, and
  OAuth clients find its endpoints through the RFC 8414 metadata anyway.
- `OPENAPI_ENABLED=false` stops serving `/q/openapi`. `/openapi` is always on.

**phpLDAPadmin** (OpenLDAP only; it cannot show Entra) runs at http://localhost:8090/ (localhost only). Sign in as `cn=admin,dc=acmeinsurance,dc=com` with
`LDAP_ADMIN_PASSWORD`, or as any other entry (svc-sync, a user), which gets that entry's ACL rights.
- **Passwords:** set them with the hash type left as `clear`. slapd then hashes them with Argon2 and
  applies the password policy. When the rootdn sets a password, slapd also sets `pwdReset`, so the user
  must change it at the next sign-in on the auth login page.
- **Synced entries:** entries with a `acmeSource` belong to a sync, and the next run overwrites hand edits
  to them. Hand-made entries, features, OAuth clients and `ou=clients` are safe to edit here.
- **Turning it off:** set `PHPLDAPADMIN_ENABLED=false`. nginx and php-fpm run beside slapd, which stays
  PID 1, so a web UI failure is logged and never stops the directory.

Add `-e LDAP_ADMIN_PASSWORD` to the smoke-test `podman exec` to include the OAuth client checks.

## InsureDirectory

A web app for maintaining the directory without knowing Entra or LDAP, at http://localhost:8080/. The screens are the
same on both, apart from the query builder and passwords. Pages:
- **People:** members, agents, internal users and other users.
- **Accounts:** agencies, agreements and books in three columns, plus clients. Clicking a row (marked with ›) lists
  what is under it in the next column; its **Details** link opens the entry itself.
- **Reference data:** underwriting companies, and features with their permissions. In Entra the features are read-only
  here: they are app roles, defined in `entra/tenant.json` and added by `entra/setup.sh`.
- **Query builder** (for developers): builds a query, runs it, shows code another application can run, and saves
  queries. Results and the code are two tabs; Results is shown first, and a run switches back to it (and scrolls it into
  view on a phone).
  - **On Entra** it starts from a question, such as who has a feature or which accounts a person may see, and writes
    Microsoft Graph code: the Graph SDK for Java, Java's HttpClient, or curl. It also names the permission your
    application needs ([docs/entra.md](docs/entra.md#step-4-the-query-builder)).
  - **On OpenLDAP** it builds a filter from conditions, and shows the search as an `ldapsearch` command, an LDAP URL and
    a Java class, with the UnboundID LDAP SDK (paged, so it returns more than the server's page limit) or with plain
    JNDI (no dependency). The Java reads the connection from `LDAP_URL`, `LDAP_BIND_DN` and `LDAP_BIND_PASSWORD`.
- **Salesforce sync** (for people with `run-sync`): starts a run in the background and shows its report.
- **Move to Entra** (for people with `edit-entries`): lists what would stop the people in OpenLDAP from signing in once
  they are copied. It writes nothing.
- **Audit log:** who changed what through the app. Filter by free-text search, by who (pick a person from the
  directory, or type a user name, which also finds people since deleted), by action, and by a From/To date and time
  range (To includes its whole minute; quick ranges for today, 7 and 30 days). **Export CSV** downloads the rows on
  screen (at most the newest 1000), with the time in UTC and local time; fields that a spreadsheet would run as a
  formula are prefixed with `'`. The API is `GET /api/audit?q=&actor=&action=&from=&to=&limit=` (from inclusive, to
  exclusive, ISO-8601 instants).

Forms are built from the field list of each kind of entry (`backend/.../directory/model/Kinds.java`). Links to other
entries (account and feature grants, an agreement's underwriting company) are picked by name, not typed. For
features, **Browse features…** also lists every feature with its permissions and descriptions, with a filter: tick the
ones to grant and press Apply, then Save changes. A ticked feature covers its permissions, so their separate grants go.

**Sign-in on Entra.** Users sign in on Entra's page with a one-time code sent to their email address. The API is the
confidential client insure-directory (OpenID Connect code flow + PKCE); it redeems the code at Entra, verifies Entra's
access token and reads the permissions from its `roles`. Signing out also signs out of Entra. Diagram:
[docs/sequence/entra-sign-in.md](docs/sequence/entra-sign-in.md).

**Sign-in on OpenLDAP.** Users sign in on the token service's login page (same origin, `/oauth2/authorize`). The API is
the OAuth client `insure-directory` (code + PKCE); it redeems the code and refreshes in-process, with the same checks as
`/oauth2/token`.

In both, the tokens stay on the server and the browser gets only an HttpOnly session cookie. Access needs the
`directory` feature, or some of its permissions:

| Permission | Allows |
|---|---|
| `view-entries` | Using the app at all: browse and search |
| `edit-entries` | Create, change and delete entries; lock, unlock and, on OpenLDAP, reset passwords |
| `run-queries` | The query builder |

Grant it like any other feature, in the person's **Features** field. In Entra that assigns the app roles
`directory.view-entries`, `directory.edit-entries` and `directory.run-queries`; in OpenLDAP it adds
`acmeFeatureDN: cn=directory,ou=features,dc=acmeinsurance,dc=com`.

**What can be changed.** The app writes as acme-directory-backend (Entra) or `cn=svc-directory` (OpenLDAP) and follows
the same ownership rule as the syncs:
- Hand-made entries can be changed and deleted.
- On entries owned by Salesforce or the CSV feeds, only what the sync leaves alone can be changed: an agent's feature
  grants, and an agreement's underwriting company. With `SF_MANAGES_UNDERWRITING_COMPANY=true`, an agreement's company
  is read-only too.
- Any person can be locked, and unlocked except when deactivated by their source. In Entra a lock disables the account.
- On OpenLDAP, any person can be given a temporary password, which they must change at the next sign-in. In Entra there
  are no passwords to reset, so the button is not shown; changing a person's **Email** changes the address they sign in
  with.
- Underwriting companies are maintained here; the sync only reads them. Deleting one clears it from its agreements in
  OpenLDAP (refint). **In Entra nothing clears it**: the agreements keep the deleted company's ID, so pick another
  company on them first.

The audit log and saved queries are in SQLite (`DIRECTORY_DB`, a volume at `/data` in the container). The log records
attribute names, never values.

**Setup.** On Entra, `entra/setup.sh` creates everything it needs, with the redirect URIs listed in `entra/tenant.json`. On
OpenLDAP, set `SVC_DIRECTORY_PASSWORD` and `DIRECTORY_CLIENT_SECRET` (32+ characters) in `.env` before the first start;
openldap then creates svc-directory, the feature and the OAuth client. An existing server takes
`openldap/migrations/2026-11-21-add-insure-directory.sh` (see below). The app is reached at `AUTH_ISSUER`
(`DIRECTORY_PUBLIC_URL` overrides it); add `{url}/auth/callback` to the client's `acmeRedirectUri` when it changes.

**Development.**
```sh
# The settings come from the environment: DIRECTORY and the ENTRA_* values, or LDAP_URL, the SVC_* passwords and
# DIRECTORY_CLIENT_SECRET.
cd backend && ./gradlew quarkusDev             # :8083
cd frontend && npm install && npm start        # Angular on :4200, proxies /api, /auth, /oauth2 and /.well-known to :8083
```
`http://localhost:4200/auth/callback` is a registered redirect URI, so sign-in works in development too.

## Salesforce setup

1. Create a connected app (or external client app) with **Enable Client Credentials Flow**. Set its **Run As** user to an integration user.
2. That user needs read access to Account (including RecordType) and User. It also needs AccountContactRelation if you use the entitlement query.
3. Put the My Domain URL, consumer key and secret in `.env`.
4. Optional, for near-real-time updates:
   - Enable Change Data Capture for Account and User (and AccountContactRelation).
   - Set `sync.cdc.enabled=true`.
   - Events only mark the sync as dirty. A run follows within `sync.cdc.debounce-ms`, so a burst of edits costs one run.

## Mapping assumptions to check

All of these are settings in `application.properties`, not code. Attribute names are the LDAP ones, which the code uses
for both directories; [docs/entra.md](docs/entra.md#how-the-ldif-content-maps-onto-entra) has their names in Entra.

- **Levels:** agencies, agreements and books are Account record types named `Agency`, `Agreement` and `Book`, linked by `ParentId`.
- **cn:** the business identifier (AG0042, AGR-0042-01, BK-000311) is in `AccountNumber`. Point `sync.accounts.cn-field` at the real field. A record with an empty value falls back to its Salesforce ID, with a warning.
- **Which users:** every Salesforce User is a broker or agent. Exclude admin and integration users in `sync.agents.soql`, for example by Profile.
- **Agent's agency:** agents are partner (Experience Cloud) users, so the agency is `Contact.AccountId`. If agents are standard users, point `sync.agents.agency-field` at the User field that holds the agency.
- **Agreement and book grants:** these come from `AccountContactRelation` if that feature is on (commented out by default). If Acme Insurance keeps them in a custom junction object, change `entitlement-soql` and its two field names.
- **Login name:** `uid` is the Salesforce Username. `FederationIdentifier` is an alternative.
- **Mailing address:** the User's `Street`, `City`, `State` and `PostalCode` become `street` (and
  `acmeAddressLine2`), `l`, `st` and `postalCode`. A Street of two or more lines is split: the first line goes to
  `street`, the rest to `acmeAddressLine2`. A nine-digit ZIP code gains its hyphen; any other ZIP that is not
  12345 or 12345-6789 is a warning, and the directory keeps the ZIP it has. With State and Country picklists on,
  map `st` to `StateCode` instead.
- **Underwriting company:** off by default. To have the sync set it, point
  `sync.accounts.underwriting-company-field` at the agreement field holding the company's name, for example
  `Underwriting_Company__r.Name`, and add that field to `sync.accounts.soql`. The name must match the `cn` of a
  company in the directory (case does not matter).

## How it behaves

The rules are the same on both directories; only how they are stored differs:

| | Entra | OpenLDAP |
|---|---|---|
| Rename or move of an account | The group is renamed, or its membership moves to the new parent; grants are unaffected | modrdn; the `refint` overlay rewrites every agent's grants |
| Deleting an account | The group's memberships, and so the grants, go with it | `refint` drops the DN from users' grants |
| Deactivating a person | `accountEnabled: false` plus `acmeDeactivated` | `pwdAccountLockedTime=000001010000Z` plus `acmeDeactivated` |
| Refusing bad values | The backend's own checks | The constraint overlay, and the backend's checks |

- **Ownership.**
  - Every entry the sync writes carries `acmeSource`: `salesforce`, or `csv` for all three CSV feeds. The
    older `csv-internal`, `csv-members` and `csv-other` values still count as `csv`, and are rewritten on the
    next update.
  - A source only changes entries it owns.
  - Entries made by hand have no `acmeSource`, or `acmeSource: manual`, and are never touched.
    `sync.safety.adopt-unowned=true` lets a source take over a matching hand-made entry.
- **Full comparison every run.** Each run reads everything and writes only the differences, so running it repeatedly is safe.
  - Renamed or re-parented accounts are moved, not deleted and recreated.
- **Removals.**
  - Accounts gone from Salesforce are deleted, children first, and the grants of them go too.
  - Agents no longer returned are **locked**, not deleted.
  - They unlock automatically if they come back.
- **Safety.**
  - A query that returns nothing never removes anything.
  - One run may remove at most `sync.safety.max-remove-percent` (10%) of a source's entries. If it would remove more, it stops and reports why.
- **Grants.**
  - The Salesforce sync manages only an agent's grants of agencies, agreements and books. Client grants are left alone.
  - CSV feeds own all grants on the entries they own.
- **Email addresses (Entra).** A person without one is created with a warning, and cannot sign in until they have one. An
  address somebody else signs in with fails that row or agent only.
- **Passwords are never written (OpenLDAP).** Agents get `pwdPolicySubentry=cn=agents` and internal users `cn=internal` when created. Members and other users use the default policy.
- **Password resets must change at next login (OpenLDAP, all three policies).** OpenLDAP 2.6 only sets `pwdReset` automatically when the person resetting has `manage` access, which the rootdn has and svc-sync deliberately does not, so svc-sync resets still have to meet the length, quality and history rules. Anything that resets passwords through svc-sync must also set `pwdReset: TRUE` in the same modify (or on add). Until the user changes their password, every operation except bind, WhoAmI and password change is refused.
- **Records that can't be placed are reported, not guessed at.** This covers a book under an agency, a missing parent, or two siblings with the same cn. Their existing entries are left in place.

## Signing in and access tokens on Entra

Entra issues the access tokens, for the API acme-insurance-api. Applications send people to Entra with the OpenID
Connect code flow and check the token against Entra's published keys;
[insure-ldap-sample](../insure-ldap-sample/README.md) is a worked example.

| | Entra | Token service (OpenLDAP) |
|---|---|---|
| Signing in | One-time code by email; no passwords | User name and password, under the password policy |
| User name | `uid` | `preferred_username` |
| User type | `user_type` | `user_type` |
| Features | `roles`: `["quoting.read-quotes", "tester"]` | `features`: `{"quoting": ["read-quotes"], "tester": []}` |
| Policies | `policies` | `policies`, for members and others only |
| Accounts | **Not in the token.** Ask Microsoft Graph for the person's direct memberships | `accounts` |
| Address | Separate claims: `street_address`, `address_line2`, `locality`, `region`, `postal_code` | One `address` object |
| Lifetime of an access token | [60 to 90 minutes](https://learn.microsoft.com/entra/identity-platform/configurable-token-lifetimes), Entra's default | 15 minutes |
| Registering an application | An app registration (`entra/tenant.json`, `clientApps`) | An `acmeOAuthClient` entry |

A changed grant or a lock reaches someone who is already signed in when the application next refreshes their token, so
within about 90 minutes on Entra. A locked person cannot sign in again from the moment they are locked.

**Read account grants from direct memberships only** (`memberOf`), then go down the tree. Transitive memberships and the
`groups` claim also name the accounts *above* a grant. The query builder writes this code; the reason is in
[docs/entra.md](docs/entra.md#step-4-the-query-builder).

## Token service (OpenLDAP only)

This section, and the one on applying add-ons, applies with `DIRECTORY=ldap`. The token service goes away with OpenLDAP.

An OAuth 2.0 authorization server, part of the backend (port 8080). It has no database: users, grants and
registered clients are all read from the directory, and tokens are stateless JWTs.

| Endpoint | |
|---|---|
| `GET /.well-known/oauth-authorization-server` | RFC 8414 metadata |
| `GET /oauth2/jwks` | public signing keys (RS256) |
| `GET/POST /oauth2/authorize` | login page; authorization code flow, PKCE (S256) required |
| `POST /oauth2/token` | `authorization_code`, `password`, `refresh_token` grants |

**Signing in.** The user is found by `uid` under `ou=people`, and the password is checked by binding as
the user, so OpenLDAP's password policy decides: lockout, expiry and reset all apply. A user whose password
was reset by an administrator (`pwdReset`) is shown a change-password form on the login page. The password
grant answers `invalid_grant` / `password change required` instead. Deactivated or permanently locked users
are refused before the bind.

**Access token** (`typ: at+jwt`, RFC 9068 shape). `sub` is the user's `entryUUID`, which survives a uid
rename. `aud` is `AUTH_AUDIENCE` (default `acmeinsurance`). It carries `preferred_username`, `name`,
`given_name`, `family_name`, `email`, `user_type` and `client_id`. Members and "other" users (`auth.claims.contact-for`)
also get the OpenID Connect `phone_number` (from `telephoneNumber`) and `address` claims, when the entry has them.
`address` holds `formatted`, `street_address` (`street` and `acmeAddressLine2`, one per line), `locality` (`l`),
`region` (`st`) and `postal_code`. The grant claims depend on the user type
(`auth.claims.*`, following `docs/LDAP_Schema_Definition.md`):

| User type | `features` | `accounts` | `policies` |
|---|---|---|---|
| agent | yes (occasional) | yes (primary) | no |
| internal | yes (primary) | yes (optional scope) | no |
| member | no | no | yes |
| other | yes | yes | yes |

```json
"features": { "quoting": ["read-quotes", "write-quotes"], "csr": [] },
"policies": ["POL-2024-98765"],
"accounts": {
  "agencies":   ["AG0042"],
  "agreements": ["AG0042/AGR-0042-01"],
  "books":      ["AG0042/AGR-0042-02/BK-000340"],
  "clients":    ["100234"],
  "underwriting_companies": { "AG0042/AGR-0042-01": "Big Insurance UW Co" }
}
```

Grants are listed as held, not expanded. Agreements and books are paths from the agency down, so a resource
server allows book `AG0042/AGR-0042-01/BK-000311` when the path equals a grant or starts with a grant
followed by `/`. A feature grant lists every permission under that feature; a feature with no permissions
(a plain role such as `csr`) appears with an empty list.

`accounts.underwriting_companies` maps each agreement the grants cover to the `cn` of its underwriting company.
That includes a held agreement, the agreement above a held book, and every agreement directly under a held
agency. Agreements without a company are left out. It is reference data, not a grant: the grant lists stay as
held. An agency with many agreements makes the token correspondingly larger.

**Refresh.** A refresh re-reads the user, so grant changes show up in the next access token. It is refused if
the user has since been deactivated or locked, has a pending reset, or changed their password after signing
in. It is also refused for a different client. Only confidential clients get refresh tokens; a public client
signs in again (authorization code) when its access token expires. Each refresh issues a new refresh token (`auth.tokens.refresh-ttl`,
8 hours), but never beyond `session-max` (24 hours) after the password was entered. Access tokens last
15 minutes. Tokens cannot be revoked individually; locking the user or resetting their password ends the
session at the next refresh.

**Features.** Create `cn=<feature>,ou=features` (`acmeFeature`) with `acmePermission` children. The user needs
`acmeFeatureAccess` (CSV internal and other users, and synced agents, get it automatically) and a `acmeFeatureDN`
naming either the feature (all of its permissions,
including ones added later) or one permission. As with accounts, the constraint overlay refuses a DN that is
not a feature or permission, and refint cleans up deletes and renames. Users cannot change their own grants.
The sync never touches `acmeFeatureDN`.

**Underwriting companies.** An agreement names its underwriting company in `acmeUnderwritingCompanyDN`
(single-valued, allowed only on `acmeAgreementAccount`). The possible values are `acmeUnderwritingCompany`
entries under `ou=underwritingCompanies`, maintained as the rootdn (or in phpLDAPadmin):

```ldif
dn: cn=Big Insurance UW Co,ou=underwritingCompanies,dc=acmeinsurance,dc=com
objectClass: acmeUnderwritingCompany
cn: Big Insurance UW Co
displayName: Big Insurance Underwriting Company
```

The constraint overlay refuses a value that is not one of these companies. Refint rewrites agreements when a
company is renamed and clears them when it is deleted. svc-sync and svc-auth can read the companies but not
change them. The Salesforce sync sets the value only when `sync.accounts.underwriting-company-field` is
configured. A company name it can't find is reported as an error, and the agreement keeps its value. Without
the field, values set by hand are kept.

**Registering a client** (as the rootdn). A `acmeOAuthClient` under `ou=oauth-clients,ou=services`, where `cn` is
the `client_id`:

- `acmeRedirectUri`: exact-match redirect URIs.
- `acmeGrantType`: `authorization_code`, `password` and/or `refresh_token`.
- A confidential client also has a `userPassword` (its secret, at least 32 characters, hashed by slapd) and
  `pwdPolicySubentry: cn=oauth-clients,ou=policies,...`, a policy with no lockout.
- A public client (browser or mobile app) has no secret, must use PKCE, and uses `authorization_code` only:
  it never gets a refresh token, even if `refresh_token` is listed.
- The password grant is only allowed for confidential clients.

```sh
curl -u demo-app:$OAUTH_DEMO_CLIENT_SECRET -d grant_type=password \
     -d username=sample.agent --data-urlencode password=... localhost:8080/oauth2/token
```

**Keys.** On first start a 3072-bit RSA key is generated into the `auth-keys` volume. To rotate:
1. Move the old key aside.
2. List its public key in `auth.signing.previous-public-key-files`.
3. Restart.
Tokens signed with the old key verify until they expire.

**Limits.**
- Authorization codes and login pages are held in memory, so run one instance.
- There is no consent screen; every client is assumed to be a Acme Insurance app.
- There is no rate limiting beyond ppolicy lockout.
- It must sit behind HTTPS in production; set `AUTH_ISSUER` to the public URL.
- Browser apps on another origin need CORS (commented out in `application.properties`).

## CSV format (internal, members, other)

Put the file in `inbox/internal/`, `inbox/members/` or `inbox/other/`. The folder decides the user type.

- `uid` is required.
- Optional columns: `givenName sn cn mail telephoneNumber mobile title displayName employeeNumber departmentNumber active accounts policyNumbers features`.
- The mailing address: `addressLine1 addressLine2 city state zip` (or the attribute names `street acmeAddressLine2 l st
  postalCode`). Each takes one value, so `|` is not a separator there. `zip` takes 12345, 12345-6789 or 123456789
  (stored as 12345-6789); any other ZIP fails the row. A two-letter state is stored in capitals.
- A column that is present replaces the attribute; an empty cell removes it. A column that is absent is left alone.
- Separate multiple values with `|`.
- `mail` is needed to sign in with Entra, and must be the person's own.
- `accounts` takes `client:100234`, `sf:<Salesforce account ID>`, or the account's own ID: its group's object ID in Entra,
  its full DN in OpenLDAP.
- `features` takes `claims` (a feature, with all its permissions), `claims/view-claims` (one permission) or, in OpenLDAP,
  a full DN. A feature that does not exist fails the row.
- Which grants each feed accepts:
  - internal: `features` and `accounts`
  - members: `policyNumbers` only
  - other: all three
  A row with a grant its user type cannot hold fails.
- `active=false` locks the entry. Rows are never deleted.
- Files with any failed row go to `.failed/` (good rows are still applied). Re-dropping a fixed file is safe.

## Applying the sync add-on to an existing server (OpenLDAP only)

If OpenLDAP is already running from the original LDIFs:

1. `ldapadd -Y EXTERNAL -H ldapi:/// -f openldap/ldif/02-acmeinsurance-sync-schema.ldif`
2. Add to the mdb database:
   - the `olcLimits` lines for `svc-sync`/`svc-auth`. Without them, OpenLDAP caps paged searches at 1000 entries and the sync would see only part of the tree.
   - the `acmeSource` index.
   - the people-side `acmeSalesforceId` unique URI.
3. Add `acmeSalesforceId,acmeSource,acmeDeactivated,pwdAccountLockedTime` to the ACL rule that gives `svc-sync` write access to entitlement attributes.

A server built before 2026-11-20 has the provisioning account as `cn=svc-idm`. Run
`openldap/migrations/2026-11-20-rename-svc-idm-to-svc-sync.sh` inside the container (instructions at its top).
It renames the entry, keeping its password, and rewrites the ACLs and limits. Then rename `SVC_IDM_PASSWORD`
to `SVC_SYNC_PASSWORD` in `.env`.

For the auth add-on, also:

1. `ldapadd -Y EXTERNAL -H ldapi:/// -f openldap/ldif/03-acmeinsurance-auth-schema.ldif`
2. Add `ou=features` and `ou=oauth-clients,ou=services`, and the `cn=oauth-clients` password policy, from `20-dit.ldif`.
3. On the mdb database:
   - add `acmeFeatureDN` to the refint attributes
   - add the `acmeFeatureDN` constraint
   - add the `acmeFeatureDN,entryUUID` index
   - add `acmeFeatureDN` to the entitlement-attribute ACL
   - add the `ou=features` ACL
   - add the client-secret ACL, which must come before the `userPassword` rule

See `10-config-db.ldif` for the exact values.

A server built before 2026-11-21 has no underwriting companies. Run
`openldap/migrations/2026-11-21-add-underwriting-companies.sh` inside the container (instructions at its top).
It adds the schema, the index, the refint and constraint settings, and `ou=underwritingCompanies`. It is safe to
run again. Then load your companies as the rootdn (or, once InsureDirectory is set up, in its Underwriting companies page).

For InsureDirectory, a server built before 2026-11-21 takes `openldap/migrations/2026-11-21-add-insure-directory.sh`,
run inside the rebuilt openldap container with `SVC_DIRECTORY_PASSWORD` (and `DIRECTORY_CLIENT_SECRET`) passed in
(instructions at its top). It adds `cn=svc-directory`, its limits and the ACLs from `10-config-db.ldif`, the
`directory` feature and the `insure-directory` client. It is safe to run again.

A server built before 2026-12-04 has no mailing address rules. Run
`openldap/migrations/2026-12-04-add-mailing-address.sh` inside the container (instructions at its top). It adds
`acmeAddressLine2` to the schema and `acmeUser`, and the constraints under `ou=people`: `postalCode` must be a ZIP
code (12345 or 12345-6789), and `street`, `l`, `st` and `postalCode` hold one value each. It is safe to run again.
Existing entries with a value the new rules refuse keep it until they are next changed.

The single backend container (2026-11-21) replaced the sync, auth and directory containers. A server set up before
then takes `openldap/migrations/2026-11-21-consolidate-backend.sh` (run inside the rebuilt openldap container with
`LDAP_ADMIN_PASSWORD`; instructions at its top). It registers `http://localhost:8080/auth/callback` on
`insure-directory` in place of the 8082 one, and adds the `sync` feature with `run-sync`. It is safe to run again.
Remove the old containers before `podman-compose up -d`: `podman rm -f sf-ldap-sync_sync_1 sf-ldap-sync_auth_1
sf-ldap-sync_directory_1`. The `auth-keys` and `directory-data` volumes carry over.

## Logging

Every request to the API paths (`/api`, `/auth`, `/oauth2`, `/.well-known`, `/sync`; not the Angular app's files
or `/q`) is logged at INFO as two lines, the request and its response, that share a **trace ID**. Quarkus REST (the
token service) and Camel REST (InsureDirectory, the sync trigger) are logged alike:

```
... INFO  [com.acm.com.log.HttpLog] (vert.x-eventloop-thread-1) [8b9e9571...] --> POST /oauth2/token client=203.0.113.7 (via 10.0.0.2) body=grant_type=password&username=log.runner&password=****
... INFO  [com.acm.aut.tok.TokenGrants] (executor-thread-1) [8b9e9571...] password grant: log.runner for client demo-app
... INFO  [com.acm.com.log.HttpLog] (executor-thread-1) [8b9e9571...] <-- 200 POST /oauth2/token 137 ms body={"access_token":"****","token_type":"Bearer","expires_in":900,"refresh_token":"****","refresh_expires_in":28800}
... INFO  [com.acm.com.log.HttpLog] (vert.x-eventloop-thread-1) [2abe1fb1...] <-- 401 POST /sync/salesforce 4 ms body={"error":"invalid_token","message":"an access token is required"} message=an access token is required
```

- **Trace ID.** 32 hex digits, new for each request unless the caller sends a valid W3C `traceparent` header
  (insure-ldap-sample sends its own request's ID that way). It is in the MDC for every line logged while the
  request is answered, the app's own lines included (the `[...]` in the text format), and in the `X-Trace-Id`
  response header.
- **Client.** The first address of `X-Forwarded-For` (or of an RFC 7239 `Forwarded` header) when a proxy sent one,
  with the connection's address beside it (`via`), since anyone who reaches the app directly can forge those
  headers; otherwise the connection's address. Values that are not IP addresses are ignored.
- **URL, body, message.** The path and query; text bodies (JSON, forms, text, XML, YAML), as the token service or
  the Camel route read them (the log never reads a body itself, so HTTP/2 clients work as before), cut to
  `HTTP_LOG_MAX_BODY_LENGTH` (4096) characters. Binary bodies (a PDF upload) and HTML pages are only described
  (`[binary application/pdf, 25 bytes]`). Error responses add the JSON `error_description` or `message`, or the
  status's reason.
- **Masking.** JSON fields, form fields and query parameters whose names contain password, secret, apikey,
  credential, privatekey or cookie, or end in token(s) (`access_token`, `refreshToken`, but not `token_type`), so
  `userPassword`, `temporaryPassword`, `client_secret`, `new_password` and the tokens; OAuth's `code` and
  `code_verifier`; JWTs anywhere; the credentials after `Bearer` or `Basic`. Booleans and numbers are kept
  (`passwordReset: true`). `http-log.masked-keys` adds names. Headers (cookies, Authorization) are never logged.
- **Format.** Text by default (Quarkus's format plus `[traceId]`); `LOG_JSON=true` switches every line, the app's,
  Camel's and Quarkus's own, to JSON with `traceId` and `clientIp` under `mdc` (and `httpStatus`, `durationMs` on
  response lines). It applies however the app is run: container, `java -jar`, `quarkusDev` or tests.
- `HTTP_LOG_ENABLED=false` stops the request and response lines; `http-log.paths` and `http-log.exclude-paths`
  choose the paths.

## What has been tested

**On Entra**, against the sample External ID tenant (2026-12-11 and 2026-12-12):
- InsureDirectory: signed in with an emailed code; agency, agreement, book, member and agent created, changed, linked,
  locked and unlocked.
- insure-ldap-sample: a member added in InsureDirectory signed in and saw their policies.
- Salesforce sync with made-up Salesforce records, and the CSV intake. **No real Salesforce org yet.**
- Query builder: every kind of generated code compiled and run.
- Move to Entra report: run on the directory's real content. None of its 11 people are ready: all have placeholder
  or local email addresses.

**Automated:** 216 backend tests, on an in-memory LDAP directory and on a fake Microsoft Graph, so no build needs a
tenant; 23 unit tests and 77 Playwright tests of the Angular app.

**On OpenLDAP**, and parts both share (counts are of the date given):

- **OpenLDAP config:** loaded into a real OpenLDAP 2.6.10.
- **Smoke test:** `smoke-test.sh` passes 39/39 (last run 2026-11-21, slapd 2.6.10 in the openldap image, on a server
  migrated with the 2026-11-21 scripts). The 7 underwriting checks need `LDAP_ADMIN_PASSWORD`, and the 6 svc-directory
  checks `SVC_DIRECTORY_PASSWORD`. It covers:
  - uniqueness
  - the existence constraints on account and feature grants
  - the `acmeUserType` value constraint
  - `refint` on subtree move and delete, for accounts and features
  - lock/unlock and password reset via ppolicy
  - the ACLs (users cannot change their own grants or user type)
  - OAuth clients: a confidential client binds, there is no lockout, svc-auth can tell confidential from public clients, and it cannot read secrets
  - underwriting companies: only companies are accepted, only agreements hold one, svc-auth can read them, and refint follows a company's rename and delete
  - svc-directory: maintains companies and resets passwords (with `pwdReset`), but cannot add OAuth clients or change service accounts; svc-sync cannot create companies
  - the `sync` feature's `run-sync` permission exists
- **Backend (2026-11-21):** `cd backend && ./gradlew build` (Gradle 9.9.1 wrapper, Groovy DSL, needs JDK 25) runs 104
  tests against one in-memory directory loaded with the real schema from `openldap/ldif` (ppolicy simulated): the
  sync's `core/` unit tests and its `PersonWriter`, `SalesforceSyncService` and `CsvIntakeService` integration tests;
  the token service (claims per user type, all grants, client authentication, reset and change password); InsureDirectory
  (entry rules, query validation, audit log filters, sign-in helpers, the HTTP surface without a session); and the sync trigger (401 without
  a token, 403 without `run-sync`). The image build runs them too, since its context is the repository root.
  The request log (2026-12-05, 14 tests): masked form, JSON and query secrets on both Quarkus REST and Camel REST,
  over HTTP/1.1 and HTTP/2,
  the trace ID on the app's own lines and in `X-Trace-Id`, a caller's `traceparent` kept, forwarded addresses,
  binary bodies described, the Angular app and `/q` left out; `LOG_JSON=true` was checked on the built jar.
  `cd frontend && npx ng test` runs the filter and Java code builder tests. The container was run against the live stack: sign-in
  through `/oauth2/authorize`, CRUD, the ownership and CSRF refusals, the query builder, the audit log, and the sync
  trigger with and without the permission, checked with a script and in headless Chrome.
- **Frontend in the browser (Playwright, 2026-12-01):** two suites in `frontend/e2e/`.
  - `npm run e2e` (no backend needed): the production build in Chromium with the API mocked in the browser
    by a stateful fake (`e2e/support/mock-api.ts`, kinds mirrored from `Kinds.java`). Covers navigation and
    permissions, the sign-in redirect on 401 and sign-out, lists and search, creating, editing (only changed attributes
    are sent), deleting, lock/unlock/reset, the ownership locks on Salesforce/CSV entries, the DN pickers, the account
    tree, the query builder (filters, ldapsearch, URL, the Results/Java tabs with keyboard use, run, saved
    queries) and the audit log (filters, the who lookup, CSV export); plus a phone project (menu, no sideways scrolling, results scrolled into view, the
    agency tree scrolling to the column a click filled). CI runs it in `.github/workflows/frontend.yml`.
  - `npm run e2e:live` (5 tests, needs the compose stack on `DIRECTORY=ldap`): creates a throwaway `uid=e2e.tester` as the rootdn (with
    `pwdReset`, so the forced password change is exercised), signs in through the real login page, checks that a CSV
    person is read-only, creates/edits/deletes a client and finds it in the audit log (filtered by who, action and time, and exported), runs a query, signs out, and
    deletes the user. Run it only against a development stack. Reads `LDAP_ADMIN_PASSWORD` from the environment or `.env`.
  - The first run of the mocked suite found a bug, now fixed: typing in a list's search box re-ran the page's effect,
    which cleared the box.
- **Token service against real slapd (2026-11-19):** the real ppolicy controls (reset forces a change, a too-short
  new password is rejected), the claims for `sample.agent`, and a ppolicy lockout blocking both sign-in and refresh. On
  2026-11-21 a live password-grant token for an agent holding an agency listed the company of that agency's agreement.
- **Paged searches:** with the limits above, paging returns more than 1000 entries.
- **App startup:** with `SF_ENABLED=false` the backend runs the sync on CSV intake alone (the 4 sample people load). With `SF_ENABLED=true` and no credentials it also starts and serves `/sync/salesforce` (a sync run without credentials has not been tried). The LDAP pools are opened on first use, so it also starts while OpenLDAP is down.
- **OpenAPI:** `/openapi` lists the sync, sign-in and InsureDirectory operations whatever `SF_ENABLED` is (2026-11-20: `SF_ENABLED=true` returns the report, `false` returns 503 JSON). `/q/openapi` lists the token service; `OPENAPI_ENABLED=false` turns it off.
- **To confirm against a real org:**
  - `queryMore` paging takes the `nextRecordsUrl` from the message body.
  - The CDC endpoint syntax `salesforce:subscribe:data/ChangeEvents` is right for the Camel version in use.

## Next steps

- Finish the move to Entra ([docs/entra.md](docs/entra.md#plan-and-status)): copy the people and accounts that are in
  OpenLDAP, then retire OpenLDAP, phpLDAPadmin and the token service.
- Run the Salesforce sync against a real org, with `DRY_RUN=true` first.
- Replace the CSV feeds with real sources, such as the policy system for members (`camel-jt400` or `camel-sql` against IBM i).
- Only if OpenLDAP is kept after all: replace the placeholder OID arc `1.3.6.1.4.1.99999` with Acme Insurance's IANA
  Private Enterprise Number, and turn on TLS (`ldaps://` is supported by the backend; the server needs certificates).

## License

Licensed under the [Apache License, Version 2.0](LICENSE). The openldap image installs phpLDAPadmin from Ubuntu's
packages at build time; it is GPL-licensed and is not part of this repository's source.
