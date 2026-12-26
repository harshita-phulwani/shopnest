package com.shopnest.approval;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

/** Reviewers work Monday to Saturday, 9 am to 9 pm IST, except on configured holidays. */
public class BusinessHours {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalTime OPEN = LocalTime.of(9, 0);
    private static final LocalTime CLOSE = LocalTime.of(21, 0);
    private final Set<LocalDate> holidays;

    public BusinessHours(Set<LocalDate> holidays) {
        this.holidays = holidays;
    }

    private boolean staffed(LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(day);
    }

    /** The start of the next review period, or null when reviewers are working now. */
    public Instant nextOpening(Instant now) {
        ZonedDateTime local = now.atZone(IST);
        LocalDate day = local.toLocalDate();
        if (staffed(day) && local.toLocalTime().isBefore(OPEN)) {
            return day.atTime(OPEN).atZone(IST).toInstant();
        }
        if (staffed(day) && local.toLocalTime().isBefore(CLOSE)) {
            return null;
        }
        do {
            day = day.plusDays(1);
        } while (!staffed(day));
        return day.atTime(OPEN).atZone(IST).toInstant();
    }
}
