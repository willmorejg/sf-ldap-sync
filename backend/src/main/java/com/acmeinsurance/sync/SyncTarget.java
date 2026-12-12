package com.acmeinsurance.sync;

import java.util.List;
import java.util.Map;

import com.acmeinsurance.sync.core.AccountTreePlanner;
import com.acmeinsurance.sync.core.CsvRowMapper;
import com.acmeinsurance.sync.core.PersonSpec;
import com.acmeinsurance.sync.core.SyncReport;

/**
 * The directory the sync writes to: OpenLDAP or Microsoft Entra ID, picked by DIRECTORY ({@link SyncTargetProducer}).
 * What the sources say (queries, mapping, the account tree, CSV rows) is worked out before it gets here; a target
 * compares that with the directory and changes it. Both targets follow the same rules: a source changes only what it
 * owns (acmeSource), the safety guard limits removals, agents are locked and never deleted, and dry-run writes nothing.
 */
public interface SyncTarget {

    /** Takes the rows of one CSV file; what the file's rows share is read once. */
    PeopleFeed csvFeed(String userType, SyncReport report);

    /** One Salesforce run: first the accounts, then the agents, who are granted some of them. */
    SalesforceRun salesforceRun(SyncReport report);

    /** Writes the people of a CSV file, row by row. */
    interface PeopleFeed {

        /**
         * Creates, updates or locks one person and counts the outcome. An entry the feed may not touch is an error
         * in the report.
         *
         * @throws IllegalArgumentException for a feature or account reference that means nothing
         * @throws SyncTargetException      when the directory refuses the change
         */
        void write(CsvRowMapper.Row row);
    }

    /** Writes one Salesforce run. A record the directory refuses is an error in the report; the rest goes on. */
    interface SalesforceRun {

        /**
         * Creates, moves, renames and updates the planned accounts, then deletes the owned ones Salesforce no longer
         * has (within the safety limit).
         *
         * @param sourceRows rows Salesforce returned, for the safety guard
         */
        void accounts(AccountTreePlanner.Plan plan, int sourceRows);

        /** Salesforce ID to the reference a grant uses (a DN, or a group ID), for every account in the directory. */
        Map<String, String> accountIndex();

        /** Writes the agents, then locks the owned ones Salesforce no longer lists (within the safety limit). */
        void agents(List<PersonSpec> people, int sourceRows);
    }
}
