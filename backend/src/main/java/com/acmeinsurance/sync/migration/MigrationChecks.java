package com.acmeinsurance.sync.migration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import com.acmeinsurance.sync.migration.MigrationReport.Finding;

/**
 * The rules of the migration report. In Entra a person signs in with a code sent to their email address, so each
 * needs an address that receives mail and that nobody else has; the uid becomes the sign-in name, which must be
 * unique too once characters Entra refuses are replaced.
 */
final class MigrationChecks {

    static final String NO_EMAIL = "no-email";
    static final String INVALID_EMAIL = "invalid-email";
    static final String UNDELIVERABLE_EMAIL = "undeliverable-email";
    static final String SHARED_EMAIL = "shared-email";
    static final String EMAIL_IN_ENTRA = "email-in-entra";
    static final String NAME_CLASH = "name-clash";
    static final String OTHER_KIND_IN_ENTRA = "other-kind-in-entra";
    static final String SEVERAL_EMAILS = "several-emails";
    static final String UNKNOWN_FEATURE = "unknown-feature";

    private static final Pattern EMAIL = Pattern.compile("[^\\s@]++@[^\\s@.]++(?:\\.[^\\s@.]++)++");
    /** Names nobody can own (RFC 2606 and 6761) and names of local networks: no mail arrives there. */
    private static final Pattern NO_MAIL_DOMAIN = Pattern.compile(
            "(.*\\.)?(example(\\.(com|net|org))?|test|invalid|localhost|localdomain|local)");
    private static final String SEPARATOR = ", ";

    /** A person in OpenLDAP, as far as the report needs. */
    record LdapPerson(String uid, String name, String kind, List<String> emails, String source, boolean disabled,
                      List<String> features, int accounts, int policies) {
    }

    /** A user in Entra. emails holds every address Entra knows them by; uid and kind are null for one not ours. */
    record EntraPerson(String uid, String signInName, String kind, Collection<String> emails) {

        private String label() {
            return uid == null ? signInName : uid;
        }
    }

    private final UnaryOperator<String> signInName;
    private final Predicate<String> knownFeature;
    private final Map<String, Set<String>> ldapByEmail = new HashMap<>();
    private final Map<String, Set<String>> ldapByName = new HashMap<>();
    private final Map<String, EntraPerson> entraByUid = new HashMap<>();
    private final Map<String, EntraPerson> entraByName = new HashMap<>();
    private final Map<String, EntraPerson> entraByEmail = new HashMap<>();

    /**
     * @param signInName   the sign-in name Entra would give a uid
     * @param knownFeature whether a feature DN has an app role in Entra
     */
    MigrationChecks(final List<LdapPerson> ldap, final List<EntraPerson> entra,
                    final UnaryOperator<String> signInName, final Predicate<String> knownFeature) {
        this.signInName = signInName;
        this.knownFeature = knownFeature;
        for (final LdapPerson p : ldap) {
            if (!p.emails().isEmpty()) {
                ldapByEmail.computeIfAbsent(key(p.emails().getFirst()), k -> new TreeSet<>()).add(p.uid());
            }
            ldapByName.computeIfAbsent(name(p.uid()), k -> new TreeSet<>()).add(p.uid());
        }
        for (final EntraPerson p : entra) {
            if (p.uid() != null) {
                entraByUid.put(key(p.uid()), p);
            }
            entraByName.put(key(p.signInName()), p);
            p.emails().forEach(e -> entraByEmail.putIfAbsent(key(e), p));
        }
    }

    MigrationReport.Person check(final LdapPerson p) {
        final EntraPerson same = entraByUid.get(key(p.uid()));
        final List<Finding> problems = new ArrayList<>();
        email(p, problems);
        name(p, problems);
        if (same != null && !p.kind().equals(same.kind())) {
            problems.add(new Finding(OTHER_KIND_IN_ENTRA, "Entra already has the uid " + p.uid() + ", as "
                    + (same.kind() == null ? "someone without a user type" : "user type " + same.kind())));
        }
        return new MigrationReport.Person(p.uid(), p.name(), p.kind(),
                p.emails().isEmpty() ? null : p.emails().getFirst(), p.source(), p.disabled(), same != null,
                p.accounts(), p.features().size(), p.policies(), problems, notes(p));
    }

    private void email(final LdapPerson p, final List<Finding> problems) {
        if (p.emails().isEmpty()) {
            problems.add(new Finding(NO_EMAIL, "No email address, so there is nowhere to send a sign-in code"));
            return;
        }
        final String email = key(p.emails().getFirst());
        if (NO_MAIL_DOMAIN.matcher(email.substring(email.lastIndexOf('@') + 1)).matches()) {
            problems.add(new Finding(UNDELIVERABLE_EMAIL,
                    "No mail arrives at this address (a placeholder or local domain), so no sign-in code would"));
        } else if (!EMAIL.matcher(email).matches()) {
            problems.add(new Finding(INVALID_EMAIL, "This is not a complete email address"));
        }
        final String others = others(ldapByEmail.get(email), p.uid());
        if (!others.isEmpty()) {
            problems.add(new Finding(SHARED_EMAIL, "Also the address of " + others
                    + "; in Entra each person needs their own"));
        }
        final EntraPerson holder = entraByEmail.get(email);
        if (holder != null && !p.uid().equalsIgnoreCase(holder.uid())) {
            problems.add(new Finding(EMAIL_IN_ENTRA, "In Entra this is already the address of " + holder.label()));
        }
    }

    private void name(final LdapPerson p, final List<Finding> problems) {
        final String name = name(p.uid());
        final String others = others(ldapByName.get(name), p.uid());
        final EntraPerson holder = entraByName.get(name);
        if (!others.isEmpty()) {
            problems.add(new Finding(NAME_CLASH, "Entra would give " + others + " the same sign-in name, " + name));
        } else if (holder != null && !p.uid().equalsIgnoreCase(holder.uid())) {
            problems.add(new Finding(NAME_CLASH, "In Entra the sign-in name " + name + " already belongs to "
                    + (holder.uid() == null ? "a user without a uid" : holder.uid())));
        }
    }

    private List<Finding> notes(final LdapPerson p) {
        final List<Finding> notes = new ArrayList<>();
        if (p.emails().size() > 1) {
            notes.add(new Finding(SEVERAL_EMAILS, "Has " + p.emails().size()
                    + " email addresses; Entra keeps one, the first"));
        }
        for (final String f : p.features()) {
            if (!knownFeature.test(f)) {
                notes.add(new Finding(UNKNOWN_FEATURE, "Entra has no app role for " + f
                        + ", so this grant would be lost"));
            }
        }
        return notes;
    }

    private static String others(final Set<String> uids, final String self) {
        return String.join(SEPARATOR, uids.stream().filter(u -> !u.equals(self)).toList());
    }

    private String name(final String uid) {
        return key(signInName.apply(uid));
    }

    private static String key(final String s) {
        return s.trim().toLowerCase(Locale.ROOT);
    }
}
