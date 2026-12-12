/**
 * The query page on Microsoft Entra ID: turns a question into a Microsoft Graph request, and that request into code
 * another application can use (the Graph SDK for Java, Java's own HttpClient, curl). The page runs the same request
 * through the backend, so the results are what the code returns.
 */
import { GraphRunRequest, GraphSchema } from '../core/api';
import { javaString } from './query-code';

export type Op = 'eq' | 'ne' | 'startswith' | 'endswith' | 'present' | 'absent';

export interface Condition {
  property: string;
  op: Op;
  value: string;
}

/** has: check the caller's own token. The others ask Graph. */
export type GraphQuery =
  | { kind: 'has'; role: string }
  | { kind: 'features'; userId: string; label: string }
  | { kind: 'holders'; roles: string[] }
  | { kind: 'accounts'; userId: string; label: string }
  | { kind: 'search'; resource: 'users' | 'groups'; join: 'and' | 'or'; conditions: Condition[]; select: string[] };

export type Flavour = 'sdk' | 'http' | 'curl';

/** Versions the generated code was compiled and run with. */
export const SDK_VERSION = '6.75.0';
export const IDENTITY_VERSION = '1.19.0';
export const JACKSON_VERSION = '2.22.4';
export const JOSE4J_VERSION = '0.9.7';

const GRAPH = 'https://graph.microsoft.com/v1.0';
const CAST = 'microsoft.graph.group';

/** The smallest Microsoft Graph application permission that allows the request. */
export function permission(q: GraphQuery): string | null {
  switch (q.kind) {
    case 'has': return null;
    case 'holders': return 'Application.Read.All';
    case 'search': return q.resource === 'users' ? 'User.Read.All' : 'Group.Read.All';
    default: return 'Directory.Read.All';
  }
}

/** A string in a $filter: in single quotes, a quote inside doubled. */
export function literal(v: string): string {
  return `'${v.replace(/'/g, "''")}'`;
}

/** Properties that are lists need any(); true and false are not strings. */
export function conditionFilter(c: Condition, multiValued: (property: string) => boolean): string {
  if (multiValued(c.property)) {
    const inner = c.op === 'startswith' || c.op === 'endswith' ? `${c.op}(v,${literal(c.value)})` : `v eq ${literal(c.value)}`;
    if (c.op === 'present') return `${c.property}/any()`;
    if (c.op === 'absent') return `not(${c.property}/any())`;
    return c.op === 'ne' ? `not(${c.property}/any(v:${inner}))` : `${c.property}/any(v:${inner})`;
  }
  if (c.op === 'present') return `${c.property} ne null`;
  if (c.op === 'absent') return `${c.property} eq null`;
  if (c.op === 'startswith' || c.op === 'endswith') return `${c.op}(${c.property},${literal(c.value)})`;
  return `${c.property} ${c.op} ${c.property === 'accountEnabled' ? String(c.value.toLowerCase() === 'true') : literal(c.value)}`;
}

export function buildFilter(q: Extract<GraphQuery, { kind: 'search' }>, multiValued: (property: string) => boolean): string {
  return q.conditions.filter((c) => c.property && (c.value || c.op === 'present' || c.op === 'absent'))
    .map((c) => conditionFilter(c, multiValued)).join(` ${q.join} `);
}

/** acmePolicyNumber is the one extension with several values; businessPhones is Graph's own list. */
export function isMultiValued(property: string): boolean {
  return property === 'businessPhones' || property.endsWith('_acmePolicyNumber');
}

function ext(s: GraphSchema, name: string): string {
  return `extension_${s.apiAppId.replace(/-/g, '')}_${name}`;
}

function groupSelect(s: GraphSchema): string[] {
  return ['id', 'displayName', ext(s, 'cn'), ext(s, 'acmeAccountLevel')];
}

function query(options: Record<string, string>): string {
  return Object.entries(options).filter(([, v]) => v).map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&');
}

function searchSelect(q: Extract<GraphQuery, { kind: 'search' }>): string[] {
  return ['id', 'displayName', ...q.select.filter((p) => p !== 'id' && p !== 'displayName')];
}

function roleIds(s: GraphSchema, values: string[]): string[] {
  return s.features.filter((f) => values.includes(f.value)).map((f) => f.id);
}

/** The request as sent, or null while something is still missing. */
export function toRequest(q: GraphQuery, s: GraphSchema, limit: number): GraphRunRequest | null {
  switch (q.kind) {
    case 'has': return null;
    case 'features':
      return q.userId ? { path: `/users/${q.userId}/appRoleAssignments`, sizeLimit: limit,
        where: { property: 'resourceId', in: [s.servicePrincipalId] } } : null;
    case 'holders':
      return q.roles.length ? { path: `/servicePrincipals/${s.servicePrincipalId}/appRoleAssignedTo`, sizeLimit: limit,
        where: { property: 'appRoleId', in: roleIds(s, q.roles) } } : null;
    case 'accounts': {
      const select = query({ $select: groupSelect(s).join(','), $count: 'true' });
      return q.userId ? { path: `/users/${q.userId}/memberOf/${CAST}?${select}`, sizeLimit: limit,
        each: `/groups/{id}/transitiveMembers/${CAST}?${select}` } : null;
    }
    case 'search':
      return { path: `/${q.resource}?` + query({ $filter: buildFilter(q, isMultiValued), $select: searchSelect(q).join(','),
        $count: 'true', $top: String(Math.min(limit, 999)) }), sizeLimit: limit };
  }
}

// ---- code -----------------------------------------------------------------------

function javaList(values: string[], indent: string): string {
  return values.map(javaString).join(`,\n${indent}`);
}

/** What the code does, in its class comment. */
function describe(q: GraphQuery): string {
  switch (q.kind) {
    case 'has': return `Whether the signed-in person has ${q.role}.`;
    case 'features': return 'The features (app roles of acme-insurance-api) one person has.';
    case 'holders': return `Who has ${q.roles.join(' or ')}.`;
    case 'accounts': return 'The agencies, agreements and books one person may see: those granted, and all below them.';
    case 'search': return `${q.resource === 'users' ? 'People' : 'Accounts and other groups'} matching a filter.`;
  }
}

const GRANTS_NOTE = `     * The direct memberships are the grants. Do not use the person's transitive memberships, or the groups claim of
     * a token, instead: a book is a member of its agreement and that of its agency, so those also name every account
     * above a grant, which the person was not given.`;

/** Checks the roles claim of the access token the caller sent: no call to Graph, no permission. */
export function tokenCode(role: string, s: GraphSchema): string {
  return `// Gradle: implementation 'org.bitbucket.b_c:jose4j:${JOSE4J_VERSION}'
import java.util.List;

import org.jose4j.jwa.AlgorithmConstraints.ConstraintType;
import org.jose4j.jwk.HttpsJwks;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.keys.resolvers.HttpsJwksVerificationKeyResolver;

/**
 * ${describe({ kind: 'has', role })}
 * Generated by the InsureDirectory query builder.
 */
public final class FeatureCheck {

    static final String FEATURE = ${javaString(role)};
    static final String ISSUER = ${javaString(s.issuer)};
    static final String KEYS = ${javaString(s.jwksUri)};
    /** acme-insurance-api: the token must be for it, or its roles are some other application's. */
    static final String AUDIENCE = ${javaString(s.apiAppId)};

    /** Keeps Entra's signing keys between calls. */
    private static final JwtConsumer CONSUMER = new JwtConsumerBuilder()
            .setVerificationKeyResolver(new HttpsJwksVerificationKeyResolver(new HttpsJwks(KEYS)))
            .setJwsAlgorithmConstraints(ConstraintType.PERMIT, AlgorithmIdentifiers.RSA_USING_SHA256)
            .setExpectedIssuer(ISSUER)
            .setExpectedAudience(AUDIENCE)
            .setRequireExpirationTime()
            .setRequireSubject()
            .setAllowedClockSkewInSeconds(60)
            .build();

    private FeatureCheck() {
    }

    /**
     * @param accessToken the token of the request, without "Bearer "
     * @throws InvalidJwtException when the token is not a valid one for acme-insurance-api: answer 401
     */
    public static boolean hasFeature(final String accessToken) throws InvalidJwtException {
        final JwtClaims claims = CONSUMER.processToClaims(accessToken);
        return claims.getClaimValue("roles") instanceof final List<?> roles && roles.contains(FEATURE);
    }

    public static void main(final String[] args) throws InvalidJwtException {
        System.out.println(hasFeature(System.getenv("ACCESS_TOKEN")));
    }
}
`;
}

function credentialsNote(q: GraphQuery): string {
  return `// Permission: ${permission(q)} (Microsoft Graph, application), on your application's own app registration.
// Reads ENTRA_TENANT_ID, ENTRA_CLIENT_ID and ENTRA_CLIENT_SECRET from the environment.`;
}

function roleTable(s: GraphSchema): string {
  return `    /** The app roles of acme-insurance-api: ID to feature. */
    static final Map<String, String> FEATURES = Map.ofEntries(
            ${s.features.map((f) => `Map.entry(${javaString(f.id)}, ${javaString(f.value)})`).join(',\n            ')});`;
}

interface SdkParts {
  imports: string[];
  constants: string;
  type: string;
  body: string;
  print: string;
  note?: string;
  /** Extra methods of the class. */
  helper?: string;
}

const PAGED = (page: string, first: string, next: string, config: string, use: string) =>
  `        ${page} page = ${first}.get(${config});
        while (page != null && page.getValue() != null && out.size() < LIMIT) {
${use}
            page = page.getOdataNextLink() == null ? null
                    : ${next}.withUrl(page.getOdataNextLink()).get(${config ? 'r -> r.headers.add(CONSISTENCY, EVENTUAL)' : ''});
        }`;

function sdkParts(q: Exclude<GraphQuery, { kind: 'has' }>, s: GraphSchema): SdkParts {
  if (q.kind === 'features' || q.kind === 'holders') {
    const mine = q.kind === 'features';
    const at = mine ? 'graph.users().byUserId(USER_ID).appRoleAssignments()'
      : 'graph.servicePrincipals().byServicePrincipalId(API).appRoleAssignedTo()';
    const keep = mine ? 'API.equals(String.valueOf(a.getResourceId()))' : 'ROLE_IDS.contains(String.valueOf(a.getAppRoleId()))';
    return {
      imports: ['com.microsoft.graph.models.AppRoleAssignment', 'com.microsoft.graph.models.AppRoleAssignmentCollectionResponse',
        ...(mine ? ['java.util.Map'] : ['java.util.Set'])],
      constants: `    /** acme-insurance-api's service principal: the features are its app roles. */
    static final String API = ${javaString(s.servicePrincipalId)};
` + (mine ? `    static final String USER_ID = ${javaString(q.userId)};
${roleTable(s)}` : `    /** ${q.roles.join(', ')} */
    static final Set<String> ROLE_IDS = Set.of(
            ${javaList(roleIds(s, q.roles), '            ')});`),
      type: 'AppRoleAssignment',
      body: PAGED('AppRoleAssignmentCollectionResponse', at, at, '',
        `            page.getValue().stream().filter(a -> ${keep}).forEach(out::add);`),
      print: mine ? 'FEATURES.getOrDefault(String.valueOf(x.getAppRoleId()), String.valueOf(x.getAppRoleId()))'
        : 'x.getPrincipalId() + " " + x.getPrincipalDisplayName()',
    };
  }
  if (q.kind === 'accounts') {
    const at = 'graph.users().byUserId(USER_ID).memberOf().graphGroup()';
    const below = 'graph.groups().byGroupId(id).transitiveMembers().graphGroup()';
    const config = `r -> {
            r.queryParameters.select = SELECT;
            r.queryParameters.count = true;
            r.headers.add(CONSISTENCY, EVENTUAL);
        }`;
    return {
      imports: ['com.microsoft.graph.models.Group', 'com.microsoft.graph.models.GroupCollectionResponse', 'java.util.LinkedHashMap', 'java.util.Map'],
      constants: `    static final String USER_ID = ${javaString(q.userId)};
    /** The account number and level (agency, agreement, book or client) are directory extensions. */
    static final String NUMBER = ${javaString(ext(s, 'cn'))};
    static final String LEVEL = ${javaString(ext(s, 'acmeAccountLevel'))};
    static final String[] SELECT = {"id", "displayName", NUMBER, LEVEL};`,
      type: 'Group',
      note: GRANTS_NOTE,
      body: `        final Map<String, Group> accounts = new LinkedHashMap<>();
        GroupCollectionResponse granted = ${at}.get(${config});
        while (granted != null && granted.getValue() != null) {
            granted.getValue().stream().filter(g -> g.getAdditionalData().get(LEVEL) != null)
                    .forEach(g -> accounts.put(g.getId(), g));
            granted = granted.getOdataNextLink() == null ? null
                    : ${at}.withUrl(granted.getOdataNextLink())
                            .get(r -> r.headers.add(CONSISTENCY, EVENTUAL));
        }
        for (final String id : List.copyOf(accounts.keySet())) {
            GroupCollectionResponse below = ${below}.get(${config.replace(/\n/g, '\n    ')});
            while (below != null && below.getValue() != null) {
                below.getValue().forEach(g -> accounts.putIfAbsent(g.getId(), g));
                below = below.getOdataNextLink() == null ? null
                        : ${below}.withUrl(below.getOdataNextLink())
                                .get(r -> r.headers.add(CONSISTENCY, EVENTUAL));
            }
        }
        out.addAll(accounts.values());`,
      print: 'x.getAdditionalData().get(LEVEL) + " " + x.getAdditionalData().get(NUMBER) + " " + x.getDisplayName()',
    };
  }
  const type = q.resource === 'users' ? 'User' : 'Group';
  const filter = buildFilter(q, isMultiValued);
  const at = `graph.${q.resource}()`;
  const extensions = searchSelect(q).filter((p) => p.startsWith('extension_'));
  return {
    imports: [`com.microsoft.graph.models.${type}`, `com.microsoft.graph.models.${type}CollectionResponse`,
      ...(extensions.length ? ['com.microsoft.kiota.serialization.UntypedArray'] : [])],
    constants: `${filter ? `    static final String FILTER = ${javaString(filter)};\n` : ''}    /** Names starting with extension_ are our own attributes: read them with getAdditionalData(). */
    static final String[] SELECT = {
            ${javaList(searchSelect(q), '            ')}};`,
    type,
    body: PAGED(`${type}CollectionResponse`, at, at, `r -> {
${filter ? '            r.queryParameters.filter = FILTER;\n' : ''}            r.queryParameters.select = SELECT;
            r.queryParameters.top = Math.min(LIMIT, 999);
            // Needed by operators such as ne, not and endswith
            r.queryParameters.count = true;
            r.headers.add(CONSISTENCY, EVENTUAL);
        }`, '            out.addAll(page.getValue());'),
    print: ['x.getId() + " " + x.getDisplayName()',
      ...extensions.map((e) => `values(x.getAdditionalData().get(${javaString(e)}))`)].join('\n                    + " " + '),
    helper: extensions.length ? `    /** The values of one of our attributes: none, one or several. */
    public static List<String> values(final Object value) {
        if (value instanceof final UntypedArray many) {
            final List<String> out = new ArrayList<>();
            many.getValue().forEach(v -> out.add(String.valueOf(v.getValue())));
            return out;
        }
        return value == null ? List.of() : List.of(String.valueOf(value));
    }

` : '',
  };
}

/** A class using Microsoft's Graph SDK for Java. */
export function sdkCode(q: Exclude<GraphQuery, { kind: 'has' }>, s: GraphSchema, limit: number): string {
  const p = sdkParts(q, s);
  const all = ['java.util.ArrayList', 'java.util.List', ...p.imports.filter((i) => i.startsWith('java.'))].sort();
  const graph = ['com.azure.identity.ClientSecretCredentialBuilder', 'com.microsoft.graph.serviceclient.GraphServiceClient',
    ...p.imports.filter((i) => !i.startsWith('java.'))].sort();
  const eventual = p.body.includes('CONSISTENCY');
  return `// Gradle: implementation 'com.microsoft.graph:microsoft-graph:${SDK_VERSION}'
//         implementation 'com.azure:azure-identity:${IDENTITY_VERSION}'
${credentialsNote(q)}
${all.map((i) => `import ${i};`).join('\n')}

${graph.map((i) => `import ${i};`).join('\n')}

/**
 * ${describe(q)}
 * Generated by the InsureDirectory query builder.
 */
public final class EntraQuery {

${p.constants}
    static final int LIMIT = ${limit};
${eventual ? `    static final String CONSISTENCY = "ConsistencyLevel";
    static final String EVENTUAL = "eventual";
` : ''}
    private EntraQuery() {
    }

${p.note ? `    /**\n${p.note}\n     */\n` : ''}    public static List<${p.type}> run(final GraphServiceClient graph) {
        final List<${p.type}> out = new ArrayList<>();
${p.body}
        return out.size() > LIMIT ? out.subList(0, LIMIT) : out;
    }

${p.helper ?? ''}    /** One client can be shared by the whole application: it renews its own token. */
    public static GraphServiceClient connect() {
        return new GraphServiceClient(new ClientSecretCredentialBuilder()
                .tenantId(System.getenv("ENTRA_TENANT_ID"))
                .clientId(System.getenv("ENTRA_CLIENT_ID"))
                .clientSecret(System.getenv("ENTRA_CLIENT_SECRET"))
                .build(), "https://graph.microsoft.com/.default");
    }

    public static void main(final String[] args) {
        for (final ${p.type} x : run(connect())) {
            System.out.println(${p.print});
        }
    }
}
`;
}

/** A class using java.net.http.HttpClient; Jackson reads the JSON, which the JDK cannot. */
export function httpCode(q: Exclude<GraphQuery, { kind: 'has' }>, s: GraphSchema, limit: number): string {
  const r = toRequest(q, s, limit)!;
  const level = ext(s, 'acmeAccountLevel');
  const named = q.kind === 'features';
  const keep = r.where ? ` && ${r.where.in.length > 1 ? 'KEEP.contains' : 'KEEP.equals'}(item.path(${javaString(r.where.property)}).asText())`
    : r.each ? ` && item.hasNonNull(${javaString(level)})` : '';
  const imports = ['java.io.IOException', 'java.net.URI', 'java.net.URLEncoder', 'java.net.http.HttpClient', 'java.net.http.HttpRequest',
    'java.net.http.HttpResponse', 'java.nio.charset.StandardCharsets', 'java.time.Duration', 'java.util.LinkedHashMap', 'java.util.List',
    'java.util.Map', ...(r.where && r.where.in.length > 1 ? ['java.util.Set'] : [])];
  return `// Gradle: implementation 'com.fasterxml.jackson.core:jackson-databind:${JACKSON_VERSION}' (the JDK has no JSON parser)
${credentialsNote(q)}
${imports.map((i) => `import ${i};`).join('\n')}

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ${describe(q)}
 * Generated by the InsureDirectory query builder.
 */
public final class EntraQuery {

    static final String GRAPH = "${GRAPH}";
    static final String PATH = ${javaString(r.path)};
${r.each ? `    /** Everything below a granted account; {id} is the account's group. */
    static final String BELOW = ${javaString(r.each)};
` : ''}${r.where ? (r.where.in.length > 1 ? `    /** ${describe(q)} */
    static final Set<String> KEEP = Set.of(
            ${javaList(r.where.in, '            ')});
` : `    static final String KEEP = ${javaString(r.where.in[0] ?? '')};
`) : ''}${named ? roleTable(s) + '\n' : ''}    static final int LIMIT = ${limit};

    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private static final ObjectMapper JSON = new ObjectMapper();

    private EntraQuery() {
    }

${r.each ? `    /**\n${GRANTS_NOTE}\n     */\n` : ''}    public static List<JsonNode> run(final String token) throws IOException, InterruptedException {
        final Map<String, JsonNode> out = new LinkedHashMap<>();
        read(PATH, token, out);
${r.each ? `        for (final String id : List.copyOf(out.keySet())) {
            read(BELOW.replace("{id}", id), token, out);
        }
` : ''}        return out.values().stream().limit(LIMIT).toList();
    }

    /** Adds every item of a list, page by page, under its ID. */
    private static void read(final String path, final String token, final Map<String, JsonNode> out)
            throws IOException, InterruptedException {
        String next = GRAPH + path;
        while (next != null && out.size() < LIMIT) {
            final JsonNode page = send(HttpRequest.newBuilder(URI.create(next)).timeout(TIMEOUT)
                    .header("Authorization", "Bearer " + token)
                    .header("ConsistencyLevel", "eventual").build());
            for (final JsonNode item : page.path("value")) {
                if (item.hasNonNull("id")${keep}) {
                    out.putIfAbsent(item.path("id").asText(), item);
                }
            }
            next = page.path("@odata.nextLink").asText(null);
        }
    }

    /** The application's own token; keep it for the time it is valid (about an hour). */
    public static String token() throws IOException, InterruptedException {
        final String form = "grant_type=client_credentials&scope=" + encode("https://graph.microsoft.com/.default")
                + "&client_id=" + encode(System.getenv("ENTRA_CLIENT_ID"))
                + "&client_secret=" + encode(System.getenv("ENTRA_CLIENT_SECRET"));
        return send(HttpRequest.newBuilder(URI.create("https://login.microsoftonline.com/"
                        + System.getenv("ENTRA_TENANT_ID") + "/oauth2/v2.0/token")).timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build()).path("access_token").asText();
    }

    private static JsonNode send(final HttpRequest request) throws IOException, InterruptedException {
        final HttpResponse<String> r = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            // 429: too many requests; wait as long as the Retry-After header says
            throw new IOException(request.uri().getPath() + " answered " + r.statusCode() + ": " + r.body());
        }
        return JSON.readTree(r.body());
    }

    private static String encode(final String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public static void main(final String[] args) throws IOException, InterruptedException {
        for (final JsonNode item : run(token())) {
            System.out.println(${named ? 'FEATURES.getOrDefault(item.path("appRoleId").asText(), item.path("appRoleId").asText())' : 'item'});
        }
    }
}
`;
}

/** Quotes for a shell. */
function sq(v: string): string {
  return `'${v.replace(/'/g, `'\\''`)}'`;
}

/** A shell script: the token, then the request. jq picks out what Graph itself cannot filter. */
export function curlCode(q: Exclude<GraphQuery, { kind: 'has' }>, s: GraphSchema, limit: number): string {
  const r = toRequest(q, s, limit)!;
  const keep = r.where
    ? `.value[] | select(.${r.where.property} | IN(${r.where.in.map((v) => JSON.stringify(v)).join(', ')}))`
      + (q.kind === 'features' ? ` | ${JSON.stringify(Object.fromEntries(s.features.map((f) => [f.id, f.value])))}[.appRoleId]`
        : ' | {principalId, principalDisplayName}')
    : '.value[]';
  return `#!/usr/bin/env bash
# ${describe(q)}
# Generated by the InsureDirectory query builder. Needs curl and jq. Reads the first page of results only.
${credentialsNote(q).replace(/^\/\//gm, '#')}
set -euo pipefail

# The secret goes in on standard input, so it does not show in the process list.
token=$(printf '%s' "$ENTRA_CLIENT_SECRET" | curl -sS --fail-with-body \\
  --data-urlencode client_secret@- --data-urlencode "client_id=$ENTRA_CLIENT_ID" \\
  -d grant_type=client_credentials --data-urlencode scope=https://graph.microsoft.com/.default \\
  "https://login.microsoftonline.com/$ENTRA_TENANT_ID/oauth2/v2.0/token" | jq -r .access_token)

graph() {
  curl -sS --fail-with-body -H @- -H 'ConsistencyLevel: eventual' "${GRAPH}$1" <<<"Authorization: Bearer $token"
}

` + (r.each ? `# The direct memberships are the grants; then everything below each. Transitive memberships would also name the
# accounts above a grant, which the person was not given.
granted=$(graph ${sq(r.path)})
jq -c '.value[]' <<<"$granted"
for id in $(jq -r '.value[].id' <<<"$granted"); do
  graph ${sq(r.each).replace('{id}', `'"$id"'`)} | jq -c '.value[]'
done
` : `graph ${sq(r.path)} \\
  | jq -c ${sq(keep)}
`);
}

export function code(q: GraphQuery, s: GraphSchema, limit: number, flavour: Flavour): string {
  if (q.kind === 'has') return tokenCode(q.role, s);
  return flavour === 'sdk' ? sdkCode(q, s, limit) : flavour === 'http' ? httpCode(q, s, limit) : curlCode(q, s, limit);
}
