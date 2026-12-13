#!/usr/bin/env bash
# Signs the Azure CLI in, for entra/setup.sh and azure/deploy.sh, which run it inside their container. Arguments go to
# az login. It does nothing while the saved sign-in still works.
#
# The sign-in is a normal one in your own browser, not a device code: Entra's security defaults refuse device codes
# (AADSTS530035). The browser hands the result back to a port on localhost, so the container must run with
# --network host, and the browser must be on this machine.
set -euo pipefail

if [ "${1:-}" = --print-address ]; then   # az "opens the browser" with this: see BROWSER below
  printf '\nOpen this address in a browser on this machine and sign in:\n\n%s\n\nWaiting for the sign-in...\n' "$2" >&2
  exit
fi

# A saved sign-in can have expired or been refused since: ask for a token, not just for the account.
if az account get-access-token --resource-type ms-graph --output none 2>/dev/null; then
  exit
fi
az config set core.login_experience_v2=off --only-show-errors   # do not ask for a subscription here
export BROWSER="bash $(realpath "$0") --print-address %s"
az login "$@" --only-show-errors --output none
