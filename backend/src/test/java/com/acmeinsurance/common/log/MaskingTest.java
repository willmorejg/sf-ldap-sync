package com.acmeinsurance.common.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

final class MaskingTest {

    private static final String JWT = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl";
    private final Masking masking = new Masking(new ObjectMapper(), List.of("SSN"));

    @Test
    void jsonFieldsWithSecretNamesAreMaskedAtAnyDepth() {
        assertEquals("{\"uid\":\"a\",\"userPassword\":\"****\",\"passwordReset\":true,"
                + "\"tokens\":{\"id\":\"****\",\"n\":3},\"list\":[{\"client_secret\":\"****\"}],"
                + "\"token_type\":\"Bearer\",\"token_endpoint\":\"http://x/oauth2/token\",\"ssn\":\"****\"}",
                masking.body("application/json; charset=UTF-8", "{\"uid\":\"a\",\"userPassword\":\"p\","
                        + "\"passwordReset\":true,\"tokens\":{\"id\":\"t\",\"n\":3},"
                        + "\"list\":[{\"client_secret\":\"s\"}],"
                        + "\"token_type\":\"Bearer\",\"token_endpoint\":\"http://x/oauth2/token\",\"ssn\":\"123\"}"));
        assertEquals("{\"note\":\"****\"}", masking.body("application/problem+json", "{\"note\":\"" + JWT + "\"}"));
    }

    @Test
    void formsAndQueriesMaskTheirValuesOnly() {
        assertEquals("grant_type=authorization_code&code=****&code_verifier=****&redirect_uri=http%3A%2F%2Fx",
                masking.body("application/x-www-form-urlencoded",
                        "grant_type=authorization_code&code=abc&code_verifier=def&redirect_uri=http%3A%2F%2Fx"));
        assertEquals("/auth/callback?code=****&state=s1", masking.url("/auth/callback?code=c1&state=s1"));
        assertEquals("/x?new%5Fpassword=****&flag", masking.url("/x?new%5Fpassword=p&flag"));
        assertEquals("/oauth2/jwks", masking.url("/oauth2/jwks"));
    }

    @Test
    void textMasksPairsJwtsAndSchemeCredentials() {
        assertEquals("user=a password=**** \"apiKey\": \"****\" Bearer **** and ****",
                masking.body("text/plain", "user=a password=hunter2 \"apiKey\": \"k1\" Bearer abc.def and " + JWT));
        assertEquals("not json {password=****", masking.body("application/json", "not json {password=x"));
    }

    @Test
    void contentTypesAreSortedIntoTextAndBinary() {
        for (final String t : List.of("text/csv", "application/json", "application/jwk-set+json",
                "application/x-www-form-urlencoded", "application/xml", "image/svg+xml", "application/yaml")) {
            assertTrue(Masking.isText(t), t);
        }
        for (final String t : List.of("application/pdf", "application/octet-stream", "image/png",
                "multipart/form-data; boundary=x")) {
            assertFalse(Masking.isText(t), t);
        }
        assertFalse(Masking.isText(null));
        assertTrue(Masking.isHtml("text/html;charset=UTF-8"));
    }

    @Test
    void sanitizeKeepsEveryValueOnOneLine() {
        assertEquals("a\\nb\\r\\tc\\u0000", HttpLog.sanitize("a\nb\r\tc\u0000"));
        assertEquals("plain", HttpLog.sanitize("plain"));
    }

    @Test
    void clientAddressesComeFromForwardedHeadersWithThePeerKept() {
        assertEquals(new ClientAddress("203.0.113.7", "10.0.0.2"),
                ClientAddress.of("203.0.113.7, 10.0.0.1", null, "10.0.0.2"));
        assertEquals(new ClientAddress("2001:db8::1", "10.0.0.2"),
                ClientAddress.of(null, "for=\"[2001:db8::1]:4711\";proto=https, for=10.0.0.1", "10.0.0.2"));
        assertEquals(new ClientAddress("192.0.2.60", "10.0.0.2"),
                ClientAddress.of(null, "proto=http;For=192.0.2.60:8080", "10.0.0.2"));
        final ClientAddress forged = ClientAddress.of("evil\r\nINFO fake line", "for=unknown", "10.0.0.2");
        assertEquals(new ClientAddress("10.0.0.2", "10.0.0.2"), forged);
        assertFalse(forged.forwarded());
        assertEquals("unknown", ClientAddress.of(null, null, null).peer());
        assertNull(ClientAddress.host("_hidden"));
    }

    @Test
    void traceIdsComeFromTraceparentOrAreNew() {
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736",
                TraceIds.from("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));
        for (final String bad : List.of("00-00000000000000000000000000000000-00f067aa0ba902b7-01",
                "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "garbage")) {
            final String id = TraceIds.from(bad);
            assertTrue(id.matches("[0-9a-f]{32}"), id);
            assertFalse(bad.contains(id), id);
        }
        assertTrue(TraceIds.from(null).matches("[0-9a-f]{32}"));
    }
}
