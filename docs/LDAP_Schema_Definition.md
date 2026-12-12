# Directory Definition

## Overview

This document defines user roles, access permissions, and organizational hierarchy for the Acme Insurance insurance platform. It enables fine-grained access control across different user types and organizational levels, ensuring each user can access only the policies, agreements, and accounts appropriate to their role.

**Where it is stored.** The directory is Microsoft Entra ID. It replaces OpenLDAP, for which this document was first written (hence its file name); OpenLDAP stays until the move is finished. The user types, roles and rules below are the same in both. Names such as `acmeUserType` are the attribute names the code uses for both directories; [Storage in Microsoft Entra ID](#storage-in-microsoft-entra-id) says what each becomes in Entra, and [Storage in OpenLDAP](#storage-in-openldap) describes the LDAP schema.

---

## Table of Contents

**For Business Audiences:** Start with [User Types](#user-types), [Organizational Hierarchy](#organizational-hierarchy), and [Common Scenarios](#common-scenarios-user-types--roles-in-action).

**For Technical Audiences:** Start with [User Types](#user-types) for context, then see [Storage in Microsoft Entra ID](#storage-in-microsoft-entra-id), [Quick Reference](#quick-reference-access-pattern-by-role), and [Data Synchronization](#data-synchronization).

**For Everyone:** [Roles](#roles) and [Glossary](#glossary) provide reference material.

- [User Types](#user-types) — Four user classifications and their access patterns
  - [Member](#member)
  - [Agent](#agent)
  - [Internal](#internal)
  - [Other](#other)
- [Roles](#roles) — Features and capabilities tied to users
  - [Role vs. User Type](#role-vs-user-type)
  - [Common Roles](#common-roles)
  - [Technical Implementation](#technical-implementation)
- [Organizational Hierarchy](#organizational-hierarchy) — Account structure (agencies, agreements, books)
- [Policies](#policies) — How policies link users to coverage
- [Storage in Microsoft Entra ID](#storage-in-microsoft-entra-id) — Users, groups, app roles, tokens, access rules
- [Storage in OpenLDAP](#storage-in-openldap) — The former directory: object classes, attributes, OAuth clients, access rules
- [Quick Reference](#quick-reference-access-pattern-by-role) — At-a-glance access patterns
- [Data Synchronization](#data-synchronization) — How data flows into the directory
- [Security & Compliance](#security--compliance) — Design principles
- [Common Scenarios](#common-scenarios-user-types--roles-in-action) — Real-world examples
- [Summary Table](#summary-table-when-the-directory-is-read-vs-modified) — Directory operations matrix
- [Glossary](#glossary) — Term definitions

---

## User Types

The system supports four distinct user types, each with different access patterns and use cases. User type determines **who can access what**, while role (see [Roles](#roles) section) determines **what they can do with it**.

### Member

**Who They Are:** Policyholders and insureds—end customers who have purchased insurance from Acme Insurance.

**Business Context:**
- Policy owners or named insureds on policies
- Access primarily for self-service needs: view policies, download documents, file claims, update contact information
- Never have administrative privileges

**Technical Profile:**
- **User Type Identifier:** `acmeUserType=member`
- **Access Grants:** `acmePolicyNumber` (one value per policy)
- **Source:** Typically CSV import or manual provisioning; never from Salesforce
- **External Only:** No internal network access

**Permissions:**
- Read-only access to policies in their portfolio (direct or as named insured)
- Specific grants limited by policy number; no account hierarchy visibility
- Cannot access books, agreements, or agencies
- Cannot access other members' policies

**Example:** Jane Doe holds policy #POL-2024-98765 with Acme Insurance; she logs in to view coverage details, download her declarations page, and report a claim.

---

### Agent

**Who They Are:** Licensed insurance professionals (brokers, agents, adjusters) who represent Acme Insurance's business partners.

**Business Context:**
- Sell and service policies on behalf of an agency
- Manage multiple "books of business" (portfolios of policies)
- Access needed for quoting, issuing, servicing, and reporting
- May work for a brokerage, MGA, or directly represent Acme Insurance

**Technical Profile:**
- **User Type Identifier:** `acmeUserType=agent`
- **Access Grants:** `acmeAccountDN` (agencies, agreements, and books; in Entra, membership of their groups)
- **Source:** Salesforce sync (via Salesforce User records); can be supplemented manually
- **External Only:** Remote/field access; no internal network requirement

**Permissions:**
- Access to 1 or more books of business across agreements and agencies
- View related agreements and agencies (hierarchical scope)
- Create and manage policies within their books
- Quote policies using book data
- Assign third-party services (e.g., Lexis Nexis) at the book level
- Customize reporting scoped to book, agreement, and/or agency
- Cannot access policies outside their granted books
- Cannot modify agency or agreement configuration

**Example:** Bob Smith works for Premier Insurance Brokerage. He's granted access to 3 books under "Commercial Auto" agreement within "Premier–West Region" agency. He can quote and issue auto policies from those books, but cannot touch his colleague's Commercial Property books.

---

### Internal

**Who They Are:** Acme Insurance employees or authorized contractors performing administrative, operational, or analytical work.

**Business Context:**
- May work in customer service, claims, underwriting, compliance, finance, or operations
- Access determined by job function and responsibility
- May need access to company-wide systems, regional data, or specific accounts
- Sign in with a one-time code sent to their email address, like everyone else in Entra

**Technical Profile:**
- **User Type Identifier:** `acmeUserType=internal`
- **Access Grants:** `acmeFeatureDN` (primary: features and permissions; in Entra, app roles); optionally `acmeAccountDN` (secondary scoping)
- **Source:** Manual provisioning or CSV import; never from Salesforce
- **Network Scope:** Internal corporate network (may also access externally via VPN/secure link)

**Permissions:**
- Access determined primarily by feature-based RBAC grants (e.g., "CSR," "Underwriter," "Finance Manager")
- Features can include optional account scoping: e.g., "CSR for West Region" = `acmeFeatureDN` (CSR role) + `acmeAccountDN` (West Region agency)
- Broad data access within feature scope; no policy-level restrictions
- Can perform administrative tasks (modify accounts, adjust grants, generate reports)
- Exact capabilities depend on feature/role; applications enforce feature-level permissions

**Example:** Alice works in Claims. She's granted the "Claims Adjuster" feature, which allows her to review all claims, request information, and approve/deny. She's also scoped to agencies in her region, limiting claim visibility to that geography.

---

### Other

**Who They Are:** Provisional, temporary, or special-purpose users whose role isn't yet determined or doesn't fit standard categories.

**Business Context:**
- Temporary contractors, consultants, or vendors
- Users in onboarding flow awaiting proper classification
- Pilot/sandbox participants testing new functionality
- Ad-hoc users with time-limited access

**Technical Profile:**
- **User Type Identifier:** `acmeUserType=other`
- **Access Grants:** Flexible; determined case-by-case during onboarding
- **Source:** Manual provisioning; can migrate from CSV
- **Network Scope:** Determined per user

**Permissions:**
- None by default; all access is explicit and assigned during provisioning
- May receive feature grants (like Internal users), account grants (like Agents), or policy grants (like Members)
- Typically time-limited or project-specific
- Easily deactivated without data loss

**Example:** Chris is a third-party auditor hired to review claims processes. He's granted read-only access to the "Auditor" feature for 90 days, scoped to a specific agency. When the audit completes, his access is deactivated.

---

## Roles

**Definition:** Roles are collections of application capabilities grouped under a feature or permission. They define **what a user can do** (the actions they can perform), independent of **what they can access** (which is determined by user type and grants).

### Role vs. User Type

| Aspect | User Type | Role |
|---|---|---|
| **Determines** | Access scope (who can see what) | Capabilities (what can be done) |
| **Stored in Entra** | `acmeUserType` extension on the user | App role assignments |
| **Stored in OpenLDAP** | `acmeUserType` attribute | `acmeFeatureDN` attribute (feature grants) |
| **Example** | `member`, `agent`, `internal`, `other` | `csr`, `underwriter`, `claims-adjuster`, `auditor` |
| **Hierarchy** | Mutually exclusive (one per user) | Multi-valued (user can hold multiple roles) |
| **Managed By** | Provisioning flow (sync, CSV, manual) | Application configuration or manual grant |

### Common Roles

The following are typical roles for Acme Insurance systems. Applications define exactly which roles they support and what permissions each provides. In Entra a role is an app role of acme-insurance-api, so a new one is added to `entra/tenant.json` first; the roles below are examples and are not all defined there:

#### Customer Service Representative (CSR)

**Who:** Acme Insurance customer service team members

**Capabilities (examples):**
- Look up customer and policy information
- Create new policies on behalf of members
- Update policy details and contact information
- Process policy cancellations
- Handle basic inquiries and documentation requests
- Run standard reports scoped to assigned region/agency

**Access Scoping:** Often scoped to specific agencies or regions

**Example:** app role `csr`; member of the group of the `west-region` agency (optional scope).

---

#### Underwriter

**Who:** Acme Insurance underwriting team

**Capabilities (examples):**
- Review policy applications
- Request additional information from agents/members
- Approve or decline policy issuance
- Set terms, conditions, and premium
- Access underwriting rules and rating tables

**Access Scoping:** May be scoped by product line (agreement) or region

**Example:** app role `underwriter`; member of the group of the `commercial-auto` agreement in the `west-region` agency.

---

#### Claims Adjuster

**Who:** Claims team member

**Capabilities (examples):**
- Review claim submissions
- Coordinate with insureds, agents, and service vendors
- Approve claim payments
- Manage claim lifecycle (open, investigate, close)
- Generate claim reports and analytics

**Access Scoping:** Typically scoped by region or claim type

**Example:** app role `claims-adjuster`; member of the group of the `west-region` agency.

---

#### Compliance Officer

**Who:** Risk, compliance, or regulatory team

**Capabilities (examples):**
- Access all accounts and policies for audit
- Run compliance reports and generate audit trails
- Review user access and system logs
- Verify policy compliance with regulatory requirements

**Access Scoping:** Typically no account scoping (org-wide access)

**Example:** app role `compliance-officer`; no account grants.

---

#### Finance Manager

**Who:** Finance, accounting, or revenue team

**Capabilities (examples):**
- Access billing and commission data
- Run financial reports and analytics
- Review transaction history
- Export data for accounting systems
- Modify payment terms (varies by org policy)

**Access Scoping:** May be scoped by agency or business unit

**Example:** app role `finance-manager`; member of the group of the `partner-agencies` agency (optional).

---

### How Roles Interact with User Types

**Internal Users + Roles:**
- Roles define what an internal employee can do
- Roles are stored as app role assignments (`acmeFeatureDN` grants in OpenLDAP)
- Example: Internal user Jane has role "CSR" → can perform CSR actions in the application

**Agent Users + Roles:**
- Agents rarely hold explicit "role" grants; their access is scoped by their account grants (which books they access)
- Agents implicitly have an "agent" capability set (quote, issue, service policies)
- Special agents (e.g., underwriters, compliance agents) may hold additional feature grants

**Member Users + Roles:**
- Members do not hold roles; they have policy grants (`acmePolicyNumber`)
- Member capabilities are static: view policy, update contact info, file claim (no RBAC variation)

**Other Users + Roles:**
- Determined on case-by-case basis during onboarding
- May be provisioned with any combination of roles and access grants

### Technical Implementation

**Storage:** features are app roles of the app registration acme-insurance-api, and a grant is an assignment of that role to a user. The role's value is `feature.permission`, or the feature alone when it has no permissions (`tester`).

**Application Enforcement:**
- Entra puts a person's roles in the `roles` claim of the access token; the application verifies the token and reads the claim
- The application checks the role for each operation. Example: when Jane clicks "Approve Policy," the app checks that `roles` contains `underwriting.approve-policies`
- Account grants are not in Entra's tokens. An application that scopes by account asks Microsoft Graph for the person's **direct** group memberships, then for the accounts below them

**No Automatic Enforcement in the Directory:**
- The directory stores grants; applications check them and deny unauthorized actions
- A new app role needs `entra/tenant.json` and a run of `entra/setup.sh`, and the applications that use it

---

## Organizational Hierarchy

Acme Insurance's business structure maps to an account hierarchy, mirroring how the company organizes insurance products:

```
Agency (Broker/MGA)
  ├── Agreement (Contract/Product Line) ··· underwriting company
  │   ├── Book (Subset of policies)
  │   └── Book
  └── Agreement
      ├── Book
      └── Book
```

### Agency

A broker or managing general agent (MGA) representing the top level of the organizational structure. Agencies are synced from Salesforce Account records (Account record type).

### Agreement

A contract or product line within an agency (e.g., "Commercial Auto," "Workers Compensation"). One agency typically has multiple agreements. Agreements are synced from Salesforce Account records (Agreement record type) and are linked to agencies via `ParentId`.

Each agreement may name its **underwriting company** in `acmeUnderwritingCompanyDN`
(single-valued, agreements only). The companies, such as Big Insurance UW Co, are entries of their
own, maintained by hand in InsureDirectory; the backend accepts only one that exists. The
Salesforce sync sets an agreement's company when `sync.accounts.underwriting-company-field` is
configured, and otherwise leaves it alone.

- **In Entra** a company is a security group, and the agreement's group holds its ID. The company is not in the
  token. Nothing clears the ID when a company is deleted, so pick another company on its agreements first.
- **In OpenLDAP** a company is an `acmeUnderwritingCompany` entry under `ou=underwritingCompanies`. The constraint
  overlay accepts only those, and refint follows a rename or delete. The token service's tokens carry the companies in
  `accounts.underwriting_companies`, a map from agreement path to company `cn`, covering held agreements, the
  agreement above a held book, and the agreements directly under a held agency.

### Book

A portfolio of policies within an agreement (e.g., "2024 Commercial Auto - Northeast Region"). Each agreement contains one or more books; books are where actual policy data lives and agents have direct access. Books are synced from Salesforce Account records (Book record type) and are linked to agreements via `ParentId`.

### Client

A client account represents an internal business entity or partner organization managed outside the Salesforce hierarchy (e.g., third-party administrators, affiliate partners, or carrier entities). Clients are not part of the agency > agreement > book tree. They are created by hand in InsureDirectory, not from Salesforce.

---

## Policies

**Business Purpose:** Policies are insurance contracts linking insureds (members) to specific coverage under a book. Each policy tracks:

- The **insured** (member/policyholder) who owns the coverage
- The **issuing agent** who sold or manages the policy
- The **quoting agent** who originated the policy application

**Access Rules:**

- **Members** can view their own policies within their portfolio
- **Agents** can view and manage policies in books they're granted access to
- **Internal users** can access any policy based on their feature-level grants (e.g., "CSR," "Claims Adjuster," "Underwriter")
- **Other users** receive case-by-case grants during onboarding

---

## Features and Permissions

**Definition:** Features are application capabilities grouped hierarchically. Features organize permissions, and both can be granted to users.

### Feature Hierarchy

```
features
├── quoting
│   ├── read-quotes
│   └── write-quotes
├── claims
│   ├── view-claims
│   ├── adjust-claims
│   └── approve-claims
└── underwriting
    ├── review-applications
    └── approve-policies
```

In Entra each permission is one app role, named `feature.permission` (`quoting.read-quotes`).

**Granting:** A user can be given:
1. A **feature** (`quoting`) → all permissions under it. In Entra this assigns all its roles, so a permission added to the feature later has to be granted again; in OpenLDAP it is included by itself.
2. A **permission** (`quoting/read-quotes`) → just that permission

**Enforcement:** Applications read the grants from the access token (`roles` from Entra, `features` from the token service). The directory stores grants; the application enforces capabilities.

---

## Storage in Microsoft Entra ID

Everyone and everything is in one External ID tenant. `entra/tenant.json` defines the app registrations, app roles and extensions, and `entra/setup.sh` creates them. The attribute-by-attribute mapping is in [entra.md](entra.md#how-the-ldif-content-maps-onto-entra).

| This document | In Entra | Identified by |
|---|---|---|
| A person | A user; the user type is the `acmeUserType` extension | `uid` extension; signs in with their email address |
| An agency, agreement, book or client | A security group; `acmeAccountLevel` says which | The `cn` extension (account number), unique under its parent |
| The account tree | An agreement's group is a member of its agency's, a book's of its agreement's | |
| An account grant (`acmeAccountDN`) | Direct membership of the account's group | |
| A policy grant (`acmePolicyNumber`) | A user extension with several values | |
| A feature or permission | An app role of acme-insurance-api | `feature.permission` |
| A feature grant (`acmeFeatureDN`) | An app role assignment | |
| An underwriting company | A security group; the agreement's group holds its ID | The `cn` extension |
| An application people sign in to | An app registration | Its client ID |

**What an application receives.** Entra's access token carries `uid`, `user_type`, `name`, `email`, `roles`, `policies`, `phone_number` and the mailing address. It does **not** carry account grants: ask Microsoft Graph. Applications must verify the token before believing it.

**Signing in.** A one-time code sent to the person's own email address; there are no passwords. Two people cannot share an address, and a person without one cannot sign in. Only people in the tenant can sign in: sign-up is off.

**Access rules.**
- A lock or deactivation sets `accountEnabled: false`; the syncs also set `acmeDeactivated`, and only the source can undo that. The person cannot sign in again from that moment. An application they are already signed in to finds out when it next refreshes its token, within about 90 minutes.
- Deactivated people stay in the directory.
- Entra does not know our rules, so the backend checks them: allowed user types and grants, ZIP codes, existing accounts and features, ownership by source. Changes made in the Entra admin center bypass those checks and InsureDirectory's audit log.
- The sync and InsureDirectory write as the same app registration, acme-directory-backend, whose Graph permissions cover every user and group in the tenant. Its secret must be guarded accordingly.

---

## Storage in OpenLDAP

The former directory (`DIRECTORY=ldap`), under `dc=acmeinsurance,dc=com`. It goes away when the move to Entra is finished.

### Object Classes

| Object Class | Purpose | Extends |
|---|---|---|
| `acmeUser` | Base user class (auxiliary) | — |
| `acmeAccount` | Base for all account hierarchy items | `top` (structural) |
| `acmeAgencyAccount` | A broker or MGA | `acmeAccount` |
| `acmeAgreementAccount` | A contract or product line | `acmeAccount` |
| `acmeBookAccount` | A policy portfolio | `acmeAccount` |
| `acmeClientAccount` | A client (internally generated ID, outside agency tree) | `acmeAccount` |
| `acmeUnderwritingCompany` | An underwriting company; the possible values of an agreement's `acmeUnderwritingCompanyDN` | `top` (structural) |
| `acmeAccountAccess` | Auxiliary: access grants to accounts | — |
| `acmeMemberAccess` | Auxiliary: access grants to policies (members) | — |
| `acmeFeatureAccess` | Auxiliary: access grants to features (employees) | — |
| `acmeSyncManaged` | Auxiliary: marks entries managed by sync automation | — |
| `acmeFeature` | A feature (application role); parent of permissions | `top` (structural) |
| `acmePermission` | A permission within a feature | `top` (structural) |
| `acmeOAuthClient` | An OAuth 2.0 application registration | `top` (structural) |

### Key Attributes

**User-Level Attributes:**
- `uid` – Unique identifier (e.g., username, email)
- `acmeUserType` – Enum: `internal`, `agent`, `member`, `other` (enforced by constraint overlay)
- `acmeSource` – Origin of record: `salesforce`, `csv`, `manual`
- `acmeDeactivated` – Generalized time value when user is locked or archived
- `acmeAccountDN` – DNs of accounts (agencies, agreements, books) the user can access
- `acmeFeatureDN` – DNs of features or permissions the user is granted (RBAC)
- `acmePolicyNumber` – Policy numbers a member or other user holds
- `pwdAccountLockedTime` – Set when account is locked by password policy
- `telephoneNumber` – Phone (the token's `phone_number` claim for members and other users)
- Mailing address, one value each: `street` (line 1), `acmeAddressLine2` (line 2), `l` (city), `st` (state,
  two-letter code), `postalCode` (ZIP code, `12345` or `12345-6789`, enforced by the constraint overlay under
  `ou=people`). The token's OpenID Connect `address` claim carries it for members and other users. Only the
  mailing address is kept; other addresses (home, work) live in the systems that own them.

**Account-Level Attributes:**
- `cn` – Common name, typically derived from account number or business name
- `acmeSalesforceId` – ID of the corresponding Salesforce record (case-sensitive)
- `acmeSource` – Origin of record
- `displayName` – Human-readable name
- `description` – Account description
- `acmeUnderwritingCompanyDN` – Agreements only: DN of the underwriting company (single-valued)

**Feature & Permission Attributes:**
- `cn` – Feature or permission name (required)
- `displayName` – Human-readable display name
- `description` – Feature or permission description

**OAuth Client Attributes:**
- `cn` – Client ID (required)
- `userPassword` – Client secret (confidential clients only; hashed by slapd)
- `acmeRedirectUri` – Registered OAuth redirect URI (multi-valued, case-sensitive)
- `acmeGrantType` – OAuth grant type(s) the client may use:
  - `authorization_code` (browser/SPA with PKCE)
  - `password` (backend service)
  - `refresh_token` (refresh token grant)
- `displayName` – Application name
- `description` – Application description

### Access Control Rules

**Password & Authentication:**
- Passwords are never written by sync automation
- Resets must set `pwdReset: TRUE` in the same LDAP operation
- Password policy (`ppolicy`) remains authoritative; auth service only reads
- Locked users have `pwdAccountLockedTime=000001010000Z` plus an `acmeDeactivated` time

**Cascading Operations:**
- Accounts deleted children-first; referential integrity (`refint`) cleans up orphaned grants
- Deactivated users remain in directory (never deleted) for audit trails

### OAuth Clients

OAuth clients (browser apps, mobile apps, backend services) are registered under `ou=oauth-clients,ou=services,dc=acmeinsurance,dc=com`.

**Client Types:**

| Type | Characteristics | Grant Types | Secret |
|---|---|---|---|
| **Public Client** | Browser or mobile app; runs on untrusted device | `authorization_code` (with PKCE) | None |
| **Confidential Client** | Backend service; runs in trusted environment | `authorization_code`, `password`, `refresh_token` | `userPassword` (hashed as client secret) |

**Public Client Example:**
```
dn: cn=acmeinsurance-webapp,ou=oauth-clients,ou=services,dc=acmeinsurance,dc=com
objectClass: acmeOAuthClient
cn: acmeinsurance-webapp
acmeGrantType: authorization_code
acmeRedirectUri: https://app.acmeinsurance.com/auth/callback
acmeRedirectUri: https://app.acmeinsurance.com/auth/callback2
displayName: Acme Insurance Web Application
```

**Confidential Client Example:**
```
dn: cn=acmeinsurance-mobile-backend,ou=oauth-clients,ou=services,dc=acmeinsurance,dc=com
objectClass: acmeOAuthClient
cn: acmeinsurance-mobile-backend
acmeGrantType: authorization_code
acmeGrantType: refresh_token
acmeRedirectUri: https://backend.acmeinsurance.com/auth/callback
userPassword: {ARGON2}$argon2id$... (client secret, hashed by slapd)
displayName: Acme Insurance Mobile Backend
```

---

## Quick Reference: Access Pattern by Role

| User Type | Key Directory Attributes | Access Determined By | Management |
|---|---|---|---|
| **Member** | `acmeUserType=member`, `acmePolicyNumber` | Policy grants (`acmePolicyNumber` list) | Manual or CSV import |
| **Agent** | `acmeUserType=agent`, `acmeAccountDN` | Account grants (agencies, agreements, books) | Salesforce sync or manual |
| **Internal** | `acmeUserType=internal`, `acmeFeatureDN` | Feature grants (roles) + optional account scoping | Manual, CSV, or feature assignment |
| **Other** | `acmeUserType=other`, flexible | Case-by-case grants via features, accounts, or policies | Determined per user during onboarding |

---

## Data Synchronization

**Salesforce Sync:**
- Creates and updates the agency, agreement and book accounts from Salesforce Account records
- Creates or updates Agent users from Salesforce Users; sets their account grants from account relationships
- Marks everything it writes with `acmeSource=salesforce`
- **Does not:** touch client/feature grants, passwords, or hand-made entries

**CSV Import:**
- Loads Internal, Member, and Other users from drop folders (`inbox/{internal,members,other}`)
- Marks entries with `acmeSource=csv`
- Updates existing entries; creates new ones as needed

**Manual Operations:**
- Entries created outside sync/CSV have no `acmeSource` or have `acmeSource=manual`
- Protected from automation unless explicitly adopted
- Useful for testing, one-off grants, and administrative overrides

**Safety Guards:**
- Sync automation only modifies entries where `acmeSource` matches the sync source
- The Salesforce sync only manages grants of agencies, agreements and books (not client grants)
- Hand-made entries are protected unless `sync.safety.adopt-unowned=true`
- Empty syncs and over-removal are blocked by `SafetyGuard` (max `max-remove-percent` per run)

---

## Security & Compliance

- **Referential Integrity:** Deleting an account automatically removes all grants of it
- **Audit Trail:** Deactivated users remain in the directory; never deleted. InsureDirectory logs every change made in it
- **No Passwords (Entra):** People sign in with an emailed code, so there are no passwords to leak, reset or expire. Whoever can read a person's mailbox can sign in as them
- **Role Separation:** InsureDirectory's users need the `directory` feature. In Entra the backend has one identity, acme-directory-backend. In OpenLDAP each part has its own account: `svc-sync` (accounts, users, grants), `svc-auth` (read-only, plus password verification via user bind) and `svc-directory` (people, accounts, features, underwriting companies and password resets; never OAuth clients or service accounts)
- **Policy Enforcement:** The backend enforces source ownership and safety thresholds; OpenLDAP's ACLs also limit each account

---

## Common Scenarios: User Types + Roles in Action

This section shows how user types and roles work together in real-world situations.

### Scenario 1: Agent Quoting a Policy

**Actors & System Flow:**

1. **Agent Bob** (user type: `agent`, source: Salesforce)
   - Account grant: the Commercial Auto 2024 agreement of the Premier Brokers agency
   - No feature grants (Bob's access is fully scoped by his agency/agreement/book grants)

2. **Bob logs in** → Entra checks:
   - Is Bob's account enabled? ✓
   - Is the one-time code sent to his email address right? ✓
   - Entra issues his access token; the application reads Bob's account grants from Microsoft Graph

3. **Bob navigates to "Quote Policy"** → Application checks:
   - Does Bob have access to any books? (Yes, via the agreement) ✓
   - Which policies can Bob view? (Those in his granted books) ✓
   - Application loads policy templates, rates, and risk data for Bob's books

4. **Bob quotes and issues a policy** → System creates the policy:
   - Linked to Bob's book
   - Bob is recorded as the quoting/issuing agent

**Directory Changes:** None directly by Bob's action; the policy is created in the application, not the directory.

---

### Scenario 2: CSR Helping a Member

**Actors & System Flow:**

1. **Member Alice** (user type: `member`, source: CSV)
   - Policy grant: `POL-2024-11111`
   - No other grants

2. **CSR Manager Carol** (user type: `internal`, source: Manual provisioning)
   - Feature grant: `csr`
   - Account grant: the West Region agency (scope)

3. **Alice logs in** → her access token carries:
   - Her policy list (the `policies` claim)
   - Application loads only Alice's policies

4. **Alice calls customer service** → Carol logs in:
   - Her token's `roles` has the CSR feature; the application reads her West Region scope from Microsoft Graph
   - Application loads all policies from West Region agencies

5. **Carol looks up Alice's account**:
   - Application queries: "Is Alice's policy in West Region?" (Yes, via business logic)
   - Carol can now see Alice's policy and help process a claim request

6. **Carol updates Alice's contact info** → System records:
   - Update attributed to Carol's user ID and timestamp
   - Audit trail shows the change

**Directory Changes:** None for Alice or Carol (directory is read-only by apps); the policy or member record is updated in the application.

---

### Scenario 3: Underwriter Approving a Policy

**Actors & System Flow:**

1. **Underwriter Uma** (user type: `internal`, source: Manual provisioning)
   - Feature grant: `underwriter`
   - Account grant: the Commercial Auto agreement of the Premier Brokers agency

2. **Uma logs in** → the application learns from her token and Microsoft Graph:
   - Uma has "Underwriter" feature
   - Uma's scope: Commercial Auto agreement under Premier Brokers agency
   - Application loads policies in that scope awaiting underwriting

3. **Uma reviews a policy** quoted by Agent Bob:
   - Application checks: "Is Uma's 'underwriter' feature active?" (Yes) ✓
   - Application checks: "Is this policy in Uma's scoped agreement?" (Yes) ✓
   - Uma can review risk, set terms, approve, or request more information

4. **Uma approves the policy** → System records:
   - Approval timestamp and Uma's user ID
   - Policy status changes to "Issued"
   - Audit trail created

**Directory Changes:** None directly; the directory stores Uma's permissions, but the application makes the authorization decision.

---

### Scenario 4: Deactivating an Agent After Termination

**Actors & System Flow:**

1. **Agent Dave** (user type: `agent`, source: Salesforce)
   - Currently active with account grants for 3 books

2. **Dave is terminated** → HR notifies the sync system:
   - Salesforce User record for Dave is deactivated (IsActive = false)

3. **Sync automation runs** (Salesforce sync):
   - Reads Salesforce Users
   - Dave is not in the active user list
   - Sync finds Dave's user by its Salesforce ID
   - Sync disables the account (`accountEnabled: false`) and sets `acmeDeactivated` to the time
   - Dave's account grants remain (for audit trail)

4. **Dave attempts to log in** → Entra refuses: the account is disabled ✗
   - If he was signed in when the sync ran, his session ends when its token is next refreshed, within about 90 minutes

5. **Later, compliance audits account changes** → Audit system queries:
   - Agents with an `acmeDeactivated` time
   - Finds Dave, with the time he was deactivated
   - Confirms Dave is no longer active but his grants are preserved for historical reference

**Directory Changes:**
- Dave's user updated: disabled, with an `acmeDeactivated` time (in OpenLDAP: `pwdAccountLockedTime=000001010000Z`)
- Dave is **not deleted**; deactivation is reversible if needed

---

### Scenario 5: Onboarding a Contractor ("Other" User)

**Actors & System Flow:**

1. **Contractor Casey** is hired for a 3-month project:
   - System creates a new user with `acmeUserType=other`
   - No features or account grants yet

2. **HR specifies access needs**:
   - Casey needs to review and analyze claims data for one specific agency
   - Casey needs read-only (no approval/modification) capabilities

3. **A CSR adds Casey in InsureDirectory** (Other users › New):
   - User name and Casey's own email address
   - Feature grant: `claims/view-claims`
   - Account grant: the West Agency
   - `acmeSource=manual` (not synced; not automated)

4. **Casey logs in** with the code Entra emails:
   - The token's `roles` has `claims.view-claims`; the West Agency scope comes from Microsoft Graph
   - Application checks: Casey can read claims but cannot approve or modify them

5. **Project ends** → HR requests deactivation:
   - A CSR locks Casey in InsureDirectory
   - Casey cannot log in
   - After 90 days, Casey's entry can be deleted or archived per retention policy

**Directory Changes:**
- Casey's entry created with temporary source (`acmeSource=manual`)
- Casey is never touched by sync automation (source doesn't match)
- Deactivation is straightforward; no data corruption risk

---

## Summary Table: When the Directory is Read vs. Modified

| Event | User Type | Directory Read | Directory Modified | Source |
|---|---|---|---|---|
| User logs in | All | ✓ (Entra reads the user for the token) | — | Entra |
| Agent views books | Agent | ✓ (read account grants) | — | Application |
| CSR helps member | Internal + Member | ✓ (features from the token, account grants) | — | Application |
| Agent terminated | Agent | — | ✓ (disable, set `acmeDeactivated`) | Salesforce sync |
| New member added | Member | — | ✓ (create user with policy numbers) | CSV import or manual |
| Feature granted | Internal | — | ✓ (assign app roles) | Manual provisioning |
| Book created | — | — | ✓ (create the book's group in its agreement) | Salesforce sync |
| Policy approved | — | — | — (policy is in app DB, not the directory) | Application |

---

## Glossary

| Term | Definition | In Entra | In OpenLDAP |
|---|---|---|---|
| **User Type** | Classification determining access scope: member, agent, internal, or other | `acmeUserType` extension | `acmeUserType` |
| **Role** | Collection of capabilities/features; defines what a user can do | App role assignments | `acmeFeatureDN` |
| **Feature** | A named capability (e.g., "quoting"), with its permissions | App roles named `feature.permission` | Entry under `ou=features` |
| **Account Grant** | Permission to access a book, agreement, or agency | Membership of its group | `acmeAccountDN` |
| **Policy Grant** | Permission to view a specific policy | `acmePolicyNumber` extension | `acmePolicyNumber` |
| **Deactivated** | Person cannot log in; kept for audit | `accountEnabled: false` + `acmeDeactivated` | `pwdAccountLockedTime` + `acmeDeactivated` |
| **Synced Entry** | Managed by automation (Salesforce sync or CSV import) | `acmeSource` is `salesforce` or `csv` | The same, plus class `acmeSyncManaged` |
| **Manual Entry** | Created outside automation; not touched by sync | `acmeSource` is `manual` or unset | The same |
| **Source** | Origin of the entry: Salesforce, CSV or manual | `acmeSource` extension | `acmeSource` |
| **Book** | Portfolio of policies within an agreement; agents access books | Group, `acmeAccountLevel` book | `acmeBookAccount` |
| **Agreement** | Contract or product line within an agency | Group, `acmeAccountLevel` agreement | `acmeAgreementAccount` |
| **Agency** | Top-level account: broker or MGA | Group, `acmeAccountLevel` agency | `acmeAgencyAccount` |

---