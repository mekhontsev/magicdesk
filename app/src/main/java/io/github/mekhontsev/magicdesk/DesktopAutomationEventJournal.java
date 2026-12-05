package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Bounded process-local history for structured automation operations. */
final class DesktopAutomationEventJournal {
    private static final int MAX_EVENTS = 256;
    private static final int MAX_DETAIL_CHARS = 1_000;
    private static final Object LOCK = new Object();
    private static final ArrayDeque<Event> EVENTS = new ArrayDeque<>();
    private static long sLastId;

    private DesktopAutomationEventJournal() {
    }

    static long record(
            final String type,
            final String operation,
            final boolean success,
            final String detail) {
        return record(type, operation, success, detail, null);
    }

    static long record(
            final String type,
            final String operation,
            final boolean success,
            final String detail,
            final JSONObject data) {
        final String eventType = clean(type);
        final String eventOperation = clean(operation);
        final String eventDetail = clean(detail);
        final String eventData = data == null ? null : data.toString();
        synchronized (LOCK) {
            // The cursor identifies published history, not an in-flight writer.
            final Event event = new Event(
                    ++sLastId, System.currentTimeMillis(), eventType,
                    eventOperation, success, eventDetail, eventData);
            EVENTS.addLast(event);
            while (EVENTS.size() > MAX_EVENTS) {
                EVENTS.removeFirst();
            }
            LOCK.notifyAll();
            return event.id;
        }
    }

    static long awaitChange(
            final long observedId,
            final long timeoutMillis) throws InterruptedException {
        final long deadline = android.os.SystemClock.uptimeMillis()
                + Math.max(0L, timeoutMillis);
        synchronized (LOCK) {
            long remaining = timeoutMillis;
            while (sLastId <= observedId && remaining > 0L) {
                EventDrivenWaits.await(
                        LOCK,
                        EventDrivenWaits.Reason.AUTOMATION_EVENT,
                        remaining);
                remaining = deadline - android.os.SystemClock.uptimeMillis();
            }
            return sLastId;
        }
    }

    static JSONArray snapshot(final long afterId, final int requestedLimit)
            throws JSONException {
        return snapshotWithCursor(afterId, requestedLimit).events;
    }

    static Snapshot snapshotWithCursor(final long afterId, final int requestedLimit)
            throws JSONException {
        final int limit = Math.max(1, Math.min(MAX_EVENTS, requestedLimit));
        final List<Event> copy;
        final long latestId;
        synchronized (LOCK) {
            latestId = sLastId;
            if (afterId >= latestId) return new Snapshot(latestId, new JSONArray());
            copy = new ArrayList<>(Math.min(limit, EVENTS.size()));
            for (var newest = EVENTS.descendingIterator(); newest.hasNext() && copy.size() < limit;) {
                final Event event = newest.next();
                if (event.id <= afterId) break;
                copy.add(event);
            }
        }
        final JSONArray result = new JSONArray();
        for (int index = copy.size() - 1; index >= 0; index--) {
            result.put(copy.get(index).toJson());
        }
        return new Snapshot(latestId, result);
    }

    static final class Snapshot {
        final long latestId;
        final JSONArray events;

        Snapshot(final long latestId, final JSONArray events) {
            this.latestId = latestId;
            this.events = events;
        }
    }

    static long latestId() {
        synchronized (LOCK) {
            return sLastId;
        }
    }

    private static String clean(final String value) {
        if (value == null) {
            return "";
        }
        final String normalized = value.replace('\u0000', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
        return BoundedText.prefix(normalized, MAX_DETAIL_CHARS);
    }

    private static JSONObject dataSnapshot(final String value) {
        if (value == null) {
            return new JSONObject();
        }
        try {
            return new JSONObject(value);
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }

    private static final class Event {
        final long id;
        final long timestampMillis;
        final String type;
        final String operation;
        final boolean success;
        final String detail;
        final String data;

        Event(
                final long id,
                final long timestampMillis,
                final String type,
                final String operation,
                final boolean success,
                final String detail,
                final String data) {
            this.id = id;
            this.timestampMillis = timestampMillis;
            this.type = type;
            this.operation = operation;
            this.success = success;
            this.detail = detail;
            this.data = data;
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject()
                    .put("id", id)
                    .put("timestampMillis", timestampMillis)
                    .put("type", type)
                    .put("operation", operation)
                    .put("success", success)
                    .put("detail", detail)
                    .put("data", dataSnapshot(data));
        }
    }
}
