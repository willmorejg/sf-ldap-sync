#!/usr/bin/env python3
"""Deploys both apps to Azure Container Apps from azure/main.bicep (docs/azure.md).

Run it through azure/deploy.sh, which signs in with the Azure CLI in a container. Re-running it updates the apps to
the newest images and the current .env values.

  deploy.py [--dry-run | --delete]
"""

import argparse
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "entra"))
from setup_tenant import env_get, env_set  # noqa: E402 (the .env helpers; needs the path above)

BACKEND = "sf-ldap-sync"
SAMPLE = "insure-ldap-sample"
GROUP = os.environ.get("AZURE_RESOURCE_GROUP") or "acme-insurance"
LOCATION = os.environ.get("AZURE_LOCATION") or "eastus"
SUBSCRIPTION = os.environ.get("AZURE_SUBSCRIPTION")
IMAGES = {
    "backendImage": os.environ.get("AZURE_BACKEND_IMAGE") or "ghcr.io/willmorejg/sf-ldap-sync-backend:latest",
    "sampleImage": os.environ.get("AZURE_SAMPLE_IMAGE") or "ghcr.io/willmorejg/insure-ldap-sample:latest",
}
# Marks the resource group as ours: no other one is ever changed or deleted.
TAG, TAG_VALUE = "managed-by", "sf-ldap-sync-azure-deploy"
# Bicep parameter: the project whose .env holds it, and its name there.
REQUIRED = {
    "entraTenantId": (BACKEND, "ENTRA_TENANT_ID"),
    "entraDomain": (BACKEND, "ENTRA_DOMAIN"),
    "entraAuthority": (BACKEND, "ENTRA_AUTHORITY"),
    "entraApiAppId": (BACKEND, "ENTRA_API_APP_ID"),
    "backendClientId": (BACKEND, "ENTRA_CLIENT_ID"),
    "backendClientSecret": (BACKEND, "ENTRA_CLIENT_SECRET"),
    "directoryClientId": (BACKEND, "ENTRA_DIRECTORY_CLIENT_ID"),
    "directoryClientSecret": (BACKEND, "ENTRA_DIRECTORY_CLIENT_SECRET"),
    "sampleClientId": (SAMPLE, "ENTRA_SAMPLE_CLIENT_ID"),
    "sampleClientSecret": (SAMPLE, "ENTRA_SAMPLE_CLIENT_SECRET"),
}
SALESFORCE = {
    "sfLoginUrl": (BACKEND, "SF_LOGIN_URL"),
    "sfClientId": (BACKEND, "SF_CLIENT_ID"),
    "sfClientSecret": (BACKEND, "SF_CLIENT_SECRET"),
}
# Output of main.bicep: where entra/setup_tenant.py looks for the app's public address.
URLS = {"directoryUrl": (BACKEND, "AZURE_DIRECTORY_URL"), "sampleUrl": (SAMPLE, "AZURE_SAMPLE_URL")}
MANIFESTS = ("application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, "
             "application/vnd.docker.distribution.manifest.list.v2+json, "
             "application/vnd.docker.distribution.manifest.v2+json")


def az(*args, check=True):
    """Runs the Azure CLI; its JSON answer, or None when it fails and check is off."""
    out = subprocess.run(["az", *args, "--only-show-errors", "-o", "json"], capture_output=True, text=True,
                         check=False)
    if out.returncode != 0:
        if check:
            sys.exit(f"stopped: az {' '.join(args[:3])} failed: {out.stderr.strip()}")
        return None
    return json.loads(out.stdout) if out.stdout.strip() else {}


def confirm(question):
    try:
        return input(question + " [y/N] ").strip().lower() in ("y", "yes")
    except EOFError:
        return False


def choose_subscription():
    if SUBSCRIPTION:
        az("account", "set", "--subscription", SUBSCRIPTION)
    else:
        usable = [s for s in az("account", "list") if s.get("state") == "Enabled"]
        if not usable:
            sys.exit("stopped: the account signed in has no Azure subscription here. Set AZURE_TENANT to the ID of the "
                     "tenant the subscription is in, and sign in with the account that owns it.")
        if len(usable) != 1:
            names = ", ".join(s["name"] for s in usable)
            sys.exit(f"stopped: set AZURE_SUBSCRIPTION to the subscription to use (found: {names})")
        az("account", "set", "--subscription", usable[0]["id"])
    return az("account", "show")["name"]


def find_group():
    """Our resource group, or None when there is none; stops at a group of that name that is not ours."""
    if not az("group", "exists", "--name", GROUP):
        return None
    group = az("group", "show", "--name", GROUP)
    if (group.get("tags") or {}).get(TAG) != TAG_VALUE:
        sys.exit(f"stopped: the resource group {GROUP} exists and was not made by this script. "
                 "Set AZURE_RESOURCE_GROUP to another name.")
    return group


def pinned(image):
    """The image by digest, read without signing in, as Azure will pull it."""
    name, _, tag = image.partition("@")[0].rpartition(":")
    registry, _, repository = name.partition("/")
    if "@" in image or registry != "ghcr.io":
        return image
    try:
        query = urllib.parse.urlencode({"scope": f"repository:{repository}:pull"})
        with urllib.request.urlopen(f"https://{registry}/token?{query}", timeout=30) as r:
            token = json.load(r)["token"]
        req = urllib.request.Request(f"https://{registry}/v2/{repository}/manifests/{tag}", method="HEAD", headers={
            "Authorization": "Bearer " + token, "Accept": MANIFESTS})
        with urllib.request.urlopen(req, timeout=30) as r:
            return f"{name}@{r.headers['Docker-Content-Digest']}"
    except urllib.error.HTTPError as e:
        sys.exit(f"stopped: {image} cannot be pulled without signing in ({e.code}). Has the Container image workflow "
                 "run on main, and is the package public? See docs/azure.md, \"Publish the images\".")
    except urllib.error.URLError as e:
        sys.exit(f"stopped: {registry} cannot be reached: {e.reason}")


def is_true(key, default):
    return (env_get(BACKEND, key) or default).lower() == "true"


def parameters():
    """The Bicep parameters, from the two .env files."""
    values = {p: env_get(*where) for p, where in REQUIRED.items()}
    sf_enabled = is_true("SF_ENABLED", "false")
    if sf_enabled:
        values.update({p: env_get(*where) for p, where in SALESFORCE.items()})
    wanted = {**REQUIRED, **SALESFORCE}
    missing = [f"{wanted[p][1]} ({wanted[p][0]}/.env)" for p, v in values.items() if not v]
    if missing:
        sys.exit("stopped: no value for " + ", ".join(missing) + ". entra/setup.sh fills in the ENTRA_* ones.")
    values["sfEnabled"] = sf_enabled
    values["dryRun"] = is_true("DRY_RUN", "true")
    values["sfManagesUnderwritingCompany"] = is_true("SF_MANAGES_UNDERWRITING_COMPANY", "false")
    return values


def with_parameter_file(values, action):
    """Runs action(path) with the parameters in a private file: secrets on a command line would show in ps."""
    with tempfile.NamedTemporaryFile("w", suffix=".json", encoding="utf-8") as f:  # created 0600
        json.dump({"$schema": "https://schema.management.azure.com/schemas/2019-04-01/deploymentParameters.json#",
                   "contentVersion": "1.0.0.0", "parameters": {k: {"value": v} for k, v in values.items()}}, f)
        f.flush()
        return action(f.name)


def deployment_args(path):
    return ["--resource-group", GROUP, "--name", "acme-insurance", "--template-file",
            os.path.join(HERE, "main.bicep"), "--parameters", "@" + path]


def answers(url):
    """Waits for the app's first page: a new app pulls its image and starts first."""
    for _ in range(18):
        try:
            with urllib.request.urlopen(url, timeout=60) as r:
                return r.status == 200
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            time.sleep(10)
    return False


def deploy(dry_run):
    values = parameters()
    for p, image in IMAGES.items():
        values[p] = pinned(image)
    print(f"subscription    {choose_subscription()}")
    group = find_group()
    location = group["location"] if group else LOCATION
    print(f"resource group  {GROUP} in {location} ({'exists' if group else 'new'})")
    print("apps            insure-directory, insure-sample (Container Apps, 0.5 CPU, 1 GB, stopped when idle)")
    print(f"Salesforce      {'on' if values['sfEnabled'] else 'off'}"
          + (", dry run" if values["sfEnabled"] and values["dryRun"] else ""))
    if dry_run:
        if not group:
            print("Nothing was changed. The resource group and everything in it would be new.")
            return
        with_parameter_file(values, lambda path: subprocess.run(
            ["az", "deployment", "group", "what-if", *deployment_args(path)], check=True))
        return
    if not confirm("Create or update these in Azure?"):
        sys.exit("Nothing was changed.")

    print("register        Microsoft.App (the first time takes a few minutes)")
    az("provider", "register", "--namespace", "Microsoft.App", "--wait")
    if not group:
        az("group", "create", "--name", GROUP, "--location", location, "--tags", f"{TAG}={TAG_VALUE}")
    print("deploy          (a few minutes the first time)")
    result = with_parameter_file(values, lambda path: az("deployment", "group", "create", *deployment_args(path)))
    outputs = result["properties"]["outputs"]
    moved = False
    for name, (project, key) in URLS.items():
        url = outputs[name]["value"]
        moved = moved or env_get(project, key) != url
        env_set(project, key, url, False)
        print(f"{'running' if answers(url) else 'NO ANSWER YET':<15} {url}")
    if moved:
        print("\nThe addresses are new. Until Entra knows them, signing in fails. Register them with:\n"
              f"  entra/setup.sh {values['entraDomain']}")


def delete():
    print(f"subscription    {choose_subscription()}")
    if not find_group():
        print(f"There is no resource group {GROUP}.")
    else:
        for r in az("resource", "list", "--resource-group", GROUP):
            print(f"delete          {r['name']} ({r['type']})")
        if not confirm(f"Delete the resource group {GROUP} and everything in it? This cannot be undone."):
            sys.exit("Nothing was changed.")
        az("group", "delete", "--name", GROUP, "--yes")
        print("deleted")
    if any(env_get(*where) for where in URLS.values()):
        for project, key in URLS.values():
            env_set(project, key, "", False)
        print("Entra still accepts the old addresses. Remove them with:\n"
              f"  entra/setup.sh {env_get(BACKEND, 'ENTRA_DOMAIN') or '<tenant>'}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n", maxsplit=1)[0])
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--dry-run", action="store_true", help="say what would change; change nothing")
    group.add_argument("--delete", action="store_true", help="delete the resource group with both apps")
    args = parser.parse_args()
    if args.delete:
        delete()
    else:
        deploy(args.dry_run)


if __name__ == "__main__":
    main()
