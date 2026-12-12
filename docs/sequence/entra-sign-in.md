# Signing in through Microsoft Entra ID

How people sign in with `DIRECTORY=entra` (InsureDirectory) and `SAMPLE_AUTH=entra` (insure-ldap-sample). Nobody has a
password: Entra emails a one-time code. Entra also issues the access tokens, so this project's token service takes no
part. With OpenLDAP, sign-in works as in [insure-directory.md](insure-directory.md) and
[oauth-authorization-code.md](oauth-authorization-code.md).

Only people already in the tenant can sign in: sign-up is turned off. The code is in
`backend/src/main/java/com/acmeinsurance/directory/auth/` (`AuthFlow`, `OAuthClient`, `EntraSignIn`) and
`common/graph/EntraTokens`. The setup behind it is in [entra.md](../entra.md).

## Sign-in

```mermaid
sequenceDiagram
    autonumber
    actor U as User (browser)
    participant D as InsureDirectory API
    participant E as Entra (acme-sign-in flow)
    participant M as Mailbox

    U->>D: GET /auth/login?returnTo=/people/agent
    D->>E: OpenID Connect discovery (first time)
    E-->>D: endpoints, issuer, key address
    D->>D: PKCE verifier and S256 challenge, state (pending 10 min)
    D-->>U: 302 to Entra's authorize endpoint: client insure-directory, scope openid offline_access api://{api}/access
    U->>E: email address
    E->>M: one-time code
    M-->>U: the code
    U->>E: the code
    alt unknown address or disabled account
        E-->>U: refused on Entra's page
    else signed in
        E-->>U: redirect to /auth/callback?code&state
        U->>D: GET /auth/callback?code&state
        D->>D: take the pending sign-in for state (once)
        D->>E: token endpoint: code, code_verifier, client secret
        E-->>D: access token (60 to 90 min) and refresh token
        D->>E: signing keys (first time, or for an unknown key ID)
        D->>D: verify signature, issuer, audience acme-insurance-api, expiry
        D->>D: permissions from roles (directory.*, sync.run-sync), user name from uid
        alt roles do not include directory.view-entries
            D-->>U: 302 /signed-out?reason=forbidden (no session)
        else allowed
            D-->>U: 302 to returnTo, Set-Cookie idir_session (HttpOnly, SameSite=Lax)
        end
    end
```

insure-ldap-sample does the same as the client insure-sample, with its own callback address and session cookie. It
reads `uid`, `policies`, the address claims, and `tester` from `roles`.

## While signed in

The access token stays on the server. When it expires within 60 seconds, the next request refreshes it first. Entra
looks at the person again, so this is when a lock or a changed role reaches someone who is signed in: within about 90
minutes. Entra refuses a disabled person, and the app sends the browser back to sign-in.

## Signing out

Entra keeps its own session in the browser. If the app ended only its own, the next person at that browser would be
signed straight in. So signing out ends both:

```mermaid
sequenceDiagram
    autonumber
    actor U as User (browser)
    participant D as InsureDirectory API
    participant E as Entra

    U->>D: POST /auth/logout
    D->>D: remove the session
    D-->>U: signOutUrl, and the cookie is cleared
    U->>E: Entra's sign-out page (end_session_endpoint)
    E->>E: end Entra's session in this browser
    E-->>U: redirect to /auth/callback, without a code
    U->>D: GET /auth/callback
    D-->>U: 302 to the signed-out page
```

Another application's own session, if one is open in that browser, stays until it ends by itself.
