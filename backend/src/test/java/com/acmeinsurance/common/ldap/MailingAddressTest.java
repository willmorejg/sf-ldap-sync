package com.acmeinsurance.common.ldap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

final class MailingAddressTest {

    @Test
    void zipCodesTakeTheDirectorysForm() {
        assertEquals("43215", MailingAddress.postalCode(" 43215 "));
        assertEquals("43215-1234", MailingAddress.postalCode("43215-1234"));
        assertEquals("43215-1234", MailingAddress.postalCode("432151234"));
        assertEquals("43215-1234", MailingAddress.postalCode("43215 - 1234"));
        assertNull(MailingAddress.postalCode("  "));
        for (final String bad : List.of("4321", "43215-12", "ABCDE", "43215-12345", "1234567890")) {
            assertThrows(IllegalArgumentException.class, () -> MailingAddress.postalCode(bad), bad);
        }
    }

    @Test
    void twoLetterStatesAreCapitalisedAndOthersKept() {
        assertEquals("OH", MailingAddress.state(" oh "));
        assertEquals("Ohio", MailingAddress.state("Ohio"));
        assertNull(MailingAddress.state(""));
    }

    @Test
    void aMultiLineStreetBecomesLinesOneAndTwo() {
        assertArrayEquals(new String[] {"12 Elm Street", null}, MailingAddress.lines("12 Elm Street"));
        assertArrayEquals(new String[] {"12 Elm Street", "Apt 4B, Rear entrance"},
                MailingAddress.lines("12 Elm Street\r\nApt 4B\n\nRear entrance\n"));
        assertArrayEquals(new String[] {null, null}, MailingAddress.lines(null));
    }

    @Test
    void normalizeOwnsLineTwoWithTheStreetUnlessItIsGivenApart() {
        final Map<String, List<String>> sf = new LinkedHashMap<>();
        sf.put("street", List.of("12 Elm Street"));
        sf.put("st", List.of("oh"));
        sf.put("postalCode", List.of("432151234"));
        MailingAddress.normalize(sf);
        assertEquals(List.of(), sf.get("acmeAddressLine2")); // one line: line 2 is removed
        assertEquals(List.of("OH"), sf.get("st"));
        assertEquals(List.of("43215-1234"), sf.get("postalCode"));

        final Map<String, List<String>> csv = new LinkedHashMap<>();
        csv.put("street", List.of("12 Elm Street"));
        csv.put("acmeAddressLine2", List.of(" Apt 4B "));
        MailingAddress.normalize(csv);
        assertEquals(List.of("Apt 4B"), csv.get("acmeAddressLine2"));

        final Map<String, List<String>> none = new LinkedHashMap<>();
        none.put("mail", List.of("a@example.com"));
        MailingAddress.normalize(none);
        assertEquals(Map.of("mail", List.of("a@example.com")), none); // no address columns: nothing added
    }
}
