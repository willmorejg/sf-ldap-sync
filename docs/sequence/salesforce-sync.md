# Salesforce sync

How Salesforce Accounts and Users reach the directory. All of the logic is in
`SalesforceSyncService` (`backend/src/main/java/com/acmeinsurance/sync/salesforce/`).
The Camel routes in `backend/src/main/resources/routes/salesforce-sync.camel.yaml`
only decide when it runs. With `SF_ENABLED=false`, none of these routes is created, and
`/sync/salesforce` answers 503 with a `disabled` status.

The HTTP trigger is a Camel REST DSL endpoint, which forwards to a `direct:` route.
Camel generates its OpenAPI document from that definition and serves it at
`http://localhost:8080/openapi`. The trigger needs an access token from the backend's
token service whose `features` claim holds `sync: run-sync`; `SyncGuard` checks it
in-process before anything else, on both the enabled and the disabled routes.

The service plans and compares; a `SyncTarget` reads and writes the directory. The diagrams show
`DIRECTORY=ldap` (`LdapSalesforceRun`, `PersonWriter`). With `DIRECTORY=entra`, `EntraSalesforceRun`,
`EntraAccounts` and `EntraPeople` do the same steps on groups and users through Microsoft Graph, and the trigger
wants Entra's access token with the `sync.run-sync` role. What differs is in [entra.md](../entra.md).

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
    G->>G: TokenService.verifyAccess(token): signature, iss, aud, exp, typ at+jwt
    alt no token, or not valid
        G-->>Op: 401 {"error": "invalid_token"}, WWW-Authenticate: Bearer
    else features lack sync: run-sync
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

Accounts are written level by level (agency, then agreement, then book), and the
directory is re-read before each level, so a child is always placed under its
parent's current DN. If a record can't be written, its children are skipped.

When `sync.accounts.underwriting-company-field` is set, the sync also reads the
underwriting companies (maintained by hand) and gives each agreement the company
Salesforce names. A name that matches no company is reported, and the
agreement keeps its current value. When the field is unset, the sync never
touches `acmeUnderwritingCompanyDN`.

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

An unknown company name is reported as an error, and the agreement keeps its
company. The constraint overlay would refuse any DN that is not a company under
`ou=underwritingCompanies`, and refint rewrites or clears an agreement's value
when its company is renamed or deleted.

## Full sync: brokers and agents

People are written through `PersonWriter`, which applies the ownership rule. Agents
who no longer come back from Salesforce are locked, never deleted.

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
