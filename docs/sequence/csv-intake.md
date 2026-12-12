# CSV intake

Internal users, members (insureds) and other users are not in Salesforce. Until
they have their own sources, they come from CSV files dropped into
`inbox/internal`, `inbox/members` or `inbox/other`. The folder decides the user
type. The route is `backend/src/main/resources/routes/csv-intake.camel.yaml`, and the
logic is in `CsvIntakeService`.

Every row is an upsert, so dropping the same file again is safe. A row with
`active=false` locks the person, and rows never delete anything. All three feeds
write `acmeSource=csv`.

`CsvIntakeService` reads the file; a `SyncTarget` writes to the directory `DIRECTORY` picks. The files are the same for
both, except that a reference can be a DN only in OpenLDAP.

## On Microsoft Entra ID

```mermaid
sequenceDiagram
    autonumber
    actor Op as Operator
    participant FS as inbox/ (bind mount)
    participant R as Camel file route
    participant C as CsvIntakeService
    participant F as EntraCsvFeed
    participant P as EntraPeople
    participant G as Microsoft Graph (as acme-directory-backend)

    Op->>FS: drop members/2026-12-12.csv
    R->>FS: poll, wait until the file stops changing (readLock=changed)
    R->>C: load(stream, "members/2026-12-12.csv")
    C->>C: pick profile from folder (internal / member / other)

    loop each row
        C->>C: map columns, normalize the mailing address, check what this user type may hold
        opt features column
            C->>F: quoting or quoting/read-quotes → app roles (a name Entra lacks fails the row)
        end
        opt accounts column
            C->>F: sf:ID, client:ID or a group's object ID
            F->>G: find the group
            G-->>F: group (none: the row fails)
        end
        C->>P: upsert(spec)
        P->>G: find the user by uid, then by sign-in name
        G-->>P: user or none
        alt none and active
            P->>G: create user (acmeUserType, acmeSource=csv, email sign-in)
            Note over P,G: no email address: created with a warning, cannot sign in yet
        else owned by csv
            P->>G: change properties, enable or disable (accountEnabled, acmeDeactivated)
        else uid of another user type, or owned by another source
            P-->>C: error for this row
        end
        P->>G: add and remove group memberships and app role assignments (retried while Graph catches up)
        alt somebody else signs in with this email address
            G-->>P: refused
            C->>C: record "line N: reason", continue with next row
        end
    end

    alt no row failed
        R->>FS: move to .done/
    else any row failed (good rows already applied)
        R->>FS: move to .failed/
        Op->>FS: fix the file and drop it again
    end
```

## On OpenLDAP

```mermaid
sequenceDiagram
    autonumber
    actor Op as Operator
    participant FS as inbox/ (bind mount)
    participant R as Camel file route
    participant C as CsvIntakeService
    participant W as PersonWriter
    participant L as OpenLDAP (as svc-sync)

    Op->>FS: drop members/2026-11-20.csv
    R->>FS: poll, wait until the file stops changing (readLock=changed)
    R->>C: load(stream, "members/2026-11-20.csv")
    C->>C: pick profile from folder (internal / member / other)

    loop each row
        C->>C: map columns (CsvRowMapper), normalize the mailing address (a bad ZIP code fails the row)
        C->>C: checkAllowed: members hold policy numbers only, internal users none
        opt features column
            C->>C: resolve quoting, quoting/read-quotes or a DN under ou=features
        end
        opt accounts column has sf:<id>
            C->>L: search acmeSalesforceId=* under ou=accounts (once per file)
            L-->>C: Salesforce ID → DN index
        end
        C->>W: upsert(spec, profile)
        W->>L: find by uid under ou=people
        L-->>W: entry or none
        alt none and active
            W->>L: add entry (acmeSource=csv)
        else owned by csv (or legacy csv-*)
            W->>L: modify attributes and grants, lock or unlock
        else uid in another OU, or owned by another source
            W-->>C: error for this row
        end
        alt LDAP or validation error
            L-->>C: e.g. constraint violation (unknown feature DN)
            C->>C: record "line N: reason", continue with next row
        end
    end

    alt no row failed
        C-->>R: SyncReport
        R->>FS: move to .done/yyyyMMdd-HHmmss-name.csv
    else any row failed
        C-->>R: IllegalStateException (good rows already applied)
        R->>FS: move to .failed/yyyyMMdd-HHmmss-name.csv
        Op->>FS: fix the file and drop it again
    end
```

## Who may hold what

Object classes exist only in OpenLDAP; the rest holds for both.

| Folder | `acmeUserType` | Object classes added | Allowed grants |
|---|---|---|---|
| `internal/` | internal | `acmeFeatureAccess`, `acmeAccountAccess` | features, accounts |
| `members/` | member | `acmeMemberAccess` | policy numbers only |
| `other/` | other | all three | features, accounts, policy numbers |

Agents are never loaded from CSV: they come from Salesforce
([salesforce-sync.md](salesforce-sync.md)).
