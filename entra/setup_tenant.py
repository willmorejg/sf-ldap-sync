#!/usr/bin/env python3
"""Prepares a Microsoft Entra tenant for DIRECTORY=entra, from entra/tenant.json (docs/entra.md).

Run it through entra/setup.sh, which signs in with the Azure CLI in a container. Re-running it is safe: everything
is looked up by name first and only what is missing or different is changed. It creates or updates:

  acme-insurance-api      app roles (the features), the directory extensions (the acme* attributes), and an
                          "access" scope for the sign-in apps of step 3
  acme-directory-backend  the backend's own identity: Microsoft Graph application permissions with admin consent,
                          the directory roles in tenant.json, and a client secret
  insure-directory,       sign-in apps with their redirect URIs (with the deployed apps' addresses, when
                          azure/deploy.sh has put them in .env) and a client secret each
  insure-sample

IDs and secrets go into the .env files named in tenant.json (sf-ldap-sync/.env, insure-ldap-sample/.env). A secret
is created only when its .env has none (--rotate makes new ones). Secrets are never printed.

  setup_tenant.py [--dry-run] [--rotate] [--staff EMAIL NAME]

--staff adds (or updates) one internal user who signs in with an emailed one-time code and holds InsureDirectory's
three permissions: the first staff member, who can then add everyone else in InsureDirectory.
"""

import argparse
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

GRAPH = "https://graph.microsoft.com/v1.0"
GRAPH_APP_ID = "00000003-0000-0000-c000-000000000000"
HERE = os.path.dirname(os.path.abspath(__file__))
# Where the projects are mounted in the container (entra/setup.sh); outside it, next to each other.
PROJECTS = {
    "sf-ldap-sync": os.environ.get("SF_LDAP_SYNC_DIR", os.path.dirname(HERE)),
    "insure-ldap-sample": os.environ.get("SAMPLE_DIR", os.path.join(os.path.dirname(os.path.dirname(HERE)),
                                                                    "insure-ldap-sample")),
}
SECRET_YEARS = 1
FAILURES = []


class GraphError(Exception):
    """Graph refused a request; the message is Graph's own."""


class Graph:
    """Microsoft Graph as the signed-in administrator (az account get-access-token)."""

    def __init__(self, dry_run):
        self.dry_run = dry_run
        out = subprocess.run(["az", "account", "get-access-token", "--resource-type", "ms-graph",
                              "--query", "accessToken", "-o", "tsv"], capture_output=True, text=True, check=False)
        if out.returncode != 0:
            sys.exit("Not signed in to the tenant (az login --tenant ... --allow-no-subscriptions): "
                     + out.stderr.strip())
        self.token = out.stdout.strip()

    def call(self, method, path, body=None, write=False):
        if write and self.dry_run:
            print(f"  (dry run) {method} {path.split('?')[0]}")
            return {}
        data = None if body is None else json.dumps(body).encode()
        for attempt in range(5):
            req = urllib.request.Request(path if path.startswith("http") else GRAPH + path, data=data,
                                         method=method)
            req.add_header("Authorization", "Bearer " + self.token)
            req.add_header("ConsistencyLevel", "eventual")
            if data is not None:
                req.add_header("Content-Type", "application/json")
            try:
                with urllib.request.urlopen(req, timeout=30) as r:
                    raw = r.read()
                    return json.loads(raw) if raw else {}
            except urllib.error.HTTPError as e:
                text = e.read().decode(errors="replace")
                # A new app takes a few seconds to reach every replica: a write that names it can fail with
                # 400 (ValidationException) or 404, and reading it 404. Retry those, and throttling, with a growing pause.
                if attempt < 4 and (e.code in (404, 429, 503) or method != "GET" and e.code == 400):
                    time.sleep(int(e.headers.get("Retry-After", "0") or 0) or 3 * (attempt + 1))
                    continue
                raise GraphError(f"{method} {path.split('?')[0]} failed ({e.code}): {message(text)}")
        raise GraphError(f"{method} {path} kept failing")

    def get(self, path):
        return self.call("GET", path)

    def post(self, path, body):
        return self.call("POST", path, body, write=True)

    def patch(self, path, body):
        return self.call("PATCH", path, body, write=True)

    def find(self, collection, filter_):
        return self.get(f"/{collection}?$filter=" + urllib.parse.quote(filter_)).get("value", [])


def message(text):
    try:
        return json.loads(text)["error"]["message"]
    except (ValueError, KeyError, TypeError):
        return text[:300]


def quote(value):
    return "'" + value.replace("'", "''") + "'"


# ---- .env files ----------------------------------------------------------------------

def env_path(project):
    return os.path.join(PROJECTS[project], ".env")


def env_get(project, key):
    path = env_path(project)
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith(key + "="):
                value = line[len(key) + 1:].strip().strip('"').strip("'")
                return value or None
    return None


def env_set(project, key, value, dry_run):
    """Replaces KEY=... in the project's .env, or adds it; the file stays private (0600)."""
    path = env_path(project)
    if dry_run:
        print(f"  (dry run) would set {key} in {project}/.env")
        return
    if not os.path.isdir(PROJECTS[project]):
        print(f"  {project} is not available here: set {key} in its .env by hand")
        return
    lines = []
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
    for i, line in enumerate(lines):
        if line.startswith(key + "="):
            lines[i] = f"{key}={value}"
            break
    else:
        lines.append(f"{key}={value}")
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    os.chmod(path, 0o600)


# ---- apps ------------------------------------------------------------------------------

def ensure_app(g, name, extra=None):
    apps = g.find("applications", f"displayName eq {quote(name)}")
    if len(apps) > 1:
        sys.exit(f"More than one app registration is called {name}: delete the extra ones first")
    if apps:
        print(f"found    app {name}")
        app = apps[0]
        if extra:
            g.patch(f"/applications/{app['id']}", extra)
        return app
    print(f"create   app {name}")
    body = {"displayName": name, "signInAudience": "AzureADMyOrg"}
    body.update(extra or {})
    app = g.post("/applications", body)
    return app or {"id": "(new)", "appId": "(new)"}


def ensure_sp(g, app_id):
    if app_id == "(new)":
        return "(new)"
    sps = g.find("servicePrincipals", f"appId eq {quote(app_id)}")
    if sps:
        return sps[0]["id"]
    print(f"create   service principal for {app_id}")
    return g.post("/servicePrincipals", {"appId": app_id}).get("id", "(new)")


def ensure_secret(g, app, name, project, key, rotate, dry_run):
    if not os.path.isdir(PROJECTS[project]):
        print(f"skip     secret of {name}: {project} is not mounted, so it could not be stored")
        return
    if env_get(project, key) and not rotate:
        print(f"keep     secret of {name} ({project}/.env {key})")
        return
    end = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(time.time() + SECRET_YEARS * 365 * 86400))
    print(f"create   secret of {name} (in {project}/.env as {key}, valid {SECRET_YEARS} year)")
    if dry_run:
        return
    cred = g.post(f"/applications/{app['id']}/addPassword",
                  {"passwordCredential": {"displayName": "entra/setup.sh", "endDateTime": end}})
    env_set(project, key, cred["secretText"], dry_run)


def api_app(g, spec):
    """acme-insurance-api: app roles, the access scope, identifier URI, extensions."""
    app = ensure_app(g, spec["displayName"])
    if app["id"] == "(new)":
        return app
    wanted = {r["id"]: r for r in spec["roles"]}
    roles = []
    for r in spec["roles"]:
        roles.append({"id": r["id"], "value": r["value"], "displayName": r["displayName"],
                      "description": r["description"], "allowedMemberTypes": ["User"], "isEnabled": True})
    for old in app.get("appRoles", []):
        if old["id"] not in wanted:
            # Graph deletes a role only once it is disabled; keep it, disabled, so its ID is never reused.
            print(f"disable  app role {old['value']} (not in tenant.json)")
            old["isEnabled"] = False
            roles.append(old)
    scope = {"id": spec["accessScopeId"], "value": "access", "type": "User", "isEnabled": True,
             "adminConsentDisplayName": "Access Acme Insurance apps",
             "adminConsentDescription": "Lets an Acme Insurance app call its API as the signed-in person",
             "userConsentDisplayName": "Access Acme Insurance apps",
             "userConsentDescription": "Lets an Acme Insurance app act as you"}
    print(f"update   {len(spec['roles'])} app roles and the access scope of {spec['displayName']}")
    # Version 2 access tokens (issuer ...ciamlogin.com/{tenant}/v2.0), and claims from the claims-mapping policy.
    g.patch(f"/applications/{app['id']}", {"appRoles": roles,
                                            "identifierUris": [f"api://{app['appId']}"],
                                            "api": {"oauth2PermissionScopes": [scope], "acceptMappedClaims": True,
                                                    "requestedAccessTokenVersion": 2}})
    existing = {e["name"].split("_", 2)[2]: e
                for e in g.get(f"/applications/{app['id']}/extensionProperties").get("value", [])}
    for x in spec["extensions"]:
        have = existing.get(x["name"])
        if have:
            if sorted(have["targetObjects"]) != sorted(x["targets"]) or have.get("isMultiValued", False) != x[
                    "multiValued"]:
                print(f"WARNING  extension {x['name']} differs from tenant.json; Graph cannot change it in place")
            continue
        print(f"create   extension {x['name']} on {', '.join(x['targets'])}")
        try:
            g.post(f"/applications/{app['id']}/extensionProperties",
                   {"name": x["name"], "dataType": "String", "targetObjects": x["targets"],
                    "isMultiValued": x["multiValued"]})
        except GraphError as e:
            FAILURES.append(f"extension {x['name']}: {e}")
            print(f"FAILED   extension {x['name']}: {e}")
    ensure_sp(g, app["appId"])
    return app


def backend_app(g, spec, rotate, dry_run):
    """acme-directory-backend: Graph application permissions (consented), directory roles, a secret."""
    graph_sp = g.find("servicePrincipals", f"appId eq {quote(GRAPH_APP_ID)}")[0]
    by_value = {r["value"]: r["id"] for r in graph_sp["appRoles"]}
    missing = [p for p in spec["graphPermissions"] if p not in by_value]
    for p in missing:
        print(f"WARNING  Microsoft Graph has no permission {p} in this tenant; skipped")
    perms = [p for p in spec["graphPermissions"] if p in by_value]
    access = [{"resourceAppId": GRAPH_APP_ID,
               "resourceAccess": [{"id": by_value[p], "type": "Role"} for p in perms]}]
    app = ensure_app(g, spec["displayName"], {"requiredResourceAccess": access})
    sp = ensure_sp(g, app["appId"])
    if sp != "(new)":
        granted = {a["appRoleId"] for a in g.get(f"/servicePrincipals/{sp}/appRoleAssignments").get("value", [])}
        for p in perms:
            if by_value[p] not in granted:
                print(f"consent  {p}")
                g.post(f"/servicePrincipals/{sp}/appRoleAssignments",
                       {"principalId": sp, "resourceId": graph_sp["id"], "appRoleId": by_value[p]})
        for role in spec["directoryRoles"]:
            defs = g.find("roleManagement/directory/roleDefinitions", f"displayName eq {quote(role)}")
            if not defs:
                print(f"WARNING  no directory role {role}; skipped")
                continue
            have = g.find("roleManagement/directory/roleAssignments",
                          f"principalId eq {quote(sp)} and roleDefinitionId eq {quote(defs[0]['id'])}")
            if not have:
                print(f"assign   directory role {role}")
                g.post("/roleManagement/directory/roleAssignments",
                       {"principalId": sp, "roleDefinitionId": defs[0]["id"], "directoryScopeId": "/"})
    env = spec["env"]
    env_set(env["file"], env["clientId"], app["appId"], dry_run)
    ensure_secret(g, app, spec["displayName"], env["file"], env["clientSecret"], rotate, dry_run)


def graph_sp(g):
    return g.find("servicePrincipals", f"appId eq {quote(GRAPH_APP_ID)}")[0]


def redirect_uris(spec):
    """The app's redirect URIs: those in tenant.json and, when it is deployed (azure/deploy.sh), the deployed one.
    An address no longer in .env is taken away, so nobody who gets it later can receive sign-ins."""
    uris = list(spec["redirectUris"])
    deployed = spec.get("deployed")
    url = env_get(spec["env"]["file"], deployed["urlFrom"]) if deployed else None
    if url:
        if not url.startswith("https://"):
            sys.exit(f"stopped: {deployed['urlFrom']} in {spec['env']['file']}/.env must start with https://")
        uris.append(url.rstrip("/") + deployed["callbackPath"])
        print(f"redirect {spec['displayName']}: {uris[-1]}")
    return uris


def client_app(g, spec, rotate, dry_run, api=None, sign_in=None):
    """A sign-in app: redirect URIs, permission to ask for acme-insurance-api's access scope and the OpenID scopes,
    consented for everyone (so nobody is asked), and a secret."""
    extra = {"web": {"redirectUris": redirect_uris(spec)}}
    gsp = None
    if api and sign_in:
        gsp = graph_sp(g)
        scope_ids = {s["value"]: s["id"] for s in gsp["oauth2PermissionScopes"]}
        extra["requiredResourceAccess"] = [
            {"resourceAppId": api["app"]["appId"], "resourceAccess": [{"id": api["scopeId"], "type": "Scope"}]},
            {"resourceAppId": GRAPH_APP_ID, "resourceAccess": [{"id": scope_ids[s], "type": "Scope"}
                                                               for s in sign_in["delegatedGraphScopes"]]}]
    app = ensure_app(g, spec["displayName"], extra)
    sp = ensure_sp(g, app["appId"])
    if api and sign_in and sp != "(new)":
        consent(g, sp, api["sp"], "access")
        consent(g, sp, gsp["id"], " ".join(sign_in["delegatedGraphScopes"]))
    env = spec["env"]
    env_set(env["file"], env["clientId"], app["appId"], dry_run)
    ensure_secret(g, app, spec["displayName"], env["file"], env["clientSecret"], rotate, dry_run)


def consent(g, client_sp, resource_sp, scope):
    """Admin consent for every user: the client may ask the resource for these delegated scopes."""
    have = g.find("oauth2PermissionGrants", f"clientId eq {quote(client_sp)} and resourceId eq {quote(resource_sp)}")
    if have:
        if set(have[0].get("scope", "").split()) != set(scope.split()):
            print(f"update   consent ({scope})")
            g.patch(f"/oauth2PermissionGrants/{have[0]['id']}", {"scope": scope})
        return
    print(f"consent  delegated {scope}")
    g.post("/oauth2PermissionGrants", {"clientId": client_sp, "consentType": "AllPrincipals",
                                       "resourceId": resource_sp, "scope": scope})


def claims_policy(g, sign_in, api_app_id, api_sp):
    """The claims-mapping policy on acme-insurance-api: our attributes as claims in its access tokens."""
    ext = "extension_" + api_app_id.replace("-", "") + "_"
    schema = []
    for c in sign_in["claims"]:
        entry = {"Source": "user", "JwtClaimType": c["claim"]}
        if "extension" in c:
            entry["ExtensionID"] = ext + c["extension"]
        else:
            entry["ID"] = c["user"]
        schema.append(entry)
    definition = json.dumps({"ClaimsMappingPolicy": {"Version": 1, "IncludeBasicClaimSet": "true",
                                                      "ClaimsSchema": schema}})
    name = sign_in["claimsPolicy"]
    found = g.find("policies/claimsMappingPolicies", f"displayName eq {quote(name)}")
    if found:
        policy_id = found[0]["id"]
        if found[0].get("definition") != [definition]:
            print(f"update   claims-mapping policy {name}")
            g.patch(f"/policies/claimsMappingPolicies/{policy_id}", {"definition": [definition]})
    else:
        print(f"create   claims-mapping policy {name} ({len(schema)} claims)")
        policy_id = g.post("/policies/claimsMappingPolicies", {"displayName": name, "definition": [definition],
                                                               "isOrganizationDefault": False}).get("id")
    if policy_id and api_sp != "(new)":
        assigned = g.get(f"/servicePrincipals/{api_sp}/claimsMappingPolicies").get("value", [])
        if not any(a["id"] == policy_id for a in assigned):
            print("assign   claims-mapping policy to acme-insurance-api")
            g.post(f"/servicePrincipals/{api_sp}/claimsMappingPolicies/$ref",
                   {"@odata.id": f"{GRAPH}/policies/claimsMappingPolicies/{policy_id}"})


def user_flow(g, sign_in, app_ids):
    """The sign-in flow: email one-time code, no sign-up, for the sign-in apps."""
    spec = sign_in["userFlow"]
    flows = [f for f in g.get("/identity/authenticationEventsFlows").get("value", [])
             if f.get("displayName") == spec["displayName"]]
    if flows:
        flow_id = flows[0]["id"]
        print(f"found    user flow {spec['displayName']}")
    else:
        print(f"create   user flow {spec['displayName']} (email one-time code, sign-up {'on' if spec['signUpAllowed'] else 'off'})")
        flow_id = g.post("/identity/authenticationEventsFlows", {
            "@odata.type": "#microsoft.graph.externalUsersSelfServiceSignUpEventsFlow",
            "displayName": spec["displayName"],
            "onInteractiveAuthFlowStart": {
                "@odata.type": "#microsoft.graph.onInteractiveAuthFlowStartExternalUsersSelfServiceSignUp",
                "isSignUpAllowed": spec["signUpAllowed"]},
            "onAuthenticationMethodLoadStart": {
                "@odata.type": "#microsoft.graph.onAuthenticationMethodLoadStartExternalUsersSelfServiceSignUp",
                "identityProviders": [{"id": spec["identityProvider"]}]},
        }).get("id")
    if not flow_id:
        return
    linked = {a.get("appId") for a in g.get(f"/identity/authenticationEventsFlows/{flow_id}/conditions/"
                                             "applications/includeApplications").get("value", [])}
    for app_id in app_ids:
        if app_id not in linked and app_id != "(new)":
            print(f"link     app {app_id} to the user flow")
            g.post(f"/identity/authenticationEventsFlows/{flow_id}/conditions/applications/includeApplications",
                   {"@odata.type": "#microsoft.graph.authenticationConditionApplication", "appId": app_id})


def admin_addresses(g):
    """Every address the signed-in administrator is known by (a personal account's is inside its #EXT# name)."""
    me = g.get("/me?$select=userPrincipalName,mail,otherMails,identities")
    out = [me.get("mail") or ""] + (me.get("otherMails") or [])
    out += [i.get("issuerAssignedId") or "" for i in me.get("identities") or []]
    local, ext, _ = (me.get("userPrincipalName") or "").partition("#EXT#")
    if ext:
        out.append("@".join(local.rsplit("_", 1)))
    return {a.lower() for a in out if "@" in a}


def add_staff(g, api, ext_prefix, domain, email, name, dry_run):
    """An internal user with an email sign-in identity and the directory feature's roles."""
    if email.lower() in admin_addresses(g):
        sys.exit("stopped: that is the address of the administrator signed in here. A customer account with the same "
                 "address can keep the administrator out of the tenant (a known issue of External ID). Use another, "
                 "for example name+staff@... if your mailbox delivers tagged addresses.")
    uid = email.split("@")[0].lower()
    found = g.find("users", f"mail eq {quote(email)}")
    if found:
        user_id = found[0]["id"]
        print(f"found    staff user {email}")
    else:
        print(f"create   staff user {email} ({uid})")
        given, _, family = name.partition(" ")
        body = {"accountEnabled": True, "displayName": name, "givenName": given, "surname": family or given,
                "mail": email, "mailNickname": uid.replace("+", "_"),
                "userPrincipalName": f"{uid.replace('+', '_')}@{domain}",
                "identities": [{"signInType": "emailAddress", "issuer": domain, "issuerAssignedId": email}],
                "passwordProfile": {"password": "Np-" + os.urandom(18).hex() + "-9Z",
                                    "forceChangePasswordNextSignIn": False},
                ext_prefix + "uid": uid, ext_prefix + "acmeUserType": "internal", ext_prefix + "acmeSource": "manual"}
        user_id = g.post("/users", body).get("id")
    if not user_id or dry_run:
        return
    held = {a["appRoleId"] for a in g.get(f"/users/{user_id}/appRoleAssignments").get("value", [])}
    for role in api["app"]["appRoles"]:
        if role["value"].startswith("directory.") and role["id"] not in held:
            print(f"grant    {role['value']}")
            g.post(f"/users/{user_id}/appRoleAssignments", {"principalId": user_id, "resourceId": api["sp"],
                                                            "appRoleId": role["id"]})


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--dry-run", action="store_true", help="say what would change; change nothing")
    parser.add_argument("--rotate", action="store_true", help="make new client secrets even if .env has them")
    parser.add_argument("--staff", nargs=2, metavar=("EMAIL", "NAME"),
                        help="add a staff member who may use InsureDirectory (signs in with an emailed code)")
    args = parser.parse_args()
    with open(os.path.join(HERE, "tenant.json"), encoding="utf-8") as f:
        spec = json.load(f)

    g = Graph(args.dry_run)
    org = g.get("/organization")["value"][0]
    domain = next((d["name"] for d in org.get("verifiedDomains", []) if d.get("isDefault")),
                  org["verifiedDomains"][0]["name"])
    print(f"tenant   {org.get('displayName')} ({domain})")
    env_set("sf-ldap-sync", "ENTRA_TENANT_ID", org["id"], args.dry_run)
    env_set("sf-ldap-sync", "ENTRA_DOMAIN", domain, args.dry_run)

    api = api_app(g, spec["apiApp"])
    env_set("sf-ldap-sync", "ENTRA_API_APP_ID", api["appId"], args.dry_run)
    env_set("insure-ldap-sample", "ENTRA_API_APP_ID", api["appId"], args.dry_run)
    env_set("sf-ldap-sync", "ENTRA_AUTHORITY", f"https://{domain.split('.')[0]}.ciamlogin.com/{org['id']}",
            args.dry_run)
    env_set("insure-ldap-sample", "ENTRA_AUTHORITY", f"https://{domain.split('.')[0]}.ciamlogin.com/{org['id']}",
            args.dry_run)
    backend_app(g, spec["backendApp"], args.rotate, args.dry_run)
    sign_in = spec.get("signIn")
    api_ctx = None
    if api["id"] != "(new)":
        api_ctx = {"app": api, "sp": ensure_sp(g, api["appId"]), "scopeId": spec["apiApp"]["accessScopeId"]}
        if sign_in:
            try:
                claims_policy(g, sign_in, api["appId"], api_ctx["sp"])
            except GraphError as e:
                FAILURES.append(f"claims-mapping policy: {e}")
                print(f"FAILED   claims-mapping policy: {e}")
    client_ids = []
    for c in spec["clientApps"]:
        client_app(g, c, args.rotate, args.dry_run, api_ctx, sign_in)
        client_ids.append(env_get(c["env"]["file"], c["env"]["clientId"]) or "(new)")
    if sign_in and api_ctx:
        try:
            user_flow(g, sign_in, client_ids)
        except GraphError as e:
            FAILURES.append(f"user flow: {e} (create it in the Entra admin center: External Identities > User "
                            f"flows, Email one-time passcode, and add both sign-in apps)")
            print(f"FAILED   user flow: {e}")
    if args.staff and api_ctx:
        api_ctx["app"] = g.get(f"/applications/{api['id']}")
        add_staff(g, api_ctx, "extension_" + api["appId"].replace("-", "") + "_", domain, args.staff[0],
                  args.staff[1], args.dry_run)
    if FAILURES:
        print(f"finished with {len(FAILURES)} problem(s):")
        for f in FAILURES:
            print("  " + f)
        sys.exit(1)
    print("done. Start the backend with DIRECTORY=entra to use the tenant (docs/entra.md).")


if __name__ == "__main__":
    try:
        main()
    except GraphError as err:
        sys.exit(f"stopped: {err}")
