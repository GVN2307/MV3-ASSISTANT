package com.veera.mv3;

import android.content.Context;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * PHASE 1: Single gate that EVERY outbound SMS and WhatsApp auto-reply must pass through.
 * Blocks spam, duplicates, near-duplicates, consecutive replies, excess turns, repeated fallbacks,
 * paused chats (30 min after owner replies), and contacts whose per-contact switch is OFF.
 */
public final class SendGate {
    public static final int MAX_AUTO_REPLIES_PER_CONVO = 3;
    public static final int MAX_EMERGENCY_EXTRA = 1;
    public static final long OWNER_PAUSE_MS = 30L * 60L * 1000L; // 30 minutes
    public static final long CONVO_RESET_MS = 6L * 60L * 60L * 1000L; // 6-hour idle reset

    private static final Object LOCK = new Object();
    private static final Map<String, Long> pausedUntilMs = new HashMap<>();
    private static final Set<String> seenNotifFingerprints = new HashSet<>();

    public static final class Decision {
        public final boolean allowed;
        public final String reason;

        private Decision(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }

        public static Decision allow() {
            return new Decision(true, "allowed");
        }

        public static Decision block(String reason) {
            return new Decision(false, reason);
        }
    }

    private SendGate() {}

    public static String canonicalKey(String rawSender) {
        if (rawSender == null) return "";
        String fam = AgentMemoryStore.getTrustedFamilyName(rawSender);
        if (fam != null) return fam.toLowerCase(Locale.US);
        String digits = AgentMemoryStore.normalizeNumber(rawSender);
        if (!digits.isEmpty()) return digits;
        return rawSender.trim().toLowerCase(Locale.US);
    }

    /** Returns true if this notification (or updated duplicate) was already processed. */
    public static boolean markNotificationSeen(String notifKey, String sender, String text) {
        String fp = (notifKey == null ? "" : notifKey) + "|" + canonicalKey(sender) + "|"
                + (text == null ? "" : text.trim().toLowerCase(Locale.US));
        synchronized (LOCK) {
            if (seenNotifFingerprints.contains(fp)) {
                return true;
            }
            if (seenNotifFingerprints.size() > 256) {
                seenNotifFingerprints.clear();
            }
            seenNotifFingerprints.add(fp);
            return false;
        }
    }

    /** Pause auto-replies for a chat for 30 minutes (e.g., when owner types in that chat). */
    public static void pauseChatForOwner(Context ctx, String sender) {
        String key = canonicalKey(sender);
        if (key.isEmpty()) return;
        long until = System.currentTimeMillis() + OWNER_PAUSE_MS;
        synchronized (LOCK) {
            pausedUntilMs.put(key, until);
        }
        AgentMemoryStore.setChatPausedUntil(ctx, key, until);
    }

    public static boolean isChatPaused(Context ctx, String sender) {
        String key = canonicalKey(sender);
        if (key.isEmpty()) return false;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            Long mem = pausedUntilMs.get(key);
            if (mem != null && now < mem) return true;
        }
        long persisted = AgentMemoryStore.getChatPausedUntil(ctx, key);
        if (persisted > now) {
            synchronized (LOCK) {
                pausedUntilMs.put(key, persisted);
            }
            return true;
        }
        return false;
    }

    /**
     * Central send gate: EVERY outbound SMS / WhatsApp auto-reply MUST pass this check.
     */
    public static Decision check(
            Context ctx,
            String sender,
            String candidateReply,
            String source,
            boolean isEmergency
    ) {
        if (candidateReply == null || candidateReply.trim().isEmpty()) {
            return Decision.block("empty_reply");
        }
        if (!AgentMemoryStore.isAgentEnabled(ctx)) {
            return Decision.block("busy_mode_off");
        }
        if (!AgentMemoryStore.isContactAutoReplyEnabled(ctx, sender)) {
            return Decision.block("contact_switch_off");
        }
        if (isChatPaused(ctx, sender)) {
            return Decision.block("paused_by_owner_30m");
        }

        String key = canonicalKey(sender);
        JSONArray chats = AgentMemoryStore.getRecentChats(ctx, 100); // newest-first
        int sentCount = 0;
        int fallbackCount = 0;
        String lastDirection = null;
        long prevTsMs = -1L;

        for (int i = 0; i < chats.length(); i++) {
            JSONObject msg = chats.optJSONObject(i);
            if (msg == null) continue;
            if (!key.equals(canonicalKey(msg.optString("sender", "")))) continue;

            long tsMs = msg.optLong("created_at_ms", 0L);
            if (prevTsMs > 0L && tsMs > 0L && (prevTsMs - tsMs) >= CONVO_RESET_MS) {
                break; // 6-hour gap starts a new conversation
            }
            if (tsMs > 0L) {
                prevTsMs = tsMs;
            }

            String dir = msg.optString("direction", "in");
            String text = msg.optString("text", "").trim();
            String msgSrc = msg.optString("source", "");
            if ("Missed call".equalsIgnoreCase(text)) continue;

            if (lastDirection == null) {
                lastDirection = dir;
            }
            if ("out".equals(dir) && !"draft".equals(msgSrc) && !msgSrc.startsWith("blocked:")) {
                sentCount++;
                if ("fallback".equals(msgSrc)) {
                    fallbackCount++;
                }
                if (isSameOrNearDuplicate(candidateReply, text)) {
                    return Decision.block("duplicate_or_near_duplicate");
                }
            }
        }

        // Never send two replies without a new message from them in between
        if ("out".equals(lastDirection)) {
            return Decision.block("no_new_incoming_since_last_reply");
        }

        // Fallback goes out at most once per conversation
        if ("fallback".equals(source) && fallbackCount >= 1) {
            AlertNotifier.notifyUrgent(ctx, sender + " (Fallback stopped)",
                    "Already sent 1 fallback reply; staying silent for your review.");
            return Decision.block("fallback_limit_reached");
        }

        // Max 3 auto-replies per conversation (+1 extra safety reply for emergencies)
        int maxAllowed = isEmergency ? (MAX_AUTO_REPLIES_PER_CONVO + MAX_EMERGENCY_EXTRA) : MAX_AUTO_REPLIES_PER_CONVO;
        if (sentCount >= maxAllowed) {
            return Decision.block("max_replies_reached_" + maxAllowed);
        }

        return Decision.allow();
    }

    static boolean isSameOrNearDuplicate(String a, String b) {
        String na = normalizeText(a);
        String nb = normalizeText(b);
        if (na.isEmpty() || nb.isEmpty()) return false;
        if (na.equals(nb)) return true;

        Set<String> wa = wordSet(na);
        Set<String> wb = wordSet(nb);
        if (wa.isEmpty() || wb.isEmpty()) return false;
        int overlap = 0;
        for (String w : wa) {
            if (wb.contains(w)) overlap++;
        }
        double union = wa.size() + wb.size() - overlap;
        return union > 0 && (overlap / union) >= 0.80;
    }

    private static String normalizeText(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static Set<String> wordSet(String s) {
        Set<String> out = new HashSet<>();
        for (String tok : s.split(" ")) {
            if (!tok.isEmpty()) out.add(tok);
        }
        return out;
    }
}
