package com.shopnest.common;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.JdbcTemplate;

public final class Times {
    private Times() {}

    public static OffsetDateTime db(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    public static Instant get(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    /** Wall time from the database, read when called. Application clocks never decide money. */
    public static Instant now(JdbcTemplate db) {
        return db.queryForObject("SELECT clock_timestamp()", (rs, i) -> rs.getTimestamp(1).toInstant());
    }
}
