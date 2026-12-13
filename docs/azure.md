# The apps on Azure (Container Apps)

`azure/deploy.sh` puts InsureDirectory's backend and the sample member portal (insure-ldap-sample) on
[Azure Container Apps](https://learn.microsoft.com/azure/container-apps/overview), for demonstrations and tests at the
lowest cost. It works only with Entra as the directory ([entra.md](entra.md)): OpenLDAP and phpLDAPadmin are not
deployed, and the token service has no directory to check anyone against.

First deployed on 2026-12-13: both apps answer over HTTPS and lead to Entra's sign-in page, which accepts their
addresses. A whole sign-in with an emailed code has not been recorded there yet, and `--delete` was only tried against a
stand-in for the Azure CLI.

## What it costs

About $0 a month for occasional use. The prices are for East US, on 2026-12-13.

| Part | Choice | Cost |
|---|---|---|
| Both apps | 0.5 CPU and 1 GB each, stopped when nobody uses them | Free up to 180,000 vCPU-seconds, 360,000 GiB-seconds and 2 million requests a month per subscription ([billing](https://learn.microsoft.com/azure/container-apps/billing)): about 100 running hours, both apps together. Above that, about $0.05 an hour for each running app |
| Images | Public, on GitHub's registry (ghcr.io) | Free. Azure's own registry starts at about $5 a month |
| HTTPS addresses and certificates | The ones Container Apps gives | Free |
| Logs | Followed live, not kept | Free |

An app keeps running for about five minutes after the last request. To be told if anything is ever billed, create a
budget with an email alert under **Cost Management › Budgets** in the [Azure portal](https://portal.azure.com).

## What to know before using it

- **The first page is slow after a quiet spell**, because the app starts then. Here, with half a CPU, the backend took
  10 seconds and the sample 4; Azure also has to fetch the image.
- **Stopping signs everyone out.** Sessions are kept in memory, so each app also runs as one copy at most. If the
  emailed code takes more than five minutes to arrive, the app may have stopped: start signing in again.
- **Nothing on disk is kept.** InsureDirectory's audit log and saved queries, and the sample's policy changes, are lost
  when an app stops. They are SQLite files in a mode (WAL) that does not work on Azure's file shares.
- **The nightly Salesforce sync does not run** unless the app happens to be running at 02:15 UTC. Start it in
  InsureDirectory (**Tools › Salesforce sync**), and keep that page open until it has finished. The sync that normally
  follows a start is turned off, or every first visitor would start one.
- **There is no CSV drop folder.** Run the CSV intake locally, with `DIRECTORY=entra`.
- **The apps are on the public internet.** Only people in the tenant can sign in, but anyone can open the first pages
  and `/openapi`. Use made-up people and policies.

If the nightly sync, the CSV folder or a lasting audit log matters, use a small virtual machine with the compose files
and nginx for HTTPS instead: about $13 a month with 1 GB of memory, $34 with 4 GB.

## Setting it up

You need the tenant prepared (`entra/setup.sh`), both projects next to each other with their `.env` files filled in, and
an Azure subscription.

### 1. Publish the images

The **Container image** workflow in each repository builds the image, which runs the tests, and publishes it when a
change reaches `main`:

- `ghcr.io/willmorejg/sf-ldap-sync-backend`
- `ghcr.io/willmorejg/insure-ldap-sample`

GitHub may make a new package private. If so, make it public **once**: on your GitHub profile, **Packages ›** the
package **› Package settings › Change visibility**. The images hold only what the public repositories hold, and no
`.env` values. A package that has been public cannot be made private again.

### 2. Deploy

```bash
azure/deploy.sh --dry-run
```

```bash
azure/deploy.sh
```

The first time, it prints an address: open it in a browser on the same machine and sign in with the account that owns
the Azure **subscription**, which is not
necessarily the tenant's administrator. It then shows the subscription and what it will create, and asks before
changing anything. Everything goes into one resource group, `acme-insurance`. At the end it prints both addresses and
saves them in the `.env` files (`AZURE_DIRECTORY_URL`, `AZURE_SAMPLE_URL`).

| Setting (environment) | Default | |
|---|---|---|
| `AZURE_TENANT` | Your account's own | ID of the tenant the subscription is in; needed if no subscription is found, or if you belong to several tenants |
| `AZURE_SUBSCRIPTION` | The only one you have | Name or ID; needed if you have several |
| `AZURE_LOCATION` | `eastus` | Region of a new resource group |
| `AZURE_RESOURCE_GROUP` | `acme-insurance` | The script refuses a group it did not make |
| `AZURE_BACKEND_IMAGE`, `AZURE_SAMPLE_IMAGE` | The two above, `:latest` | For a copy of the repositories |

### 3. Tell Entra the new addresses

Until this is done, signing in on Azure fails with a redirect URI error. Use your tenant's name:

```bash
entra/setup.sh acmeinsurance.onmicrosoft.com
```

It adds the two addresses to the localhost ones, so signing in locally keeps working.

## Afterwards

- **New version, or changed `.env` values:** run `azure/deploy.sh` again. It uses the newest image, and the apps
  restart. After `entra/setup.sh --rotate` this is needed too, as the old client secrets expire.
- **Salesforce:** with `SF_ENABLED=true` in `.env`, the `SF_*` values and `DRY_RUN` go along. Keep `DRY_RUN=true` for the
  first run.
- **Logs:** in the Azure portal, open the container app and then **Monitoring › Log stream**. An app has to be running.
- **Taking it down:** delete everything, then run the setup again so Entra no longer accepts the old addresses:

  ```bash
  azure/deploy.sh --delete
  ```

  ```bash
  entra/setup.sh acmeinsurance.onmicrosoft.com
  ```

## How it is built

- `azure/main.bicep`: the Container Apps environment and the two apps. The client secrets are Container Apps secrets,
  which people with write access to the subscription can read.
- `azure/deploy.sh` and `azure/deploy.py`: sign in with the Azure CLI in a container (podman volume `azure-az-cli`),
  look up the images' digests and run the template. Secrets go in a private temporary file, never on a command line.
- `entra/tenant.json` (`deployed`): which `.env` value holds each sign-in app's address, and its callback path.
