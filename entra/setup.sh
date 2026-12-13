#!/usr/bin/env bash
# Prepares a Microsoft Entra tenant for DIRECTORY=entra (docs/entra.md), from entra/tenant.json, using the Azure CLI
# in a container: nothing to install on the host. Sign-in uses a device code: open the address it prints, enter the
# code, and sign in as an administrator of the tenant. The sign-in is kept in the podman volume entra-az-cli, so
# re-runs do not ask again (podman volume rm entra-az-cli forgets it).
#
#   entra/setup.sh <tenant>             create or update; <tenant> is the tenant ID or a domain such as
#                                       acmeinsurance.onmicrosoft.com (or set ENTRA_TENANT)
#   entra/setup.sh <tenant> --dry-run   say what would change
#   entra/setup.sh <tenant> --rotate    also replace the client secrets in .env
#
# Writes ENTRA_* values and client secrets to sf-ldap-sync/.env and insure-ldap-sample/.env (SAMPLE_DIR, default
# ../insure-ldap-sample). Secrets are never printed.
set -euo pipefail

here=$(cd "$(dirname "$0")/.." && pwd)
sample=${SAMPLE_DIR:-$here/../insure-ldap-sample}
tenant=${1:-${ENTRA_TENANT:-}}
[ -n "$tenant" ] || { echo "usage: entra/setup.sh <tenant ID or domain> [--dry-run] [--rotate]" >&2; exit 2; }
shift || true
image=${AZ_CLI_IMAGE:-mcr.microsoft.com/azure-cli:latest}

mounts=(-v "$here:/work/sf-ldap-sync" -v entra-az-cli:/root/.azure)
[ -d "$sample" ] && mounts+=(-v "$(cd "$sample" && pwd):/work/insure-ldap-sample")

exec podman run --rm -it "${mounts[@]}" -e TENANT="$tenant" \
  -e SF_LDAP_SYNC_DIR=/work/sf-ldap-sync -e SAMPLE_DIR=/work/insure-ldap-sample \
  "$image" bash -c '
    # A saved sign-in can have expired or been refused since: ask for a token, not just for the account.
    if ! az account get-access-token --resource-type ms-graph --output none 2>/dev/null; then
      az login --tenant "$TENANT" --allow-no-subscriptions --use-device-code --output none
    fi
    python3 /work/sf-ldap-sync/entra/setup_tenant.py "$@"' setup "$@"
