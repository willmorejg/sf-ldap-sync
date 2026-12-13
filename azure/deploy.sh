#!/usr/bin/env bash
# Puts both apps on Azure Container Apps (docs/azure.md), using the Azure CLI in a container: nothing to install on
# the host. Sign-in uses a device code: open the address it prints, enter the code, and sign in with the account that
# owns the Azure subscription. The sign-in is kept in the podman volume azure-az-cli, apart from entra/setup.sh's
# (podman volume rm azure-az-cli forgets it).
#
#   azure/deploy.sh             create or update; says what it will do and asks first
#   azure/deploy.sh --dry-run   only say what would change
#   azure/deploy.sh --delete    delete the resource group with both apps; asks first
#
# Reads the ENTRA_* (and SF_*) values from sf-ldap-sync/.env and insure-ldap-sample/.env (SAMPLE_DIR, default
# ../insure-ldap-sample) and writes the apps' addresses there. Secrets are never printed. Settings, from the
# environment: AZURE_SUBSCRIPTION, AZURE_LOCATION (eastus), AZURE_RESOURCE_GROUP (acme-insurance),
# AZURE_BACKEND_IMAGE and AZURE_SAMPLE_IMAGE.
set -euo pipefail

here=$(cd "$(dirname "$0")/.." && pwd)
sample=${SAMPLE_DIR:-$here/../insure-ldap-sample}
image=${AZ_CLI_IMAGE:-mcr.microsoft.com/azure-cli:latest}
[ -d "$sample" ] || { echo "insure-ldap-sample not found at $sample: set SAMPLE_DIR" >&2; exit 2; }
sample=$(cd "$sample" && pwd)

exec podman run --rm -it -v "$here:/work/sf-ldap-sync" -v "$sample:/work/insure-ldap-sample" \
  -v azure-az-cli:/root/.azure \
  -e SF_LDAP_SYNC_DIR=/work/sf-ldap-sync -e SAMPLE_DIR=/work/insure-ldap-sample \
  -e AZURE_SUBSCRIPTION -e AZURE_LOCATION -e AZURE_RESOURCE_GROUP -e AZURE_BACKEND_IMAGE -e AZURE_SAMPLE_IMAGE \
  "$image" bash -c '
    # A saved sign-in can have expired since: ask for a token, not just for the account.
    if ! az account get-access-token --output none 2>/dev/null; then
      az config set core.login_experience_v2=off --only-show-errors
      az login --use-device-code --output none
    fi
    python3 /work/sf-ldap-sync/azure/deploy.py "$@"' deploy "$@"
