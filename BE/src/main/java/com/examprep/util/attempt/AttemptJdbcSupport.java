package com.examprep.util.attempt;

import javax.sql.DataSource;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Shared JDBC helpers for PostgreSQL array parameters and UTC timestamp reads.
 */
public final class AttemptJdbcSupport {

    private AttemptJdbcSupport() {
    }

    public static Calendar utcCalendar() {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    }

    public static boolean isPostgreSql(DataSource ds) {
        if (ds == null) {
            return false;
        }
        try (Connection conn = ds.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            return product != null && product.toLowerCase(Locale.ROOT).contains("postgres");
        } catch (Exception ex) {
            return false;
        }
    }

    public static void freeArrays(Array... arrays) {
        for (Array array : arrays) {
            if (array != null) {
                try {
                    array.free();
                } catch (SQLException ignored) {
                }
            }
        }
    }
}
