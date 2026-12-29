package com.veera.mv3;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CalendarHelper {
    private static final long FORTY_EIGHT_HOURS_MS = 48L * 60L * 60L * 1000L;
    private static final int MAX_EVENTS = 8;

    private CalendarHelper() {}

    public static boolean hasReadPermission(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasWritePermission(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    public static String getLinkedCalendarLabel(Context ctx) {
        if (!hasReadPermission(ctx) || !hasWritePermission(ctx)) {
            return null;
        }
        String[] proj = new String[] {
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.IS_PRIMARY,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        };
        String fallback = null;
        Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    CalendarContract.Calendars.CONTENT_URI,
                    proj,
                    CalendarContract.Calendars.VISIBLE + " = 1",
                    null,
                    null
            );
            while (cur != null && cur.moveToNext()) {
                String acctName = cur.getString(1);
                String acctType = cur.getString(2);
                int isPrimary = cur.getInt(3);
                int access = cur.getInt(4);
                if (access < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue;
                String label = (acctName != null && !acctName.trim().isEmpty())
                        ? acctName.trim()
                        : "Device calendar";
                if (isPrimary == 1 && "com.google".equals(acctType)) {
                    return label;
                }
                if ("com.google".equals(acctType) && fallback == null) {
                    fallback = label;
                } else if (fallback == null) {
                    fallback = label;
                }
            }
        } catch (Exception ignored) {} finally {
            if (cur != null) cur.close();
        }
        return fallback;
    }

    public static boolean hasTimeExpression(String text) {
        if (text == null) return false;
        return Pattern.compile("\\b(till|until|by|at|from)\\s+\\d{1,2}(?::\\d{2})?\\s*(am|pm)?\\b",
                Pattern.CASE_INSENSITIVE).matcher(text).find();
    }

    public static String getUpcomingScheduleSummary(Context ctx) {
        if (!hasReadPermission(ctx)) return "";
        long now = System.currentTimeMillis();
        long end = now + FORTY_EIGHT_HOURS_MS;

        String[] proj = new String[] {
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END
        };

        Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(builder, now);
        ContentUris.appendId(builder, end);

        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("EEE h:mm a", Locale.US);
        Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    builder.build(),
                    proj,
                    null,
                    null,
                    CalendarContract.Instances.BEGIN + " ASC"
            );
            int count = 0;
            while (cur != null && cur.moveToNext() && count < MAX_EVENTS) {
                String title = cur.getString(0);
                long begin = cur.getLong(1);
                long finish = cur.getLong(2);
                if (title == null || title.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append("- ")
                        .append(title.trim())
                        .append(" (")
                        .append(fmt.format(new Date(begin)))
                        .append(" to ")
                        .append(fmt.format(new Date(finish)))
                        .append(")");
                count++;
            }
        } catch (Exception e) {
            CallLogBus.log("[CAL READ ERR] " + e.getMessage());
        } finally {
            if (cur != null) cur.close();
        }
        return sb.toString();
    }

    public static String writeEventFromText(Context ctx, String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return null;
        if (!hasWritePermission(ctx)) {
            return null;
        }
        long calendarId = findWritableCalendarId(ctx);
        if (calendarId < 0) {
            CallLogBus.log("[CAL] No writable Google/local calendar found on device.");
            return null;
        }

        long[] range = parseTimeRange(rawText);
        long startMs = range[0];
        long endMs = range[1];
        String cleanTitle = extractEventTitle(rawText);

        try {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(CalendarContract.Events.CALENDAR_ID, calendarId);
            values.put(CalendarContract.Events.TITLE, cleanTitle);
            values.put(CalendarContract.Events.DESCRIPTION, "Added by MV3: " + rawText.trim());
            values.put(CalendarContract.Events.DTSTART, startMs);
            values.put(CalendarContract.Events.DTEND, endMs);
            values.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
            values.put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_BUSY);

            Uri inserted = cr.insert(CalendarContract.Events.CONTENT_URI, values);
            if (inserted != null) {
                ReminderReceiver.scheduleReminder(ctx, cleanTitle, startMs);
                SimpleDateFormat fmt = new SimpleDateFormat("EEE h:mm a", Locale.US);
                String msg = "\"" + cleanTitle + "\" (" + fmt.format(new Date(startMs))
                        + " -> " + fmt.format(new Date(endMs)) + ")";
                CallLogBus.log("[CAL ADDED] " + msg);
                return msg;
            }
        } catch (Exception e) {
            CallLogBus.log("[CAL WRITE ERR] " + e.getMessage());
        }
        return null;
    }

    public static String rescheduleEventByTitle(Context ctx, String titleQuery, String newTimeText) {
        if (!hasReadPermission(ctx) || !hasWritePermission(ctx)) return null;
        String q = titleQuery == null ? "" : titleQuery.trim().toLowerCase(Locale.US);
        if (q.isEmpty() || newTimeText == null || newTimeText.trim().isEmpty()) return null;

        long now = System.currentTimeMillis();
        long endSearch = now + 7L * 24L * 60L * 60L * 1000L;
        String[] proj = new String[] {
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END
        };
        Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(builder, now);
        ContentUris.appendId(builder, endSearch);

        long matchedEventId = -1L;
        String matchedTitle = null;
        long durationMs = 60L * 60L * 1000L;
        Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    builder.build(),
                    proj,
                    null,
                    null,
                    CalendarContract.Instances.BEGIN + " ASC"
            );
            while (cur != null && cur.moveToNext()) {
                String title = cur.getString(1);
                if (title != null && title.toLowerCase(Locale.US).contains(q)) {
                    matchedEventId = cur.getLong(0);
                    matchedTitle = title;
                    long origStart = cur.getLong(2);
                    long origEnd = cur.getLong(3);
                    if (origEnd > origStart) durationMs = origEnd - origStart;
                    break;
                }
            }
        } catch (Exception ignored) {} finally {
            if (cur != null) cur.close();
        }
        if (matchedEventId < 0) return null;

        long[] range = parseTimeRange(newTimeText);
        long newStart = range[0];
        long newEnd = newStart + durationMs;
        try {
            ContentValues values = new ContentValues();
            values.put(CalendarContract.Events.DTSTART, newStart);
            values.put(CalendarContract.Events.DTEND, newEnd);
            Uri eventUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, matchedEventId);
            int updated = ctx.getContentResolver().update(eventUri, values, null, null);
            if (updated > 0) {
                ReminderReceiver.scheduleReminder(ctx, matchedTitle, newStart);
                SimpleDateFormat fmt = new SimpleDateFormat("EEE h:mm a", Locale.US);
                String msg = "\"" + matchedTitle + "\" moved to " + fmt.format(new Date(newStart));
                CallLogBus.log("[CAL MOVED] " + msg);
                return msg;
            }
        } catch (Exception e) {
            CallLogBus.log("[CAL MOVE ERR] " + e.getMessage());
        }
        return null;
    }

    public static String extractEventTitle(String rawText) {
        String s = rawText == null ? "" : rawText.trim();
        // Remove explicit command phrases
        s = s.replaceAll("(?i)\\b(create|add|make|schedule|set)\\s+(an?\\s+)?(event|reminder|calendar\\s+event)(\\s+on\\s+calendar)?\\b", " ");
        s = s.replaceAll("(?i)\\b(add|put|save)\\s+(it\\s+)?(to|on)\\s+(my\\s+)?calendar\\b", " ");
        // Remove leading "I'm / I am / im"
        s = s.replaceAll("(?i)^(i'?m|im|i\\s+am|currently|just)\\s+", "");
        // Remove trailing time phrase ("till 3:30 pm now", "until 5", "at 6 pm tomorrow", etc.)
        s = s.replaceAll("(?i)\\b(till|until|by|from|at)\\s+\\d{1,2}(?::\\d{2})?\\s*(am|pm)?\\b.*$", "");
        // Clean stray punctuation and trailing filler words
        s = s.replaceAll("(?i)\\b(now|today|tomorrow|please|pls)\\s*$", "");
        s = s.replaceAll("[.,;:!?-]+$", "").replaceAll("\\s{2,}", " ").trim();
        if (s.isEmpty()) s = rawText.trim();
        if (s.length() > 48) s = s.substring(0, 45).trim() + "...";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static long findWritableCalendarId(Context ctx) {
        String[] proj = new String[] {
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.IS_PRIMARY,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        };
        long fallbackId = -1L;
        Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    CalendarContract.Calendars.CONTENT_URI,
                    proj,
                    CalendarContract.Calendars.VISIBLE + " = 1",
                    null,
                    null
            );
            while (cur != null && cur.moveToNext()) {
                long id = cur.getLong(0);
                String acctType = cur.getString(1);
                int isPrimary = cur.getInt(2);
                int access = cur.getInt(3);
                if (access < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue;
                if (isPrimary == 1 && "com.google".equals(acctType)) {
                    return id;
                }
                if ("com.google".equals(acctType) && fallbackId < 0) {
                    fallbackId = id;
                } else if (fallbackId < 0) {
                    fallbackId = id;
                }
            }
        } catch (Exception ignored) {} finally {
            if (cur != null) cur.close();
        }
        return fallbackId;
    }

    public static String getScheduleForDay(Context ctx, Calendar dayCal) {
        if (!hasReadPermission(ctx) || dayCal == null) return "";
        Calendar start = (Calendar) dayCal.clone();
        start.set(Calendar.HOUR_OF_DAY, 0);
        start.set(Calendar.MINUTE, 0);
        start.set(Calendar.SECOND, 0);
        start.set(Calendar.MILLISECOND, 0);
        Calendar end = (Calendar) start.clone();
        end.add(Calendar.DAY_OF_YEAR, 1);

        String[] proj = new String[] {
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END
        };
        Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(builder, start.getTimeInMillis());
        ContentUris.appendId(builder, end.getTimeInMillis());

        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("h:mm a", Locale.US);
        Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    builder.build(),
                    proj,
                    null,
                    null,
                    CalendarContract.Instances.BEGIN + " ASC"
            );
            int count = 0;
            while (cur != null && cur.moveToNext() && count < MAX_EVENTS) {
                String title = cur.getString(0);
                long begin = cur.getLong(1);
                long finish = cur.getLong(2);
                if (title == null || title.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append("- ").append(title.trim())
                        .append(" (").append(fmt.format(new Date(begin)))
                        .append(" to ").append(fmt.format(new Date(finish))).append(")");
                count++;
            }
        } catch (Exception ignored) {} finally {
            if (cur != null) cur.close();
        }
        return sb.toString();
    }

    public static boolean isDayBusy(Context ctx, Calendar dayCal) {
        String s = getScheduleForDay(ctx, dayCal);
        if (s == null || s.trim().isEmpty()) return false;
        return !s.toLowerCase(Locale.US).contains("holiday");
    }

    public static int deleteEventsForDay(Context ctx, Calendar dayCal) {
        if (!hasReadPermission(ctx) || !hasWritePermission(ctx) || dayCal == null) return 0;
        Calendar start = (Calendar) dayCal.clone();
        start.set(Calendar.HOUR_OF_DAY, 0);
        start.set(Calendar.MINUTE, 0);
        start.set(Calendar.SECOND, 0);
        start.set(Calendar.MILLISECOND, 0);
        Calendar end = (Calendar) start.clone();
        end.add(Calendar.DAY_OF_YEAR, 1);

        String[] proj = new String[] { CalendarContract.Instances.EVENT_ID };
        Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(builder, start.getTimeInMillis());
        ContentUris.appendId(builder, end.getTimeInMillis());

        java.util.Set<Long> ids = new java.util.HashSet<>();
        Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(builder.build(), proj, null, null, null);
            while (cur != null && cur.moveToNext()) {
                ids.add(cur.getLong(0));
            }
        } catch (Exception ignored) {} finally {
            if (cur != null) cur.close();
        }
        int deleted = 0;
        for (Long id : ids) {
            try {
                Uri eventUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id);
                deleted += ctx.getContentResolver().delete(eventUri, null, null);
            } catch (Exception ignored) {}
        }
        if (deleted > 0) CallLogBus.log("[CAL DELETED] " + deleted + " event(s)");
        return deleted;
    }

    public static String markHoliday(Context ctx, Calendar dayCal, String title) {
        if (!hasWritePermission(ctx) || dayCal == null) return null;
        long calendarId = findWritableCalendarId(ctx);
        if (calendarId < 0) return null;
        Calendar start = (Calendar) dayCal.clone();
        start.set(Calendar.HOUR_OF_DAY, 0);
        start.set(Calendar.MINUTE, 0);
        start.set(Calendar.SECOND, 0);
        start.set(Calendar.MILLISECOND, 0);
        Calendar end = (Calendar) start.clone();
        end.add(Calendar.DAY_OF_YEAR, 1);
        String label = (title == null || title.trim().isEmpty()) ? "Holiday" : title.trim();
        try {
            ContentValues values = new ContentValues();
            values.put(CalendarContract.Events.CALENDAR_ID, calendarId);
            values.put(CalendarContract.Events.TITLE, label);
            values.put(CalendarContract.Events.DESCRIPTION, "Marked by MV3");
            values.put(CalendarContract.Events.DTSTART, start.getTimeInMillis());
            values.put(CalendarContract.Events.DTEND, end.getTimeInMillis());
            values.put(CalendarContract.Events.ALL_DAY, 1);
            values.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
            values.put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_FREE);
            Uri inserted = ctx.getContentResolver().insert(CalendarContract.Events.CONTENT_URI, values);
            if (inserted != null) {
                SimpleDateFormat df = new SimpleDateFormat("EEE, MMM d", Locale.US);
                String msg = label + " (" + df.format(start.getTime()) + ")";
                CallLogBus.log("[CAL HOLIDAY] " + msg);
                return msg;
            }
        } catch (Exception e) {
            CallLogBus.log("[CAL HOLIDAY ERR] " + e.getMessage());
        }
        return null;
    }

    public static Calendar parseDateFromText(String text) {
        if (text == null) return null;
        String lower = text.toLowerCase(Locale.US);
        Calendar cal = Calendar.getInstance();
        if (lower.contains("ellundi") || lower.contains("day after tomorrow")) {
            cal.add(Calendar.DAY_OF_YEAR, 2);
            return cal;
        }
        if (lower.contains("tomorrow") || lower.contains("repu")) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
            return cal;
        }
        if (lower.contains("today") || lower.contains("ivala")) {
            return cal;
        }
        String months = "jan|january|feb|february|mar|march|apr|april|may|jun|june|jul|july|aug|august|sep|sept|september|oct|october|nov|november|dec|december";
        Matcher m1 = Pattern.compile("\\b(" + months + ")\\s+(\\d{1,2})\\b", Pattern.CASE_INSENSITIVE).matcher(text);
        Matcher m2 = Pattern.compile("\\b(\\d{1,2})\\s+(" + months + ")\\b", Pattern.CASE_INSENSITIVE).matcher(text);
        String monStr = null;
        int day = -1;
        if (m1.find()) {
            monStr = m1.group(1);
            day = Integer.parseInt(m1.group(2));
        } else if (m2.find()) {
            day = Integer.parseInt(m2.group(1));
            monStr = m2.group(2);
        }
        if (monStr != null && day >= 1 && day <= 31) {
            int mon = monthIndex(monStr);
            if (mon >= 0) {
                cal.set(Calendar.MONTH, mon);
                cal.set(Calendar.DAY_OF_MONTH, day);
                cal.set(Calendar.HOUR_OF_DAY, 9);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);
                if (cal.getTimeInMillis() < System.currentTimeMillis() - 86_400_000L) {
                    cal.add(Calendar.YEAR, 1);
                }
                return cal;
            }
        }
        return null;
    }

    private static int monthIndex(String m) {
        String s = m.toLowerCase(Locale.US);
        if (s.startsWith("jan")) return Calendar.JANUARY;
        if (s.startsWith("feb")) return Calendar.FEBRUARY;
        if (s.startsWith("mar")) return Calendar.MARCH;
        if (s.startsWith("apr")) return Calendar.APRIL;
        if (s.startsWith("may")) return Calendar.MAY;
        if (s.startsWith("jun")) return Calendar.JUNE;
        if (s.startsWith("jul")) return Calendar.JULY;
        if (s.startsWith("aug")) return Calendar.AUGUST;
        if (s.startsWith("sep")) return Calendar.SEPTEMBER;
        if (s.startsWith("oct")) return Calendar.OCTOBER;
        if (s.startsWith("nov")) return Calendar.NOVEMBER;
        if (s.startsWith("dec")) return Calendar.DECEMBER;
        return -1;
    }

    private static long[] parseTimeRange(String text) {
        Calendar now = Calendar.getInstance();
        Calendar parsedDay = parseDateFromText(text);
        boolean hasFutureDate = parsedDay != null;
        Calendar baseDay = hasFutureDate ? parsedDay : (Calendar) now.clone();
        String lower = text.toLowerCase(Locale.US);
        boolean isTomorrow = lower.contains("tomorrow") || lower.contains("repu");

        Matcher tillMatcher = Pattern.compile(
                "\\b(till|until|by)\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\b",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        if (tillMatcher.find()) {
            Calendar end = (Calendar) now.clone();
            if (isTomorrow) end.add(Calendar.DAY_OF_YEAR, 1);
            int hour = Integer.parseInt(tillMatcher.group(2));
            int min = tillMatcher.group(3) != null ? Integer.parseInt(tillMatcher.group(3)) : 0;
            String ampm = tillMatcher.group(4);
            applyHour(end, now, hour, min, ampm);
            if (!isTomorrow && end.getTimeInMillis() <= now.getTimeInMillis()) {
                end.add(Calendar.HOUR_OF_DAY, 12);
                if (end.getTimeInMillis() <= now.getTimeInMillis()) {
                    end.add(Calendar.HOUR_OF_DAY, 12);
                }
            }
            return new long[] { now.getTimeInMillis(), end.getTimeInMillis() };
        }

        Matcher atMatcher = Pattern.compile(
                "\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)\\b",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        Calendar start = (Calendar) baseDay.clone();
        if (atMatcher.find()) {
            int hour = Integer.parseInt(atMatcher.group(1));
            int min = atMatcher.group(2) != null ? Integer.parseInt(atMatcher.group(2)) : 0;
            String ampm = atMatcher.group(3);
            applyHour(start, now, hour, min, ampm);
        }
        return new long[] { start.getTimeInMillis(), start.getTimeInMillis() + 60L * 60L * 1000L };
    }

    private static void applyHour(Calendar target, Calendar now, int hour, int min, String ampm) {
        if (ampm != null) {
            String ap = ampm.toLowerCase(Locale.US);
            if (ap.equals("pm") && hour < 12) hour += 12;
            if (ap.equals("am") && hour == 12) hour = 0;
            target.set(Calendar.HOUR_OF_DAY, hour);
        } else {
            // No AM/PM specified: choose upcoming occurrence (e.g. "till 11" at 6:50 PM -> 11:00 PM)
            int nowHour = now.get(Calendar.HOUR_OF_DAY);
            if (hour < 12 && hour <= nowHour) {
                hour += 12;
            }
            target.set(Calendar.HOUR_OF_DAY, hour);
        }
        target.set(Calendar.MINUTE, min);
        target.set(Calendar.SECOND, 0);
        target.set(Calendar.MILLISECOND, 0);
    }
}
