package dev.ex5.carkit.comfort;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/** 0.9.0: a calendar day in the car's time zone, as a number (20260131); a new one begins at local midnight. */
final class ComfortDay {
    private ComfortDay() {}

    static int of(long at, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz, Locale.US);
        c.setTimeInMillis(at);
        return c.get(Calendar.YEAR) * 10_000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }
}
