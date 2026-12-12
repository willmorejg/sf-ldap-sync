package com.acmeinsurance.sync.csv;

import static com.acmeinsurance.common.Constants.CSV_FOLDER_INTERNAL;
import static com.acmeinsurance.common.Constants.CSV_FOLDER_MEMBERS;
import static com.acmeinsurance.common.Constants.CSV_FOLDER_OTHER;
import static com.acmeinsurance.common.Constants.USER_TYPE_INTERNAL;
import static com.acmeinsurance.common.Constants.USER_TYPE_MEMBER;
import static com.acmeinsurance.common.Constants.USER_TYPE_OTHER;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.jboss.logging.Logger;

import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.SyncTargetException;
import com.acmeinsurance.sync.core.CsvRowMapper;
import com.acmeinsurance.sync.core.SyncReport;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Named;

/**
 * Loads people who are not in Salesforce (home office staff, members/insureds and
 * other users) from CSV files dropped into inbox/internal, inbox/members or
 * inbox/other. Rows are upserts: a file can be re-dropped safely. A row with
 * active=false locks the entry; rows are never deleted. All three feeds write
 * acmeSource=csv. {@link SyncTarget} is the directory in use.
 *
 * <p>Grants follow the user types in docs/LDAP_Schema_Definition.md: internal users
 * hold features (primary) and accounts (scope); members hold only policy
 * numbers; other users may hold any of the three.
 *
 * <p>This is the stand-in feed until those sources get their own routes (for
 * example Entra ID for staff, or the policy system for members).
 */
@ApplicationScoped
@Named("csvIntake")
public class CsvIntakeService {

    /** Separates folder and file name. */
    private static final String PATH_SEPARATOR = "/";

    private static final Logger LOG = Logger.getLogger(CsvIntakeService.class);

    private final SyncTarget target;

    public CsvIntakeService(final SyncTarget target) {
        this.target = target;
    }

    /**
     * @param fileName path relative to the inbox, e.g. {@code members/2026-11-18.csv};
     *                 the folder decides the user type
     * @throws IllegalStateException if any row failed, so Camel moves the file to .failed
     */
    public Map<String, Object> load(final InputStream in, final String fileName) throws IOException {
        final String type = fileName.replace('\\', '/').split(PATH_SEPARATOR)[0];
        final SyncReport r = new SyncReport("csv " + fileName);
        final SyncTarget.PeopleFeed feed = target.csvFeed(userType(type), r);

        final CSVFormat format = CSVFormat.DEFAULT.builder()
                .setHeader().setSkipHeaderRecord(true).setTrim(true).setIgnoreEmptyLines(true).get();
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8);
             CSVParser parser = format.parse(reader)) {
            final Map<String, String> header = CsvRowMapper.canonicalHeader(parser.getHeaderNames());
            for (final CSVRecord rec : parser) {
                final String line = "line " + (rec.getRecordNumber() + 1);
                try {
                    feed.write(row(header, rec, type));
                } catch (final SyncTargetException | IllegalArgumentException e) {
                    r.error(line + ": " + e.getMessage());
                }
            }
        }
        r.finish();
        LOG.info(r);
        if (r.hasErrors()) {
            throw new IllegalStateException("CSV " + fileName + " finished with errors (good rows were applied): "
                    + r.toMap());
        }
        return r.toMap();
    }

    /**
     * One row, with its columns under their canonical names.
     *
     * @param header the file's column names to their canonical names
     */
    private static CsvRowMapper.Row row(final Map<String, String> header, final CSVRecord rec, final String type) {
        final Map<String, String> row = new LinkedHashMap<>();
        header.forEach((col, canonical) -> row.put(canonical, rec.isSet(col) ? rec.get(col) : ""));
        final CsvRowMapper.Row mapped = CsvRowMapper.map(row);
        checkAllowed(type, mapped);
        return mapped;
    }

    private static String userType(final String folder) {
        return switch (folder) {
            case CSV_FOLDER_INTERNAL -> USER_TYPE_INTERNAL;
            case CSV_FOLDER_MEMBERS -> USER_TYPE_MEMBER;
            case CSV_FOLDER_OTHER -> USER_TYPE_OTHER;
            default -> throw new IllegalArgumentException("Put CSV files in internal/, members/ or other/ "
                    + "(agents come from Salesforce), not '" + folder + "'");
        };
    }

    /** Members hold policy numbers only; internal users have no policy grants. */
    private static void checkAllowed(final String type, final CsvRowMapper.Row row) {
        if (CSV_FOLDER_MEMBERS.equals(type) && (row.accountRefs() != null && !row.accountRefs().isEmpty()
                || row.featureRefs() != null && !row.featureRefs().isEmpty())) {
            throw new IllegalArgumentException("members hold policy numbers only, not account or feature grants");
        }
        if (CSV_FOLDER_INTERNAL.equals(type) && row.spec().policyNumbers() != null
                && !row.spec().policyNumbers().isEmpty()) {
            throw new IllegalArgumentException("internal users do not hold policy numbers");
        }
    }
}
