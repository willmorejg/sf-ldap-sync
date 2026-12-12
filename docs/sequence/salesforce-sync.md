# Salesforce sync

How Salesforce Accounts and Users reach the directory. All of the logic is in
`SalesforceSyncService` (`backend/src/main/java/com/acmeinsurance/sync/salesforce/`).
The Camel routes in `backend/src/main/resources/routes/salesforce-sync.camel.yaml`
only decide when it runs. With `SF_ENABLED=false`, none of these routes is created, and
`/sync/salesforce` answers 503 with a `disabled` status.

The HTTP trigger is a Camel REST DSL endpoint, which forwards to a `direct:` route.
Camel generates its OpenAPI document from that definition and serves it at
`http://localhost:8080/openapi`. The trigger needs an access token with `run-sync`: from
Entra, with the `sync.run-sync` role, or on OpenLDAP from the token service, with
`sync: run-sync` in its `features` claim. `SyncGuard` checks it before anything else, on
both the enabled and the disabled routes.

The service plans and compares; a `SyncTarget` reads and writes the directory `DIRECTORY` picks:
`EntraSalesforceRun`, `EntraAccounts` and `EntraPeople` through Microsoft Graph, or `LdapSalesforceRun` and
`PersonWriter` on OpenLDAP. Each part below has a diagram for both.

InsureDirectory's **Salesforce sync** page starts the same run through `/api/sync/salesforce` (`SyncRuns`), with the
signed-in session and the same `run-sync` permission. It answers at once and the page polls until the run ends; the
audit log records who started it.

## Triggers

Every trigger calls the same `fullSync()`. It is a complete, idempotent comparison,
so running it more often is always safe. A lock means only one run happens at a
time, and a trigger that arrives during a run is skipped.

```mermaid
sequenceDiagram
    autonumber
    participant Q as Quartz (02:15 nightly)
    participant T as Startup timer (+15 s)
    participant Op as Operator
    participant SF as Salesforce CDC
    participant D as Debounce timer (2 min)
    participant G as SyncGuard
    participant S as SalesforceSyncService

    Q->>S: fullSync()
    T->>S: fullSync() (once, if run-on-startup)
    Op->>G: POST /sync/salesforce, Authorization: Bearer (REST DSL → direct:salesforce-sync-now)
    G->>G: verify the token (Entra: EntraTokens, OpenLDAP: TokenService): signature, iss, aud, exp, typ
    alt no token, or not valid
        G-->>Op: 401 {"error": "invalid_token"}, WWW-Authenticate: Bearer
    else no run-sync (Entra: roles, OpenLDAP: features)
        G-->>Op: 403 {"error": "insufficient_scope"}, WWW-Authenticate: Bearer
    else allowed
        G->>S: fullSync() (request headers removed first)
        S-->>Op: SyncReport (JSON)
    end
    Op->>G: GET /sync/salesforce, Authorization: Bearer (→ direct:salesforce-sync-last)
    G->>S: lastReport() (same checks)
    S-->>Op: last SyncReport

    opt sync.cdc.enabled=true
        SF->>S: change event → markDirty()
        Note over S: dirty = true (a burst of events costs one run)
        loop every sync.cdc.debounce-ms
            D->>S: runIfDirty()
            alt dirty
                S->>S: fullSync()
            else clean
                S-->>D: null (nothing logged)
            end
        end
    end
```

## Full sync: agencies, agreements and books

Accounts are written parents first: agency, then agreement, then book. If a record can't be
written, its children are skipped.

When `sync.accounts.underwriting-company-field` is set, the sync also reads the
underwriting companies (maintained by hand) and gives each agreement the company
Salesforce names. A name that matches no company is reported, and the
agreement keeps its current value. When the field is unset, the sync never
touches `acmeUnderwritingCompanyDN`.

### On Microsoft Entra ID

Every account is a security group. An agreement's group is a member of its agency's, a book's of its agreement's.

```mermaid
sequenceDiagram
    autonumber
    participant S as SalesforceSyncService
    participant SF as Salesforce (SOQL)
    participant P as AccountMapper / AccountTreePlanner
    participant E as EntraSalesforceRun / EntraAccounts
    participant G as Microsoft Graph (as acme-directory-backend)
    participant SG as SafetyGuard

    S->>SF: query(sync.accounts.soql)
    SF-->>S: Account rows (queryMore paging)
    S->>P: map rows by record type, plan the tree
    P-->>S: ordered plan + rejected records (reported as errors)
    S->>E: accounts(plan)
    E->>G: read the groups of each level, and their members
    G-->>E: groups
    E->>E: add the groups recent runs made, drop those they deleted (Graph can be behind)

    loop each planned record, parents first
        alt parent failed earlier
            E->>E: skip, report error
        else no group, nothing with this number under the parent
            E->>G: create group (level, number, acmeSource=salesforce, company), add it to its parent
        else no group, hand-made one with this number
            E->>G: take it over, only if sync.safety.adopt-unowned=true (else report error)
        else exists, owned by another source
            E->>E: report error, leave it alone
        else exists, owned by salesforce
            opt parent changed
                E->>G: add to the new parent, remove from the old one
            end
            opt number, name or company changed
                E->>G: change the group
            end
        end
    end

    E->>SG: checkRemoval(sourceRows, owned, gone, max-remove-percent)
    alt empty source or too many removals
        SG-->>E: refusal (reported, nothing removed)
    else allowed
        loop gone groups, deepest first
            E->>G: delete group
            Note over G: its memberships, and so the grants, go with it
        end
    end
```

### On OpenLDAP

The directory is re-read before each level, so a child is always placed under its parent's current DN.

```mermaid
sequenceDiagram
    autonumber
    participant S as SalesforceSyncService
    participant SF as Salesforce (SOQL)
    participant P as AccountMapper / AccountTreePlanner
    participant L as OpenLDAP (as svc-sync)
    participant G as SafetyGuard

    S->>SF: query(sync.accounts.soql)
    SF-->>S: Account rows (queryMore paging)
    S->>P: map rows by record type, plan tree under ou=agencies
    P-->>S: ordered plan + rejected records (reported as errors)
    opt underwriting-company-field set
        S->>L: search acmeUnderwritingCompany under ou=underwritingCompanies
        L-->>S: company name to DN index
    end

    loop each level: agency, agreement, book
        S->>L: search acmeSalesforceId=* under ou=agencies
        L-->>S: existing entries indexed by Salesforce ID
        loop each planned record at this level
            alt parent failed earlier
                S->>S: skip, report error
            else not in directory, nothing at target DN
                S->>L: add entry (acmeSyncManaged, acmeSource=salesforce, agreement's company DN)
            else not in directory, hand-made entry at target DN
                alt sync.safety.adopt-unowned=true
                    S->>L: modify: add acmeSalesforceId, acmeSource
                else
                    S->>S: report error, leave it alone
                end
            else exists, owned by another source
                S->>S: report error, leave it alone
            else exists, owned by salesforce
                opt DN changed (cn or parent changed)
                    S->>L: modifyDN (rename or move)
                end
                opt displayName or agreement's company changed
                    S->>L: modify displayName, acmeUnderwritingCompanyDN
                end
            end
        end
    end

    S->>L: search owned accounts (acmeSource=salesforce)
    L-->>S: owned entries
    S->>G: checkRemoval(sourceRows, owned, gone, max-remove-percent)
    alt empty source or too many removals
        G-->>S: refusal (reported, nothing removed)
    else allowed
        loop gone entries, deepest first
            S->>L: delete entry
            Note over L: refint removes the DN from every acmeAccountDN
        end
    end
```

The constraint overlay would refuse any DN that is not a company under
`ou=underwritingCompanies`, and refint rewrites or clears an agreement's value
when its company is renamed or deleted.

## Full sync: brokers and agents

People are written by `EntraPeople` or `PersonWriter`, which apply the ownership rule. Agents
who no longer come back from Salesforce are locked, never deleted.

### On Microsoft Entra ID

```mermaid
sequenceDiagram
    autonumber
    participant S as SalesforceSyncService
    participant SF as Salesforce (SOQL)
    participant M as AgentMapper
    participant P as EntraPeople
    participant G as Microsoft Graph (as acme-directory-backend)
    participant SG as SafetyGuard

    S->>SF: query(sync.agents.soql), and the entitlement SOQL if configured
    SF-->>S: User rows, extra grants per contact
    S->>M: map users + grants, resolve accounts to groups, normalize the mailing address
    M-->>S: PersonSpec list + warnings (unresolved accounts, a bad ZIP code, kept as is)
    P->>G: read all agents (acmeUserType=agent)
    G-->>P: users

    loop each PersonSpec
        S->>P: upsert(spec)
        P->>P: find by acmeSalesforceId, else by uid
        alt none and active
            P->>G: create user (acmeSource=salesforce, email sign-in)
        else none and inactive
            P->>P: skip (skippedInactive)
        else uid used elsewhere, not owned, or email address taken
            P->>P: report error
        else owned
            P->>G: change properties, uid and sign-in name
            P->>G: add and remove memberships of agency, agreement and book groups only
            Note over P,G: client grants and app roles (features) are never touched
            opt reactivated
                P->>G: accountEnabled true, clear acmeDeactivated
            end
        end
    end

    S->>SG: checkRemoval(sourceRows, owned, gone, max-remove-percent)
    alt refused
        SG-->>S: refusal (reported, nobody disabled)
    else allowed
        loop agents missing from Salesforce
            P->>G: accountEnabled false, acmeDeactivated=now
        end
    end
    S-->>S: SyncReport stored as lastReport()
```

An email address that is empty in Salesforce does not clear the one in Entra, because the agent signs in with it.

### On OpenLDAP

```mermaid
sequenceDiagram
    autonumber
    participant S as SalesforceSyncService
    participant SF as Salesforce (SOQL)
    participant M as AgentMapper
    participant W as PersonWriter
    participant L as OpenLDAP (as svc-sync)
    participant G as SafetyGuard

    S->>L: search acmeSalesforceId=* under ou=agencies
    L-->>S: Salesforce ID → account DN index
    S->>SF: query(sync.agents.soql)
    SF-->>S: User rows
    opt entitlement SOQL configured
        S->>SF: query(AccountContactRelation)
        SF-->>S: extra grants per contact
    end
    S->>M: map users + grants, resolve account DNs, normalize the mailing address
    M-->>S: PersonSpec list + warnings (unresolved accounts, a bad ZIP code, kept as is)

    loop each PersonSpec
        S->>W: upsert(spec, agent profile)
        W->>L: find by acmeSalesforceId in ou=agents, else by uid
        L-->>W: entry or none
        alt none and active
            W->>L: add entry (acmeSource=salesforce, ppolicy subentry)
        else none and inactive
            W->>W: skip (skippedInactive)
        else uid used elsewhere, or not owned and not adoptable
            W->>W: report error
        else owned
            opt uid changed
                W->>L: modifyDN
            end
            W->>L: modify attributes, add/prune acmeAccountDN under ou=agencies only
            Note over W,L: grants outside ou=agencies (ou=clients) and acmeFeatureDN are never touched
            opt reactivated
                W->>L: delete acmeDeactivated and the permanent lock
            end
        end
    end

    S->>L: search owned agents in ou=agents
    L-->>S: owned entries
    S->>G: checkRemoval(sourceRows, owned, gone, max-remove-percent)
    alt refused
        G-->>S: refusal (reported, nobody locked)
    else allowed
        loop agents missing from Salesforce
            S->>W: deactivate(entry)
            W->>L: pwdAccountLockedTime=000001010000Z, acmeDeactivated=now
        end
    end
    S-->>S: SyncReport stored as lastReport()
```
