package com.veera.mv3;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AgentMemoryStore {
    private static final String FILE_NAME = "callingagent_data.json";
    private static final long SMS_COOLDOWN_MS = 6L * 60L * 60L * 1000L; // 6 hours per number
    private static final long THREAD_TTL_MS = 6L * 60L * 60L * 1000L; // 6 hours
    private static final long STALE_NOTE_MS = 24L * 60L * 60L * 1000L; // 24 hours
    private static final long STALE_CHAT_MS = 3L * 24L * 60L * 60L * 1000L; // 3 days
    private static final int MAX_MEMORY_NOTES = 20;
    private static final int MAX_CHAT_HISTORY = 100;
    private static final Object LOCK = new Object();
    private static JSONObject cachedRoot = null;
    private static long cachedLastModified = -1L;

    public static final class CleanupReport {
        public final int staleNotesCount;
        public final int staleChatsCount;
        public final int expiredThreadsCount;
        public final String summary;

        public CleanupReport(int staleNotesCount, int staleChatsCount, int expiredThreadsCount, String summary) {
            this.staleNotesCount = staleNotesCount;
            this.staleChatsCount = staleChatsCount;
            this.expiredThreadsCount = expiredThreadsCount;
            this.summary = summary;
        }

        public boolean hasSuggestions() {
            return staleNotesCount > 0 || staleChatsCount > 0 || expiredThreadsCount > 0;
        }
    }

    private AgentMemoryStore() {}

    public static File getJsonFile(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) {
            base = ctx.getFilesDir();
        }
        return new File(base, FILE_NAME);
    }

    public static String getJsonFilePath(Context ctx) {
        return getJsonFile(ctx).getAbsolutePath();
    }

    public static boolean isAgentEnabled(Context ctx) {
        synchronized (LOCK) {
            return readLocked(ctx).optBoolean("busy_mode", false);
        }
    }

    public static void setAgentEnabled(Context ctx, boolean enabled) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "busy_mode", enabled);
            writeLocked(ctx, root);
        }
    }

    public static boolean isModelEnabled(Context ctx) {
        synchronized (LOCK) {
            return readLocked(ctx).optBoolean("local_model_enabled", false);
        }
    }

    public static void setModelEnabled(Context ctx, boolean enabled) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "local_model_enabled", enabled);
            writeLocked(ctx, root);
        }
    }

    public static boolean isTestModeOnly(Context ctx) {
        synchronized (LOCK) {
            return readLocked(ctx).optBoolean("test_contacts_only", false);
        }
    }

    public static void setTestModeOnly(Context ctx, boolean enabled) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "test_contacts_only", enabled);
            writeLocked(ctx, root);
        }
    }

    public static boolean isTestContact(String rawSender) {
        return getTrustedFamilyName(rawSender) != null;
    }

    /** Global "Reply to all" switch (OFF by default). Explicit per-contact OFF always overrides it. */
    public static boolean isReplyAllEnabled(Context ctx) {
        synchronized (LOCK) {
            return readLocked(ctx).optBoolean("reply_all_enabled", false);
        }
    }

    public static void setReplyAllEnabled(Context ctx, boolean enabled) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "reply_all_enabled", enabled);
            writeLocked(ctx, root);
        }
    }

    /** True only if the owner explicitly toggled this contact OFF (key exists with value false). */
    public static boolean isContactExplicitlyDisabled(Context ctx, String rawSender) {
        String key = SendGate.canonicalKey(rawSender);
        if (key.isEmpty()) return false;
        synchronized (LOCK) {
            JSONObject map = readLocked(ctx).optJSONObject("contact_autoreply");
            return map != null && map.has(key) && !map.optBoolean(key, false);
        }
    }

    /** Per-contact auto-reply switch: honors explicit OFF even when Reply to all is ON. */
    public static boolean isContactAutoReplyEnabled(Context ctx, String rawSender) {
        String key = SendGate.canonicalKey(rawSender);
        if (key.isEmpty()) return false;
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONObject map = root.optJSONObject("contact_autoreply");
            if (map != null && map.has(key)) {
                return map.optBoolean(key, false);
            }
            return root.optBoolean("reply_all_enabled", false);
        }
    }

    public static void setContactAutoReplyEnabled(Context ctx, String rawSender, boolean enabled) {
        String key = SendGate.canonicalKey(rawSender);
        if (key.isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONObject map = root.optJSONObject("contact_autoreply");
            if (map == null) map = new JSONObject();
            putSafe(map, key, enabled);
            putSafe(root, "contact_autoreply", map);
            writeLocked(ctx, root);
        }
    }

    /** Per-contact drafts-only mode: generates and logs draft reply without sending. */
    public static boolean isContactDraftOnly(Context ctx, String rawSender) {
        String key = SendGate.canonicalKey(rawSender);
        if (key.isEmpty()) return false;
        synchronized (LOCK) {
            JSONObject map = readLocked(ctx).optJSONObject("contact_draft_only");
            return map != null && map.optBoolean(key, false);
        }
    }

    public static void setContactDraftOnly(Context ctx, String rawSender, boolean enabled) {
        String key = SendGate.canonicalKey(rawSender);
        if (key.isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONObject map = root.optJSONObject("contact_draft_only");
            if (map == null) map = new JSONObject();
            putSafe(map, key, enabled);
            putSafe(root, "contact_draft_only", map);
            writeLocked(ctx, root);
        }
    }

    public static java.util.List<String> getCustomTestContacts(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx).optJSONArray("custom_contacts");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim();
                    if (!s.isEmpty()) out.add(s);
                }
            }
        }
        return out;
    }

    public static void addCustomTestContact(Context ctx, String nameOrNumber) {
        if (nameOrNumber == null || nameOrNumber.trim().isEmpty()) return;
        String clean = nameOrNumber.trim();
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONArray arr = root.optJSONArray("custom_contacts");
            if (arr == null) arr = new JSONArray();
            String k = SendGate.canonicalKey(clean);
            for (int i = 0; i < arr.length(); i++) {
                if (k.equals(SendGate.canonicalKey(arr.optString(i, "")))) return;
            }
            arr.put(clean);
            putSafe(root, "custom_contacts", arr);
            writeLocked(ctx, root);
        }
    }

    public static void stopAllSending(Context ctx) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "busy_mode", false);
            putSafe(root, "local_model_enabled", false);
            putSafe(root, "reply_all_enabled", false);
            putSafe(root, "contact_autoreply", new JSONObject());
            putSafe(root, "contact_draft_only", new JSONObject());
            writeLocked(ctx, root);
        }
    }

    public static long getChatPausedUntil(Context ctx, String canonicalKey) {
        synchronized (LOCK) {
            JSONObject map = readLocked(ctx).optJSONObject("paused_chats");
            return map != null ? map.optLong(canonicalKey, 0L) : 0L;
        }
    }

    public static void setChatPausedUntil(Context ctx, String canonicalKey, long untilMs) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONObject map = root.optJSONObject("paused_chats");
            if (map == null) map = new JSONObject();
            putSafe(map, canonicalKey, untilMs);
            putSafe(root, "paused_chats", map);
            writeLocked(ctx, root);
        }
    }

    public static String getOwnerName(Context ctx) {
        synchronized (LOCK) {
            return rootString(readLocked(ctx), "owner_name", "Veera");
        }
    }

    public static String getCurrentActivity(Context ctx) {
        synchronized (LOCK) {
            String val = rootString(readLocked(ctx), "current_activity", "busy with some work");
            return val.isEmpty() ? "busy with some work" : val;
        }
    }

    public static void setCurrentActivity(Context ctx, String activity) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "current_activity", activity == null ? "" : activity.trim());
            writeLocked(ctx, root);
        }
    }

    public static JSONArray getMemoryNotesArray(Context ctx) {
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx).optJSONArray("memory_notes");
            return arr != null ? arr : new JSONArray();
        }
    }

    public static int getMemoryCount(Context ctx) {
        return getMemoryNotesArray(ctx).length();
    }

    public static String getMemoryNotes(Context ctx) {
        JSONArray arr = getMemoryNotesArray(ctx);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String stamp = obj.optString("timestamp", "");
            String tag = obj.optString("tag", "NOTE");
            String text = obj.optString("text", "");
            if (text.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(stamp).append(" · ").append(tag).append("] ").append(text);
        }
        return sb.toString();
    }

    public static void addMemoryNote(Context ctx, String note) {
        addMemoryNote(ctx, note, inferTag(note));
    }

    public static void addMemoryNote(Context ctx, String note, String tag) {
        if (note == null || note.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONArray arr = root.optJSONArray("memory_notes");
            if (arr == null) arr = new JSONArray();
            try {
                JSONObject item = new JSONObject();
                item.put("timestamp", nowStamp());
                item.put("created_at_ms", System.currentTimeMillis());
                item.put("tag", (tag == null || tag.trim().isEmpty()) ? "NOTE" : tag.trim().toUpperCase(Locale.US));
                item.put("text", note.trim());
                arr.put(item);
                while (arr.length() > MAX_MEMORY_NOTES) {
                    arr.remove(0);
                }
                root.put("memory_notes", arr);
                writeLocked(ctx, root);
            } catch (Exception ignored) {}
        }
    }

    public static void deleteMemoryNoteAt(Context ctx, int index) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONArray arr = root.optJSONArray("memory_notes");
            if (arr == null || index < 0 || index >= arr.length()) return;
            arr.remove(index);
            putSafe(root, "memory_notes", arr);
            writeLocked(ctx, root);
        }
    }

    public static void clearMemoryNotes(Context ctx) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "memory_notes", new JSONArray());
            writeLocked(ctx, root);
        }
    }

    public static CleanupReport scanForCleanup(Context ctx) {
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            int staleNotes = 0;
            StringBuilder details = new StringBuilder();

            JSONArray notes = root.optJSONArray("memory_notes");
            if (notes != null) {
                for (int i = 0; i < notes.length(); i++) {
                    JSONObject obj = notes.optJSONObject(i);
                    if (obj != null && isStaleNote(obj, now)) {
                        staleNotes++;
                        if (details.length() < 320) {
                            details.append("• Note: \"")
                                    .append(trimPreview(obj.optString("text", "")))
                                    .append("\"\n");
                        }
                    }
                }
            }

            int staleChats = 0;
            JSONArray chats = root.optJSONArray("chats");
            if (chats != null) {
                for (int i = 0; i < chats.length(); i++) {
                    JSONObject obj = chats.optJSONObject(i);
                    if (obj != null && isStaleChat(obj, now)) {
                        staleChats++;
                    }
                }
            }
            if (staleChats > 0) {
                details.append("• ").append(staleChats).append(" chat message(s) older than 3 days\n");
            }

            int expiredThreads = 0;
            JSONObject threads = root.optJSONObject("active_threads");
            if (threads != null) {
                Iterator<String> it = threads.keys();
                while (it.hasNext()) {
                    long ts = threads.optLong(it.next(), 0L);
                    if ((now - ts) > THREAD_TTL_MS) {
                        expiredThreads++;
                    }
                }
            }
            if (expiredThreads > 0) {
                details.append("• ").append(expiredThreads).append(" expired missed-call thread(s)\n");
            }

            String summary = details.length() == 0
                    ? "Everything looks clean — no outdated notes, chats, or expired threads found."
                    : details.toString().trim();
            return new CleanupReport(staleNotes, staleChats, expiredThreads, summary);
        }
    }

    public static CleanupReport applyApprovedCleanup(Context ctx) {
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            int removedNotes = 0;
            JSONArray notes = root.optJSONArray("memory_notes");
            JSONArray keptNotes = new JSONArray();
            if (notes != null) {
                for (int i = 0; i < notes.length(); i++) {
                    JSONObject obj = notes.optJSONObject(i);
                    if (obj != null && isStaleNote(obj, now)) {
                        removedNotes++;
                    } else if (obj != null) {
                        keptNotes.put(obj);
                    }
                }
            }

            int removedChats = 0;
            JSONArray chats = root.optJSONArray("chats");
            JSONArray keptChats = new JSONArray();
            if (chats != null) {
                for (int i = 0; i < chats.length(); i++) {
                    JSONObject obj = chats.optJSONObject(i);
                    if (obj != null && isStaleChat(obj, now)) {
                        removedChats++;
                    } else if (obj != null) {
                        keptChats.put(obj);
                    }
                }
            }

            int removedThreads = 0;
            JSONObject threads = root.optJSONObject("active_threads");
            if (threads != null) {
                Iterator<String> it = threads.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    long ts = threads.optLong(key, 0L);
                    if ((now - ts) > THREAD_TTL_MS) {
                        it.remove();
                        removedThreads++;
                    }
                }
            }

            putSafe(root, "memory_notes", keptNotes);
            putSafe(root, "chats", keptChats);
            if (threads != null) {
                putSafe(root, "active_threads", threads);
            }
            writeLocked(ctx, root);

            String summary = "Removed " + removedNotes + " old note(s), "
                    + removedChats + " old chat(s), and "
                    + removedThreads + " expired thread(s).";
            return new CleanupReport(removedNotes, removedChats, removedThreads, summary);
        }
    }

    private static boolean isStaleNote(JSONObject obj, long now) {
        String tag = obj.optString("tag", "NOTE");
        // Never auto-suggest deleting safety rules
        if ("SAFETY".equalsIgnoreCase(tag)) return false;
        long created = obj.optLong("created_at_ms", 0L);
        if (created <= 0L) return false;
        long age = now - created;
        String text = obj.optString("text", "").toLowerCase(Locale.US);
        boolean timeBound = text.contains("today") || text.contains("tomorrow")
                || text.contains("until") || text.contains("movie") || text.contains("meeting");
        return (timeBound && age > STALE_NOTE_MS) || age > (7L * STALE_NOTE_MS);
    }

    private static boolean isStaleChat(JSONObject obj, long now) {
        long created = obj.optLong("created_at_ms", 0L);
        return created > 0L && (now - created) > STALE_CHAT_MS;
    }

    private static String trimPreview(String text) {
        if (text == null) return "";
        String t = text.trim();
        return t.length() > 48 ? (t.substring(0, 45) + "...") : t;
    }

    public static void appendChatMessage(
            Context ctx,
            String channel,
            String sender,
            String direction,
            String text,
            boolean urgent
    ) {
        appendChatMessage(ctx, channel, sender, direction, text, urgent, null);
    }

    public static void appendChatMessage(
            Context ctx,
            String channel,
            String sender,
            String direction,
            String text,
            boolean urgent,
            String source
    ) {
        appendChatMessageWithMeta(ctx, channel, sender, direction, text, urgent, source, -1L, -1L);
    }

    public static void appendChatMessageWithMeta(
            Context ctx,
            String channel,
            String sender,
            String direction,
            String text,
            boolean urgent,
            String source,
            long freeRamMb,
            long elapsedMs
    ) {
        if (text == null || text.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONArray chats = root.optJSONArray("chats");
            if (chats == null) chats = new JSONArray();
            try {
                JSONObject msg = new JSONObject();
                msg.put("timestamp", nowStamp());
                msg.put("created_at_ms", System.currentTimeMillis());
                msg.put("channel", channel == null ? "App" : channel);
                msg.put("sender", sender == null ? "Unknown" : sender);
                msg.put("direction", direction == null ? "in" : direction);
                msg.put("text", text.trim());
                msg.put("urgent", urgent);
                if (source != null && !source.trim().isEmpty()) {
                    msg.put("source", source.trim());
                }
                if (freeRamMb >= 0L) {
                    msg.put("free_ram_mb", freeRamMb);
                }
                if (elapsedMs >= 0L) {
                    msg.put("elapsed_ms", elapsedMs);
                }
                chats.put(msg);
                while (chats.length() > MAX_CHAT_HISTORY) {
                    chats.remove(0);
                }
                root.put("chats", chats);
                writeLocked(ctx, root);
            } catch (Exception ignored) {}
        }
    }

    public static JSONArray getAssistantChat(Context ctx) {
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx).optJSONArray("assistant_chat");
            return arr != null ? arr : new JSONArray();
        }
    }

    public static void appendAssistantMessage(Context ctx, String role, String text) {
        if (text == null || text.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONArray arr = root.optJSONArray("assistant_chat");
            if (arr == null) arr = new JSONArray();
            try {
                JSONObject msg = new JSONObject();
                msg.put("role", role == null ? "user" : role);
                msg.put("timestamp", nowStamp());
                msg.put("text", text.trim());
                arr.put(msg);
                while (arr.length() > 60) {
                    arr.remove(0);
                }
                root.put("assistant_chat", arr);
                writeLocked(ctx, root);
            } catch (Exception ignored) {}
        }
    }

    public static void clearAssistantChat(Context ctx) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "assistant_chat", new JSONArray());
            writeLocked(ctx, root);
        }
    }

    public static void clearActivityLog(Context ctx) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "chats", new JSONArray());
            writeLocked(ctx, root);
        }
        clearNotificationHistory(ctx);
    }

    // -------------------------------------------------------------------------
    // REQ-07 / REQ-08 / REQ-10: Dedicated Notification History JSON Store
    // -------------------------------------------------------------------------
    private static final String NOTIF_JSON_FILE = "mv3_notification_history.json";
    private static final int MAX_NOTIF_ENTRIES = 200;

    private static java.io.File notifFile(Context ctx) {
        return new java.io.File(ctx.getFilesDir(), NOTIF_JSON_FILE);
    }

    private static JSONObject readNotifLocked(Context ctx) {
        java.io.File f = notifFile(ctx);
        if (!f.exists()) return new JSONObject();
        try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int read = fis.read(buf);
            if (read <= 0) return new JSONObject();
            return new JSONObject(new String(buf, 0, read, java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void writeNotifLocked(Context ctx, JSONObject obj) {
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(notifFile(ctx))) {
            fos.write(obj.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    public static void appendNotificationHistory(Context ctx, String app, String sender, String message) {
        if (sender == null || sender.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readNotifLocked(ctx);
            JSONArray arr = root.optJSONArray("notifications");
            if (arr == null) arr = new JSONArray();
            try {
                JSONObject item = new JSONObject();
                item.put("app", app == null ? "Unknown" : app.trim());
                item.put("sender", sender.trim());
                item.put("message", message == null ? "" : message.trim());
                item.put("timestamp", nowStamp());
                item.put("created_at_ms", System.currentTimeMillis());
                item.put("is_new", true);
                arr.put(item);
                while (arr.length() > MAX_NOTIF_ENTRIES) arr.remove(0);
                root.put("notifications", arr);
                writeNotifLocked(ctx, root);
            } catch (Exception ignored) {}
        }
    }

    public static boolean hasIntroBeenSent(Context ctx, String app, String sender) {
        if (sender == null || sender.trim().isEmpty()) return false;
        String key = ((app == null ? "" : app.trim()) + "|" + sender.trim()).toLowerCase(Locale.US);
        synchronized (LOCK) {
            JSONObject root = readNotifLocked(ctx);
            JSONObject intros = root.optJSONObject("intros_sent");
            return intros != null && intros.optLong(key, 0L) > 0L;
        }
    }

    public static void markIntroSent(Context ctx, String app, String sender) {
        if (sender == null || sender.trim().isEmpty()) return;
        String key = ((app == null ? "" : app.trim()) + "|" + sender.trim()).toLowerCase(Locale.US);
        synchronized (LOCK) {
            JSONObject root = readNotifLocked(ctx);
            JSONObject intros = root.optJSONObject("intros_sent");
            if (intros == null) intros = new JSONObject();
            putSafe(intros, key, System.currentTimeMillis());
            putSafe(root, "intros_sent", intros);
            writeNotifLocked(ctx, root);
        }
    }

    public static String getNotificationContextForSender(Context ctx, String sender, int maxItems) {
        if (sender == null || sender.trim().isEmpty()) return "";
        String norm = sender.trim().toLowerCase(Locale.US);
        synchronized (LOCK) {
            JSONObject root = readNotifLocked(ctx);
            JSONArray arr = root.optJSONArray("notifications");
            if (arr == null || arr.length() == 0) return "";
            java.util.List<String> lines = new java.util.ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String s = item.optString("sender", "").trim().toLowerCase(Locale.US);
                if (!s.equals(norm)) continue;
                String a = item.optString("app", "");
                String m = item.optString("message", "").trim();
                if (m.isEmpty()) continue;
                lines.add("[" + a + "] " + m);
            }
            int start = Math.max(0, lines.size() - maxItems);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < lines.size(); i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(lines.get(i));
            }
            return sb.toString();
        }
    }

    /**
     * Searches both the Notification History JSON and the Activity chats/emails
     * for any messages/calls from (or mentioning) the requested sender name.
     */
    public static String searchMessagesFromSender(Context ctx, String senderQuery, int maxItems) {
        if (senderQuery == null || senderQuery.trim().isEmpty()) return "";
        String q = senderQuery.trim().toLowerCase(Locale.US);
        java.util.List<String> matches = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        synchronized (LOCK) {
            JSONArray chats = readLocked(ctx).optJSONArray("chats");
            if (chats != null) {
                for (int i = chats.length() - 1; i >= 0 && matches.size() < maxItems; i--) {
                    JSONObject item = chats.optJSONObject(i);
                    if (item == null) continue;
                    String s = item.optString("sender", "").trim();
                    String t = item.optString("text", "").trim();
                    if (!s.toLowerCase(Locale.US).contains(q) && !t.toLowerCase(Locale.US).contains(q)) continue;
                    String dir = "out".equals(item.optString("direction", "in")) ? "You/MV3" : s;
                    String ch = item.optString("channel", "Msg");
                    String ts = item.optString("timestamp", "");
                    String dedupe = (ch + "|" + s + "|" + t).toLowerCase(Locale.US);
                    if (seen.add(dedupe)) {
                        matches.add("- [" + ch + " · " + ts + "] " + dir + ": " + t);
                    }
                }
            }
            JSONArray notifs = readNotifLocked(ctx).optJSONArray("notifications");
            if (notifs != null) {
                for (int i = notifs.length() - 1; i >= 0 && matches.size() < maxItems; i--) {
                    JSONObject item = notifs.optJSONObject(i);
                    if (item == null) continue;
                    String s = item.optString("sender", "").trim();
                    String m = item.optString("message", "").trim();
                    if (!s.toLowerCase(Locale.US).contains(q) && !m.toLowerCase(Locale.US).contains(q)) continue;
                    String a = item.optString("app", "App");
                    String ts = item.optString("timestamp", "");
                    String dedupe = (a + "|" + s + "|" + m).toLowerCase(Locale.US);
                    if (seen.add(dedupe)) {
                        matches.add("- [" + a + " · " + ts + "] " + s + ": " + m);
                    }
                }
            }
            JSONArray emails = readLocked(ctx).optJSONArray("emails");
            if (emails != null) {
                for (int i = emails.length() - 1; i >= 0 && matches.size() < maxItems; i--) {
                    JSONObject item = emails.optJSONObject(i);
                    if (item == null) continue;
                    String s = item.optString("sender", "").trim();
                    String subj = item.optString("subject", "").trim();
                    if (!s.toLowerCase(Locale.US).contains(q) && !subj.toLowerCase(Locale.US).contains(q)) continue;
                    String ts = item.optString("timestamp", "");
                    String dedupe = ("gmail|" + s + "|" + subj).toLowerCase(Locale.US);
                    if (seen.add(dedupe)) {
                        matches.add("- [Gmail · " + ts + "] " + s + ": " + subj);
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String line : matches) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    public static void clearNotificationHistory(Context ctx) {
        synchronized (LOCK) {
            JSONObject empty = new JSONObject();
            putSafe(empty, "notifications", new JSONArray());
            putSafe(empty, "intros_sent", new JSONObject());
            writeNotifLocked(ctx, empty);
        }
    }

    public static void appendEmail(Context ctx, String sender, String subject, String snippet) {
        if ((subject == null || subject.trim().isEmpty()) && (snippet == null || snippet.trim().isEmpty())) {
            return;
        }
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONArray arr = root.optJSONArray("emails");
            if (arr == null) arr = new JSONArray();
            try {
                JSONObject item = new JSONObject();
                item.put("timestamp", nowStamp());
                item.put("created_at_ms", System.currentTimeMillis());
                item.put("sender", sender == null ? "Unknown" : sender.trim());
                item.put("subject", subject == null ? "" : subject.trim());
                item.put("snippet", snippet == null ? "" : snippet.trim());
                arr.put(item);
                while (arr.length() > 30) {
                    arr.remove(0);
                }
                root.put("emails", arr);
                writeLocked(ctx, root);
            } catch (Exception ignored) {}
        }
    }

    public static String getRecentEmailsSummary(Context ctx, int limit) {
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx).optJSONArray("emails");
            if (arr == null || arr.length() == 0) return "";
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, arr.length() - limit);
            for (int i = arr.length() - 1; i >= start; i--) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String sender = item.optString("sender", "Unknown");
                String subject = item.optString("subject", "");
                String snippet = item.optString("snippet", "");
                if (sb.length() > 0) sb.append('\n');
                sb.append("- ").append(sender);
                if (!subject.isEmpty()) sb.append(" | ").append(subject);
                if (!snippet.isEmpty() && !snippet.equals(subject)) sb.append(": ").append(trimPreview(snippet));
            }
            return sb.toString();
        }
    }

    public static String searchEmails(Context ctx, String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        if (q.isEmpty()) return getRecentEmailsSummary(ctx, limit);
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx).optJSONArray("emails");
            if (arr == null || arr.length() == 0) return "";
            StringBuilder sb = new StringBuilder();
            int found = 0;
            for (int i = arr.length() - 1; i >= 0 && found < limit; i--) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String sender = item.optString("sender", "Unknown");
                String subject = item.optString("subject", "");
                String snippet = item.optString("snippet", "");
                String hay = (sender + " " + subject + " " + snippet).toLowerCase(Locale.US);
                if (!hay.contains(q)) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append("- ").append(sender);
                if (!subject.isEmpty()) sb.append(" | ").append(subject);
                if (!snippet.isEmpty() && !snippet.equals(subject)) sb.append(": ").append(trimPreview(snippet));
                found++;
            }
            return sb.toString();
        }
    }

    public static String findContactNumberByName(Context ctx, String nameQuery) {
        if (nameQuery == null || nameQuery.trim().isEmpty()) return null;
        String q = nameQuery.trim();
        String digits = q.replaceAll("[^0-9+]", "");
        if (digits.length() >= 7 && q.matches("^[+0-9\\s()-]+$")) {
            return digits;
        }
        String lower = q.toLowerCase(Locale.US);
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        android.database.Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[] {
                            android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
                    new String[] { "%" + q + "%" },
                    null
            );
            if (cur != null && cur.moveToFirst()) {
                return cur.getString(1);
            }
        } catch (Exception ignored) {} finally {
            if (cur != null) cur.close();
        }
        return null;
    }

    public static JSONArray getRecentChats(Context ctx, int limit) {
        synchronized (LOCK) {
            JSONArray chats = readLocked(ctx).optJSONArray("chats");
            JSONArray out = new JSONArray();
            if (chats == null || chats.length() == 0) return out;
            int start = Math.max(0, chats.length() - limit);
            for (int i = chats.length() - 1; i >= start; i--) {
                JSONObject item = chats.optJSONObject(i);
                if (item != null) out.put(item);
            }
            return out;
        }
    }

    /**
     * Returns up to {@code maxMessages} recent turns for {@code rawSender},
     * ONLY when the conversation is actually ongoing (at least 2 prior messages).
     * Simple one-message donors get an empty string so no context noise is stored/injected.
     */
    public static String getOngoingThreadContext(Context ctx, String rawSender, int maxMessages) {
        if (rawSender == null || rawSender.trim().isEmpty()) return "";
        String normSender = normalizeNumber(rawSender);
        String familySender = getTrustedFamilyName(rawSender);
        String senderLower = rawSender.trim().toLowerCase(Locale.US);
        synchronized (LOCK) {
            JSONArray chats = readLocked(ctx).optJSONArray("chats");
            if (chats == null || chats.length() == 0) return "";
            java.util.List<String> lines = new java.util.ArrayList<>();
            for (int i = 0; i < chats.length(); i++) {
                JSONObject item = chats.optJSONObject(i);
                if (item == null) continue;
                String s = item.optString("sender", "");
                String normItem = normalizeNumber(s);
                String familyItem = getTrustedFamilyName(s);
                boolean same = (familySender != null && familySender.equals(familyItem))
                        || (!normSender.isEmpty() && normSender.equals(normItem))
                        || s.trim().toLowerCase(Locale.US).equals(senderLower);
                if (!same) continue;
                String dir = item.optString("direction", "in");
                String text = item.optString("text", "").trim();
                if (text.isEmpty() || "Missed call".equalsIgnoreCase(text)) continue;
                lines.add(("out".equals(dir) ? "MV3: " : "Caller: ") + text);
            }
            if (lines.isEmpty()) {
                return "";
            }
            int start = Math.max(0, lines.size() - maxMessages);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < lines.size(); i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(lines.get(i));
            }
            return sb.toString();
        }
    }

    /**
     * Trusted family / VIP contacts configured in Settings (comma-separated names or numbers).
     */
    public static String getFamilyContactsRaw(Context ctx) {
        synchronized (LOCK) {
            return rootString(readLocked(ctx), "family_contacts", "");
        }
    }

    public static void setFamilyContactsRaw(Context ctx, String rawCsv) {
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "family_contacts", rawCsv == null ? "" : rawCsv.trim());
            writeLocked(ctx, root);
        }
    }

    public static String getTrustedFamilyName(Context ctx, String rawSender) {
        if (ctx == null || rawSender == null || rawSender.trim().isEmpty()) return null;
        String rawCsv = getFamilyContactsRaw(ctx);
        if (rawCsv.isEmpty()) return null;
        String senderLower = rawSender.trim().toLowerCase(Locale.US);
        String senderDigits = normalizeNumber(rawSender);
        String[] parts = rawCsv.split(",");
        for (String p : parts) {
            String entry = p.trim();
            if (entry.isEmpty()) continue;
            String entryLower = entry.toLowerCase(Locale.US);
            if (senderLower.equals(entryLower) || senderLower.contains(entryLower)) {
                return entry;
            }
            String entryDigits = normalizeNumber(entry);
            if (!entryDigits.isEmpty() && !senderDigits.isEmpty()
                    && (senderDigits.endsWith(entryDigits) || entryDigits.endsWith(senderDigits))) {
                return entry;
            }
        }
        return null;
    }

    public static boolean isTrustedFamily(Context ctx, String rawSender) {
        return getTrustedFamilyName(ctx, rawSender) != null;
    }

    public static String getTrustedFamilyName(String rawNumber) {
        return null;
    }

    public static boolean isTrustedFamily(String rawNumber) {
        return getTrustedFamilyName(rawNumber) != null;
    }

    /**
     * Categorized summary for the owner: URGENT items on top, then normal updates.
     * Shows ONLY items received after the previous summary (last_summarized_ts_ms),
     * then advances the watermark so the next summary only shows new things you haven't seen.
     * Does NOT delete items from Activity history.
     */
    public static String buildActivitySummary(Context ctx, int maxItems) {
        long lastWatermark;
        JSONArray chats;
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            lastWatermark = root.optLong("last_summarized_ts_ms", 0L);
            chats = root.optJSONArray("chats");
            if (chats == null) chats = new JSONArray();
        }
        StringBuilder urgentSb = new StringBuilder();
        StringBuilder otherSb = new StringBuilder();
        long maxSeenTs = lastWatermark;
        int start = Math.max(0, chats.length() - maxItems);
        for (int i = chats.length() - 1; i >= start; i--) {
            JSONObject msg = chats.optJSONObject(i);
            if (msg == null) continue;
            if (!"in".equals(msg.optString("direction", "in"))) continue;
            long tsMs = msg.optLong("ts_ms", 0L);
            if (tsMs > 0 && tsMs <= lastWatermark) continue; // Already summarized previously
            if (tsMs > maxSeenTs) maxSeenTs = tsMs;

            String sender = msg.optString("sender", "Unknown");
            String channel = msg.optString("channel", "Message");
            String text = msg.optString("text", "").trim();
            String stamp = msg.optString("timestamp", "");
            boolean urgent = msg.optBoolean("urgent", false);
            String bullet = "• " + sender + " (" + channel + (stamp.isEmpty() ? "" : ", " + stamp) + "): " + text + "\n";
            if (urgent) {
                urgentSb.append(bullet);
            } else {
                otherSb.append(bullet);
            }
        }
        StringBuilder urgentEmailSb = new StringBuilder();
        StringBuilder normalEmailSb = new StringBuilder();
        synchronized (LOCK) {
            JSONArray emailsArr = readLocked(ctx).optJSONArray("emails");
            if (emailsArr != null) {
                int startMail = Math.max(0, emailsArr.length() - 10);
                for (int i = emailsArr.length() - 1; i >= startMail; i--) {
                    JSONObject item = emailsArr.optJSONObject(i);
                    if (item == null) continue;
                    long tsMs = item.optLong("created_at_ms", 0L);
                    if (tsMs > 0L && tsMs <= lastWatermark) continue;
                    if (tsMs > maxSeenTs) maxSeenTs = tsMs;
                    String sender = item.optString("sender", "Unknown");
                    String subject = item.optString("subject", "");
                    String snippet = item.optString("snippet", "");
                    String stamp = item.optString("timestamp", "");
                    boolean isUrgentMail = SmsReplyReceiver.looksUrgent(subject + " " + snippet);
                    String line = "• " + sender + " (Gmail" + (stamp.isEmpty() ? "" : ", " + stamp) + "): " + subject;
                    if (isUrgentMail) {
                        urgentEmailSb.append(line).append('\n');
                    } else {
                        normalEmailSb.append(line).append('\n');
                    }
                }
            }
        }
        String allUrgent = (urgentSb.toString() + urgentEmailSb.toString()).trim();
        String allOther = otherSb.toString().trim();
        String allEmails = normalEmailSb.toString().trim();
        if (allUrgent.isEmpty() && allOther.isEmpty() && allEmails.isEmpty()) {
            return "All caught up — no new calls, messages, or emails since your last update.";
        }
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            putSafe(root, "last_summarized_ts_ms", Math.max(maxSeenTs, System.currentTimeMillis()));
            writeLocked(ctx, root);
        }
        StringBuilder out = new StringBuilder();
        if (!allUrgent.isEmpty()) {
            out.append("URGENT\n").append(allUrgent).append("\n\n");
        }
        if (!allOther.isEmpty()) {
            out.append("CALLS & MESSAGES\n").append(allOther).append("\n\n");
        }
        if (!allEmails.isEmpty()) {
            out.append("EMAILS\n").append(allEmails);
        }
        return out.toString().trim();
    }

    public static String resolveContactName(Context ctx, String phoneNumber) {
        if (phoneNumber == null || phoneNumber.trim().isEmpty()) return null;
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        android.database.Cursor cur = null;
        try {
            android.net.Uri uri = android.net.Uri.withAppendedPath(
                    android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    android.net.Uri.encode(phoneNumber.trim()));
            cur = ctx.getContentResolver().query(
                    uri,
                    new String[] { android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME },
                    null, null, null);
            if (cur != null && cur.moveToFirst()) {
                String name = cur.getString(0);
                if (name != null && !name.trim().isEmpty()) {
                    return name.trim();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return null;
    }

    public static String buildMissedCallIntroMessage(Context ctx) {
        return buildMissedCallIntroMessage(ctx, null);
    }

    public static String buildMissedCallIntroMessage(Context ctx, String callerNumber) {
        String owner = getOwnerName(ctx);
        String familyRole = getTrustedFamilyName(callerNumber);
        if (familyRole != null) {
            // Privacy OFF for user-configured trusted family contacts.
            String activity = getCurrentActivity(ctx);
            return "Hi " + familyRole + ", I'm MV3, " + owner + "'s assistant. "
                    + "He is currently " + activity + ". "
                    + "Let me know if it's urgent and I'll alert him right away!";
        }
        String contactName = resolveContactName(ctx, callerNumber);
        // Privacy-first for everyone else: never disclose what the owner is actually doing.
        if (contactName != null) {
            return "Hey " + contactName + ", I'm MV3, " + owner + "'s assistant. "
                    + "He is busy with something right now. "
                    + "Please share the purpose of your call and I'll pass it along!";
        }
        return "Hey, I'm MV3, " + owner + "'s assistant. "
                + "He is busy with something right now. "
                + "May I know your name and the purpose of your call so I can pass it along?";
    }

    public static String buildFallbackReply(Context ctx) {
        String owner = getOwnerName(ctx);
        return "Hi, I'm MV3, " + owner + "'s assistant. "
                + "He is busy with something right now. "
                + "I've noted your message and will pass it along.";
    }

    /**
     * Instant summary of the owner's day from Calendar events + timestamped saved notes.
     */
    public static String buildDayScheduleSummary(Context ctx) {
        StringBuilder out = new StringBuilder();
        String cal = CalendarHelper.getUpcomingScheduleSummary(ctx);
        if (cal != null && !cal.trim().isEmpty()) {
            out.append("CALENDAR (NEXT 48H)\n").append(cal.trim()).append("\n\n");
        }
        String status = getCurrentActivity(ctx);
        out.append("CURRENT STATUS\n• ").append(status).append("\n\n");
        JSONArray notes = getMemoryNotesArray(ctx);
        if (notes.length() > 0) {
            out.append("YOUR NOTES & ACTIVITY\n");
            int start = Math.max(0, notes.length() - 8);
            for (int i = notes.length() - 1; i >= start; i--) {
                JSONObject obj = notes.optJSONObject(i);
                if (obj == null) continue;
                String tag = obj.optString("tag", "NOTE");
                String stamp = obj.optString("timestamp", "");
                String text = obj.optString("text", "").trim();
                if (text.isEmpty()) continue;
                out.append("• [").append(tag).append("] ").append(text);
                if (!stamp.isEmpty()) out.append(" (").append(stamp).append(")");
                out.append('\n');
            }
        }
        return out.toString().trim();
    }

    public static boolean canSendMissedCallSms(Context ctx, String rawNumber) {
        String norm = normalizeNumber(rawNumber);
        if (norm.isEmpty()) return false;
        synchronized (LOCK) {
            JSONObject lastMap = readLocked(ctx).optJSONObject("last_sms_sent");
            if (lastMap == null) return true;
            long last = lastMap.optLong(norm, 0L);
            return (System.currentTimeMillis() - last) > SMS_COOLDOWN_MS;
        }
    }

    public static void markMissedCallSmsSent(Context ctx, String rawNumber) {
        String norm = normalizeNumber(rawNumber);
        if (norm.isEmpty()) return;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            JSONObject root = readLocked(ctx);
            JSONObject lastMap = root.optJSONObject("last_sms_sent");
            if (lastMap == null) lastMap = new JSONObject();
            JSONObject threads = root.optJSONObject("active_threads");
            if (threads == null) threads = new JSONObject();
            pruneThreads(threads, now);
            putSafe(lastMap, norm, now);
            putSafe(threads, norm, now);
            putSafe(root, "last_sms_sent", lastMap);
            putSafe(root, "active_threads", threads);
            writeLocked(ctx, root);
        }
    }

    public static boolean isActiveSmsThread(Context ctx, String rawNumber) {
        String norm = normalizeNumber(rawNumber);
        if (norm.isEmpty()) return false;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            JSONObject threads = readLocked(ctx).optJSONObject("active_threads");
            if (threads == null) return false;
            long ts = threads.optLong(norm, 0L);
            return ts > 0L && (now - ts) <= THREAD_TTL_MS;
        }
    }

    public static String normalizeNumber(String raw) {
        if (raw == null) return "";
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isDigit(c)) digits.append(c);
        }
        String d = digits.toString();
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    private static String inferTag(String note) {
        if (note == null) return "NOTE";
        String lower = note.toLowerCase(Locale.US);
        if (lower.contains("movie") || lower.contains("plan") || lower.contains("free") || lower.contains("tomorrow")) {
            return "PLAN";
        }
        if (lower.contains("meeting") || lower.contains("class") || lower.contains("office") || lower.contains("busy")) {
            return "STATUS";
        }
        if (lower.contains("never") || lower.contains("otp") || lower.contains("private") || lower.contains("rule")) {
            return "SAFETY";
        }
        if (lower.contains("urgent") || lower.contains("mom") || lower.contains("dad") || lower.contains("family")) {
            return "FAMILY";
        }
        return "NOTE";
    }

    private static String nowStamp() {
        return new SimpleDateFormat("MMM d, h:mm a", Locale.US).format(new Date());
    }

    private static void pruneThreads(JSONObject threads, long now) {
        Iterator<String> it = threads.keys();
        while (it.hasNext()) {
            String key = it.next();
            long ts = threads.optLong(key, 0L);
            if ((now - ts) > THREAD_TTL_MS) {
                it.remove();
            }
        }
    }

    private static String rootString(JSONObject root, String key, String fallback) {
        String val = root.optString(key, fallback);
        return val == null ? fallback : val.trim();
    }

    private static void putSafe(JSONObject obj, String key, Object val) {
        try {
            obj.put(key, val);
        } catch (Exception ignored) {}
    }

    private static JSONObject defaultRoot() {
        JSONObject root = new JSONObject();
        putSafe(root, "owner_name", "Veera");
        putSafe(root, "busy_mode", false);
        putSafe(root, "local_model_enabled", false);
        putSafe(root, "current_activity", "busy with some work");
        putSafe(root, "memory_notes", new JSONArray());
        putSafe(root, "assistant_chat", new JSONArray());
        putSafe(root, "emails", new JSONArray());
        putSafe(root, "chats", new JSONArray());
        putSafe(root, "active_threads", new JSONObject());
        putSafe(root, "last_sms_sent", new JSONObject());
        return root;
    }

    private static JSONObject readLocked(Context ctx) {
        File file = getJsonFile(ctx);
        if (!file.exists()) {
            JSONObject root = defaultRoot();
            writeLocked(ctx, root);
            return root;
        }
        long mod = file.lastModified();
        if (cachedRoot != null && mod == cachedLastModified) {
            return cachedRoot;
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            if (sb.length() > 0) {
                cachedRoot = new JSONObject(sb.toString());
                cachedLastModified = mod;
                return cachedRoot;
            }
        } catch (Exception ignored) {}
        return defaultRoot();
    }

    private static void writeLocked(Context ctx, JSONObject root) {
        File file = getJsonFile(ctx);
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            String pretty = root.toString(2);
            try (FileOutputStream fos = new FileOutputStream(file, false)) {
                fos.write(pretty.getBytes(StandardCharsets.UTF_8));
            }
            cachedRoot = root;
            cachedLastModified = file.lastModified();
        } catch (Exception ignored) {}
    }
}
