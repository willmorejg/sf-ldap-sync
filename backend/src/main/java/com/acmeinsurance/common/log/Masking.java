package com.acmeinsurance.common.log;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import jakarta.ws.rs.core.MediaType;

/**
 * Hides secrets in what the request log writes: URLs, and JSON, form and text bodies.
 * <ul>
 * <li>A JSON field, form field or query parameter is masked when its name, lower-cased without - _ and ., contains
 * password, passwd, secret, apikey, credential, privatekey or cookie (or a configured extra name), or ends with token
 * or tokens (access_token, refreshToken; not token_endpoint or token_type). In JSON every string under such a field
 * is masked, nested ones too; numbers and booleans are kept (passwordReset: true is not a secret).</li>
 * <li>OAuth's code and code_verifier are masked in URLs and forms.</li>
 * <li>Anywhere, a JWT or the credentials after Bearer or Basic.</li>
 * <li>In plain text, name=value and "name": "value" pairs with such a name.</li>
 * </ul>
 */
public final class Masking {

    public static final String MASK = "****";
    private static final List<String> SENSITIVE = List.of("password", "passwd", "secret", "apikey", "credential",
            "privatekey", "cookie");
    private static final List<String> SENSITIVE_ENDINGS = List.of("token", "tokens");
    /** Masked in URLs and forms only: "code" in a JSON body is usually something else. */
    private static final Set<String> SENSITIVE_PARAMS = Set.of("code", "codeverifier");
    private static final Pattern NOT_ALNUM = Pattern.compile("[^a-z0-9]");
    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_-]{1,8192}+\\.[A-Za-z0-9_-]{1,8192}+"
            + "\\.[A-Za-z0-9_-]{0,8192}+");
    private static final Pattern SCHEME_CREDENTIALS =
            Pattern.compile("\\b((?i:Bearer|Basic))\\s{1,5}+[A-Za-z0-9._~+/-]{1,8192}+=*+");
    /** name=value or "name": "value" in free text; the name is checked in code. */
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(\"?)([A-Za-z][A-Za-z0-9_.-]{0,63}+)\\1\\s{0,5}+[:=]\\s{0,5}+"
            + "(\"[^\"\\r\\n]{0,4096}+\"|[^\\s,;&\"]{1,4096}+)");
    private static final String JSON = "json";
    private static final String TEXT_PREFIX = "text/";
    private static final String XML_SUFFIX = "+xml";
    private static final String YAML = "yaml";
    private static final String JAVASCRIPT = "javascript";

    private final ObjectMapper mapper;
    private final List<String> sensitiveNames;

    public Masking(final ObjectMapper mapper, final List<String> extraKeys) {
        this.mapper = mapper;
        final List<String> s = new ArrayList<>(SENSITIVE);
        extraKeys.stream().map(Masking::normalize).filter(k -> !k.isEmpty()).forEach(s::add);
        this.sensitiveNames = List.copyOf(s);
    }

    /** A request URI (path and query) with secrets in the query masked. */
    public String url(final String uri) {
        final int q = uri.indexOf('?');
        return q < 0 ? credentials(uri) : credentials(uri.substring(0, q)) + "?" + params(uri.substring(q + 1));
    }

    /** A body of the given content type, masked. Callers check {@link #isText} first. */
    public String body(final String contentType, final String body) {
        final String type = mediaType(contentType);
        if (isJson(type)) {
            return json(body);
        }
        if (MediaType.APPLICATION_FORM_URLENCODED.equals(type)) {
            return params(body);
        }
        return text(body);
    }

    /** True for bodies worth logging as text: text/*, JSON, forms, XML, YAML, JavaScript. */
    public static boolean isText(final String contentType) {
        final String type = mediaType(contentType);
        return type.startsWith(TEXT_PREFIX) || type.endsWith(JSON) || type.endsWith(XML_SUFFIX)
                || MediaType.APPLICATION_XML.equals(type) || MediaType.APPLICATION_FORM_URLENCODED.equals(type)
                || type.endsWith(YAML) || type.endsWith(JAVASCRIPT);
    }

    public static boolean isJson(final String contentType) {
        return mediaType(contentType).endsWith(JSON);
    }

    public static boolean isHtml(final String contentType) {
        return MediaType.TEXT_HTML.equals(mediaType(contentType));
    }

    /** The type/subtype, lower-cased, without parameters; empty for null. */
    static String mediaType(final String contentType) {
        if (contentType == null) {
            return "";
        }
        final int semi = contentType.indexOf(';');
        return (semi < 0 ? contentType : contentType.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
    }

    /** a=1&password=x: values of sensitive names masked; the rest kept as sent (still URL-encoded). */
    String params(final String raw) {
        final StringJoiner out = new StringJoiner("&");
        for (final String pair : raw.split("&", -1)) {
            final int eq = pair.indexOf('=');
            if (eq >= 0 && sensitive(decode(pair.substring(0, eq)), true)) {
                out.add(pair.substring(0, eq + 1) + MASK);
            } else {
                out.add(pair);
            }
        }
        return credentials(out.toString());
    }

    String json(final String body) {
        try {
            final JsonNode tree = mapper.readTree(body);
            return tree == null ? text(body) : mapper.writeValueAsString(mask(tree, false));
        } catch (final JsonProcessingException _) {
            return text(body);
        }
    }

    private JsonNode mask(final JsonNode node, final boolean secret) {
        if (node instanceof final ObjectNode o) {
            final List<String> names = new ArrayList<>();
            o.fieldNames().forEachRemaining(names::add);
            for (final String name : names) {
                o.set(name, mask(o.get(name), secret || sensitive(name, false)));
            }
        } else if (node instanceof final ArrayNode a) {
            for (int i = 0; i < a.size(); i++) {
                a.set(i, mask(a.get(i), secret));
            }
        } else if (node.isTextual()) {
            return TextNode.valueOf(secret ? MASK : credentials(node.asText()));
        }
        return node;
    }

    /** Free text: sensitive name=value pairs, JWTs and Bearer/Basic credentials. */
    String text(final String body) {
        final Matcher m = KEY_VALUE.matcher(body);
        final StringBuilder out = new StringBuilder(body.length());
        while (m.find()) {
            final String replacement = sensitive(m.group(2), false)
                    ? body.substring(m.start(), m.start(3)) + quoted(m.group(3))
                    : m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return credentials(out.toString());
    }

    private static String quoted(final String value) {
        return value.startsWith("\"") ? "\"" + MASK + "\"" : MASK;
    }

    /** JWTs and the credentials of an Authorization-style value. */
    static String credentials(final String s) {
        final String noJwt = JWT.matcher(s).replaceAll(MASK);
        return SCHEME_CREDENTIALS.matcher(noJwt).replaceAll("$1 " + MASK);
    }

    boolean sensitive(final String name, final boolean param) {
        final String n = normalize(name);
        if (param && SENSITIVE_PARAMS.contains(n)) {
            return true;
        }
        for (final String s : sensitiveNames) {
            if (n.contains(s)) {
                return true;
            }
        }
        for (final String s : SENSITIVE_ENDINGS) {
            if (n.endsWith(s)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(final String name) {
        return NOT_ALNUM.matcher(name.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    private static String decode(final String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (final IllegalArgumentException _) {
            return s;
        }
    }
}
