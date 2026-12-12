package com.acmeinsurance.sync.migration;

import java.util.List;

/**
 * What copying OpenLDAP to Entra ID would meet, as JSON. Nothing is written to make it.
 *
 * @param entraChecked false when the tenant is not set up (no ENTRA_* values): only OpenLDAP was looked at
 * @param total        people in OpenLDAP
 * @param ready        those without a problem
 */
public record MigrationReport(String generated, boolean entraChecked, int total, int ready, List<Accounts> accounts,
                              List<Person> people) {

    /** How many accounts of one kind each directory holds; entra is null when it was not checked. */
    public record Accounts(String kind, int ldap, Integer entra) {
    }

    /**
     * One person in OpenLDAP.
     *
     * @param disabled locked until unlocked, or deactivated by their source: they would arrive disabled
     * @param inEntra  Entra already has this uid
     * @param problems what stops them signing in, or stops the copy
     * @param notes    what would change on the way, without stopping anything
     */
    public record Person(String uid, String name, String kind, String email, String source, boolean disabled,
                         boolean inEntra, int accounts, int features, int policies, List<Finding> problems,
                         List<Finding> notes) {
    }

    /** A code for programs and a sentence for people. */
    public record Finding(String code, String message) {
    }
}
