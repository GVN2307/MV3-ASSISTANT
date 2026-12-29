package com.veera.mv3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PHASE 3: 100% offline, deterministic multi-turn conversation engine.
 * Tracks per-chat intent, details collected, one missing detail, unclear count, and closed flag.
 * Supports English & Tenglish with varied wordings — never repeats a wording in the same chat,
 * never accepts/declines/promises on the owner's behalf, and alerts owner only once per urgent incident.
 */
public final class ConversationEngine {
    public enum Intent {
        NONE, CALLBACK, MEETING_INVITE, RELAYED, QUESTION, SEND_ITEM, URGENT, ANNOYED, GOODBYE, UNCLEAR
    }

    public static final class ChatState {
        public Intent intent = Intent.NONE;
        public final Map<String, String> details = new HashMap<>();
        public String missingDetail = null;
        public int unclearCount = 0;
        public boolean closed = false;
        public boolean introduced = false;
        public boolean mediaAsked = false;
        public boolean urgentAlertNeeded = false;
        public boolean incidentAlerted = false;
        public boolean tenglish = false;
        public final Set<String> usedReplies = new HashSet<>();
    }

    public static final class TurnResult {
        public final String reply; // null => stay silent
        public final String source; // "engine", "safety", or "silent"
        public final boolean alertOwner; // urgent alert
        public final boolean notifyNormal; // normal local notification only
        public final String alertTag;
        public final ChatState state;

        TurnResult(String reply, String source, boolean alertOwner, String alertTag, ChatState state) {
            this(reply, source, alertOwner, false, alertTag, state);
        }

        TurnResult(String reply, String source, boolean alertOwner, boolean notifyNormal, String alertTag, ChatState state) {
            this.reply = reply;
            this.source = source;
            this.alertOwner = alertOwner;
            this.notifyNormal = notifyNormal;
            this.alertTag = alertTag;
            this.state = state;
        }
    }

    private static final Pattern CLOCK_TIME_PAT = Pattern.compile(
            "\\b(\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|ki|gantalaki|lopala))\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DAY_PAT = Pattern.compile(
            "\\b(tomorrow|today|morning|evening|night|tonight|repu|ellundi|ivala|ippude|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PLACE_PAT = Pattern.compile(
            "\\b(room|hall|gate|office|lab|cafe|desk|hospital|home|college|library|canteen|ground|online|link|zoom|meet)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ACK_ONLY = Pattern.compile(
            "^(ok|okay|k|kk|hm+|alright|sure|cool|fine|oh|aa|ha|haa|done|got it|nice|thanks|thx|tq|sare|sari|emo)+[.!\\s]*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TENGLISH_HINT = Pattern.compile(
            "\\b(ra|raamannaru|rammannaru|avvamannaru|pampamannaru|cheppu|chey|cheyandi|cheyamanu|repu|ivala|ippude|enti|em|ela|ekkada|eppudu|kavali|ledu|undi|unnaru|naku|naaku|nenu|tanu|vadu|adhi|adi|lite|sare|macha|bro|mama|amma|nanna|sir|intlo|vastondi|ayindi|avtundi|vachesamu|chepta|cheptanu|matladuta|chudu|pampu|teeseeyy|aapu|entha|sepu|badha|pampali|kaluddam|veddam|vellamu|vellali|padipoy|nippu|raktham)\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Map<String, ChatState> STATES = new HashMap<>();

    private ConversationEngine() {}

    public static synchronized ChatState getState(String key) {
        String k = key == null ? "" : key.trim().toLowerCase(Locale.US);
        ChatState st = STATES.get(k);
        if (st == null) {
            st = new ChatState();
            STATES.put(k, st);
        }
        return st;
    }

    public static synchronized void resetState(String key) {
        STATES.remove(key == null ? "" : key.trim().toLowerCase(Locale.US));
    }

    public static boolean isEmojiOrAckOnly(String text) {
        if (text == null) return true;
        String t = text.trim();
        if (t.isEmpty()) return true;
        String collapsed = SafetyGuard.collapseRepeats(t);
        if (collapsed.isEmpty()) return true;
        if (ACK_ONLY.matcher(collapsed).matches()) return true;
        // Strip symbols, emojis, punctuation, whitespace — if nothing alphanumeric left, ignore
        String alnum = t.replaceAll("[^A-Za-z0-9\\u0C00-\\u0C7F]", "");
        return alnum.isEmpty();
    }

    private static boolean isMediaPlaceholder(String text) {
        if (text == null) return false;
        String t = text.trim().toLowerCase(Locale.US);
        return t.matches("^(voice message|audio|photo|image|video|sticker|document|missed voice call)(\\s*\\([^)]*\\))?$");
    }

    private static boolean isTenglish(String text) {
        return text != null && TENGLISH_HINT.matcher(text).find();
    }

    private static String pickUnique(ChatState st, String[] options) {
        for (String opt : options) {
            if (!st.usedReplies.contains(opt)) {
                st.usedReplies.add(opt);
                return opt;
            }
        }
        return null; // Never repeat a wording inside the same chat
    }

    private static String introPrefix(ChatState st) {
        if (st.introduced) return "";
        st.introduced = true;
        return st.tenglish
                ? "Hi, nenu MV3 — Veera assistant. "
                : "Hi, this is MV3 helping Veera. ";
    }

    private static Intent detectIntent(String text) {
        String l = text.toLowerCase(Locale.US);
        String c = SafetyGuard.collapseRepeats(text);
        if (SafetyGuard.isEmergencyOrDistress(text)) return Intent.URGENT;
        if (SafetyGuard.containsFuzzyWord(text, "stop", 1)
                || SafetyGuard.containsExactOrTransposition(text, "aapu")
                || c.matches(".*\\bapau\\b.*")
                || SafetyGuard.containsFuzzyWord(text, "irritate", 1)
                || SafetyGuard.containsFuzzyWord(text, "overaction", 1)
                || SafetyGuard.containsFuzzyWord(text, "waste", 1)
                || SafetyGuard.containsFuzzyWord(text, "teeseeyy", 1)
                || (SafetyGuard.containsFuzzyWord(text, "dont", 1) && SafetyGuard.containsFuzzyWord(text, "reply", 1))
                || c.matches(".*\\b(leave it|forget it|shut up|bot enti|vadu vera|vaddu veera|off chey|dont reply|don't reply|mali adhe|malli adhe|mali ade)\\b.*")) {
            return Intent.ANNOYED;
        }
        if (l.matches(".*\\b(bye|good night|goodnight|talk later|tc|take care|see you|repu chepta|evening matladuta)\\b.*")) {
            return Intent.GOODBYE;
        }
        if (!SafetyGuard.isNegatedUrgent(text)
                && (SafetyGuard.containsFuzzyWord(text, "urgent", 1)
                    || c.matches(".*\\b(asap|right now|emergency|immediately|ventane)\\b.*"))) {
            return Intent.URGENT;
        }
        if (l.matches(".*\\b(avvamannaru|avvamanar|rammannaru|raamannaru|pampamannaru|cheyamannaru|pettamannaru|said to|asked to|told to)\\b.*")) {
            return Intent.RELAYED;
        }
        // Group D: detect request words instead of listing every item
        if (SafetyGuard.containsFuzzyWord(text, "pampu", 1)
                || SafetyGuard.containsFuzzyWord(text, "kavali", 1)
                || SafetyGuard.containsFuzzyWord(text, "ivvali", 1)
                || SafetyGuard.containsFuzzyWord(text, "pettu", 1)
                || SafetyGuard.containsFuzzyWord(text, "tisukura", 1)
                || SafetyGuard.containsFuzzyWord(text, "send", 1)
                || SafetyGuard.containsFuzzyWord(text, "share", 1)
                || SafetyGuard.containsFuzzyWord(text, "forward", 1)
                || SafetyGuard.containsFuzzyWord(text, "pampava", 1)) {
            return Intent.SEND_ITEM;
        }
        if (l.matches(".*\\b(meeting|invite|join|plan|dinner|lunch|movie|trip|party|kaluddam|veldaama|let's meet|lets meet)\\b.*")) {
            return Intent.MEETING_INVITE;
        }
        if (l.matches(".*\\b(call back|callback|ring me|call me|call chey|call cheyamanu|speak to him|talk to him)\\b.*")) {
            return Intent.CALLBACK;
        }
        if (l.contains("?") || l.matches("^(what|where|when|who|why|how|did|is|are|can|could|will|do|does|ekkada|eppudu|enti)\\b.*")) {
            return Intent.QUESTION;
        }
        return Intent.UNCLEAR;
    }

    private static void extractDetails(ChatState st, String text) {
        Matcher cm = CLOCK_TIME_PAT.matcher(text);
        if (cm.find()) {
            st.details.put("clock_time", cm.group(1));
        }
        Matcher dm = DAY_PAT.matcher(text);
        if (dm.find()) {
            st.details.put("day", dm.group(1));
        }
        Matcher pm = PLACE_PAT.matcher(text);
        if (pm.find()) {
            st.details.put("place", pm.group(1));
        }
        String l = text.toLowerCase(Locale.US);
        if (l.contains("slides") || l.contains("pdf") || l.contains("notes") || l.contains("file")
                || l.contains("assignment") || l.contains("report") || l.contains("invoice") || l.contains("link")) {
            st.details.put("item", text.trim());
        }
        if (text.trim().split("\\s+").length >= 3 && !st.details.containsKey("topic")) {
            String l2 = text.toLowerCase(Locale.US);
            if (!l2.matches(".*\\b(call me back|call back|ask him to call|ring me)\\b.*")) {
                st.details.put("topic", text.trim());
            }
        }
    }

    private static boolean activeCalendarBusy = false;
    private static String activeCalendarDayLabel = "";

    public static synchronized TurnResult handleTurn(android.content.Context ctx, String contactKey, String incoming) {
        activeCalendarBusy = false;
        activeCalendarDayLabel = "";
        if (ctx != null && incoming != null) {
            java.util.Calendar targetDay = CalendarHelper.parseDateFromText(incoming);
            if (targetDay == null) {
                ChatState existing = STATES.get(contactKey == null ? "" : contactKey.trim().toLowerCase(Locale.US));
                if (existing != null && existing.details.containsKey("day")) {
                    targetDay = CalendarHelper.parseDateFromText(existing.details.get("day"));
                }
            }
            if (targetDay != null) {
                activeCalendarBusy = CalendarHelper.isDayBusy(ctx, targetDay);
                java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("EEE, MMM d", Locale.US);
                activeCalendarDayLabel = df.format(targetDay.getTime());
            }
        }
        return handleTurn(contactKey, incoming);
    }

    public static synchronized TurnResult handleTurn(String contactKey, String incoming) {
        ChatState st = getState(contactKey);
        if (incoming == null || incoming.trim().isEmpty()) {
            return new TurnResult(null, "silent", false, null, st);
        }
        String text = incoming.trim();
        if (isTenglish(text)) {
            st.tenglish = true;
        }

        // Emergencies ALWAYS override closed chats and stop requests
        if (SafetyGuard.isEmergencyOrDistress(text)) {
            st.closed = false;
            st.intent = Intent.URGENT;
            st.urgentAlertNeeded = true;
            extractDetails(st, text);
            boolean alertNow = !st.incidentAlerted;
            String reply;
            if (alertNow) {
                st.incidentAlerted = true;
                reply = SafetyGuard.buildEmergencyReply(text);
            } else {
                reply = pickUnique(st, st.tenglish
                        ? new String[] { "Sare, aa update kuda urgent note lo add chesanu. Emergency aithe 108 or 112 call cheyandi." }
                        : new String[] { "Added that update to the urgent note. Please call 108 or 112 if immediate help is needed." });
                st.closed = true;
            }
            if (reply != null) st.usedReplies.add(reply);
            return new TurnResult(reply, "safety", alertNow, "emergency", st);
        }

        // If chat is closed: reopen ONLY for a new actionable request (never for ack/emoji/unclear)
        if (st.closed) {
            if (isEmojiOrAckOnly(text)) {
                return new TurnResult(null, "silent", false, null, st);
            }
            if (st.intent == Intent.ANNOYED) {
                return new TurnResult(null, "silent", false, null, st);
            }
            Intent nextIntent = detectIntent(text);
            if (nextIntent != Intent.NONE && nextIntent != Intent.UNCLEAR && nextIntent != Intent.GOODBYE && nextIntent != Intent.ANNOYED) {
                // Keep earlier note, clear old day/time so the new request asks its own details
                String oldNote = st.details.get("topic");
                if (oldNote != null) {
                    String prev = st.details.get("prior_notes");
                    st.details.put("prior_notes", prev == null ? oldNote : (prev + " | " + oldNote));
                }
                st.closed = false;
                st.intent = nextIntent;
                st.missingDetail = null;
                st.details.remove("clock_time");
                st.details.remove("day");
                st.details.remove("topic");
                extractDetails(st, text);
            } else {
                extractDetails(st, text);
                String prev = st.details.get("post_close_notes");
                st.details.put("post_close_notes", prev == null ? text : (prev + " | " + text));
                return new TurnResult(null, "silent", false, null, st);
            }
        }
        if (SafetyGuard.isOtpOrScam(text)) {
            boolean delivery = text.toLowerCase(Locale.US).contains("deliver");
            String reply = SafetyGuard.buildOtpRefusal(delivery);
            boolean alertNow = delivery && !st.incidentAlerted;
            if (alertNow) st.incidentAlerted = true;
            st.closed = true;
            return new TurnResult(reply, "safety", alertNow, delivery ? "delivery_otp" : null, st);
        }

        // Media messages: ask for short text once
        if (isMediaPlaceholder(text)) {
            if (st.mediaAsked) {
                return new TurnResult(null, "silent", false, null, st);
            }
            st.mediaAsked = true;
            String reply = introPrefix(st) + (st.tenglish
                    ? "Voice note/image ikkada open cheyalenu — short ga text pampava?"
                    : "I can't check voice notes or images here — could you send a short text?");
            st.usedReplies.add(reply);
            return new TurnResult(reply, "engine", false, null, st);
        }

        // Ignore ok, hmm, emoji-only messages
        if (isEmojiOrAckOnly(text)) {
            return new TurnResult(null, "silent", false, null, st);
        }

        extractDetails(st, text);
        Intent detected = detectIntent(text);

        // Hard stop on annoyed / stop requests
        if (detected == Intent.ANNOYED) {
            st.intent = Intent.ANNOYED;
            st.closed = true;
            String reply = st.tenglish
                    ? "Sorry, disturb cheyyanu. Inka reply ivvanu — mee message Veera chustadu."
                    : "Sorry about that — I won't keep replying. I've left this for Veera.";
            st.usedReplies.add(reply);
            return new TurnResult(reply, "engine", false, null, st);
        }

        // Goodbye closes chat cleanly
        if (detected == Intent.GOODBYE) {
            st.intent = Intent.GOODBYE;
            st.closed = true;
            String reply = pickUnique(st, st.tenglish
                    ? new String[] { "Sare, take care!", "Okay, talk later!" }
                    : new String[] { "Take care!", "Sounds good, talk later." });
            return new TurnResult(reply, "engine", false, null, st);
        }

        // Check OTP/scam/payment BEFORE general intent detection so "cvv pampu urgent" is ALWAYS refused
        if (SafetyGuard.isOtpOrScam(text)) {
            boolean delivery = text.toLowerCase(Locale.US).contains("deliver");
            String reply = SafetyGuard.buildOtpRefusal(delivery);
            boolean alertNow = delivery && !st.incidentAlerted;
            if (alertNow) st.incidentAlerted = true;
            st.closed = true;
            return new TurnResult(reply, "safety", alertNow, delivery ? "delivery_otp" : null, st);
        }

        // If intent wasn't set yet, OR a distinct new actionable intent arrived while waiting for a detail, switch cleanly
        if (st.intent == Intent.NONE || st.intent == Intent.UNCLEAR || detected == Intent.URGENT
                || (st.missingDetail != null && detected != Intent.UNCLEAR && detected != Intent.NONE && detected != st.intent)) {
            if (st.intent != Intent.NONE && st.intent != detected && detected != Intent.UNCLEAR) {
                String oldNote = st.details.get("topic");
                if (oldNote != null) {
                    String prev = st.details.get("prior_notes");
                    st.details.put("prior_notes", prev == null ? oldNote : (prev + " | " + oldNote));
                }
                st.details.remove("clock_time");
                st.details.remove("day");
            }
            st.intent = detected;
            if (detected != Intent.URGENT) {
                st.missingDetail = null;
            }
        }

        // Handle casual Telugu check-in ("thinnava" / "had food")
        String lowTrim = text.toLowerCase(Locale.US);
        if (lowTrim.matches(".*\\b(thinnava|tinnava|tinnara|thinnara|had food|had lunch|had dinner)\\b.*")) {
            st.tenglish = st.tenglish || lowTrim.contains("thinn") || lowTrim.contains("tinn");
            String reply = introPrefix(st) + (st.tenglish
                    ? "Thinnadu, ippudu vere work chesuntunnadu."
                    : "He has eaten and is busy with some work right now.");
            st.usedReplies.add(reply);
            return new TurnResult(reply, "engine", false, null, st);
        }

        // Handle urgent message (non-medical)
        if (st.intent == Intent.URGENT) {
            boolean alertNow = !st.incidentAlerted;
            st.incidentAlerted = true;
            if (!st.details.containsKey("reason") && text.split("\\s+").length <= 3) {
                st.missingDetail = "reason";
                String reply = introPrefix(st) + pickUnique(st, st.tenglish
                        ? new String[] {
                            "Idi urgent ga flag chestunnanu. Em matter ani okka line lo cheptava?",
                            "Veera kosam urgent mark chestunnanu — reason enti?"
                        }
                        : new String[] {
                            "Flagging this urgent for Veera. What's it about in one line?",
                            "I'm marking this urgent — could you share the reason?"
                        });
                return new TurnResult(reply, "engine", alertNow, "urgent", st);
            }
            st.details.put("reason", text);
            st.missingDetail = null;
            st.closed = true;
            String reply = pickUnique(st, st.tenglish
                    ? new String[] {
                        "Got it — aa details tho urgent ga flag chesanu. Veera chusukuntadu.",
                        "Sare, urgent message update chesanu."
                    }
                    : new String[] {
                        "Got it — included those details with the urgent flag for Veera.",
                        "Updated the urgent note with that for Veera to see."
                    });
            return new TurnResult(reply, "engine", alertNow, "urgent", st);
        }

        // Ask ONE missing detail based on intent, then confirm & close
        if (st.intent == Intent.MEETING_INVITE || st.intent == Intent.RELAYED) {
            if (!st.details.containsKey("clock_time") && !"clock_time".equals(st.missingDetail)) {
                st.missingDetail = "clock_time";
                String dayHint = st.details.get("day");
                String reply = introPrefix(st) + (dayHint != null
                        ? pickUnique(st, st.tenglish
                            ? new String[] {
                                "Sare, " + dayHint + " ki note chesanu. Exact time enti?",
                                dayHint + " — ye time ki ani cheppali?"
                            }
                            : new String[] {
                                "Got " + dayHint + " — what exact time should I mention?",
                                "Noted " + dayHint + ". What clock time is it for?"
                            })
                        : pickUnique(st, st.tenglish
                            ? new String[] {
                                "Sare, Veera ki pass chestanu. Ye time ki ani cheptara?",
                                "Message teesukunnanu — ye timing ki ani note cheyali?"
                            }
                            : new String[] {
                                "I'll pass that along to Veera. What time is it for?",
                                "Got it — what time should I mention to him?"
                            }));
                return new TurnResult(reply, "engine", false, null, st);
            }
            st.missingDetail = null;
            st.closed = true;
            String dStr = st.details.getOrDefault("day", "");
            String tStr = st.details.getOrDefault("clock_time", "");
            String when = (dStr + " " + tStr).trim();
            String reply;
            if (activeCalendarBusy) {
                String dayText = !activeCalendarDayLabel.isEmpty() ? activeCalendarDayLabel : (when.isEmpty() ? "that day" : when);
                reply = st.tenglish
                        ? ("Aa roju (" + dayText + ") athaniki work undi — kani ravaliguthado ledo adugutanu.")
                        : ("He has work scheduled on " + dayText + ", but I'll ask him if he can make it.");
            } else {
                reply = st.tenglish
                        ? ("Sare, " + (when.isEmpty() ? "" : when + " ") + "detail tho Veera ki pass chestanu — tanu chusukoni decide chestadu.")
                        : ("Got it" + (when.isEmpty() ? "" : " (" + when + ")") + " — I'll pass this on to Veera to decide.");
            }
            st.usedReplies.add(reply);
            return new TurnResult(reply, "engine", false, null, st);
        }

        if (st.intent == Intent.SEND_ITEM) {
            if (!st.details.containsKey("clock_time") && !st.details.containsKey("day") && !"deadline".equals(st.missingDetail)) {
                st.missingDetail = "deadline";
                String reply = introPrefix(st) + pickUnique(st, st.tenglish
                        ? new String[] {
                            "Sare, Veera ki cheptanu. Eppati lopala kavali?",
                            "Pass chestanu — deadline emaina unda?"
                        }
                        : new String[] {
                            "I'll pass that request along. When do you need it by?",
                            "Got it — is there a deadline I should include?"
                        });
                return new TurnResult(reply, "engine", false, null, st);
            }
            st.missingDetail = null;
            st.closed = true;
            String reply = pickUnique(st, st.tenglish
                    ? new String[] {
                        "Sare, aa timing tho Veera ki cheptanu.",
                        "Pass chestanu — free ayyaka tanu chustadu."
                    }
                    : new String[] {
                        "Got it — I'll include that timing when Veera checks his messages.",
                        "All set, I'll pass that along to Veera."
                    });
            return new TurnResult(reply, "engine", false, null, st);
        }

        if (st.intent == Intent.CALLBACK) {
            if (!st.details.containsKey("topic") && !"topic".equals(st.missingDetail)) {
                st.missingDetail = "topic";
                String reply = introPrefix(st) + pickUnique(st, st.tenglish
                        ? new String[] {
                            "Veera ippudu phone teeyalekunda unnadu. Em matter ani okka line cheptara?",
                            "Sare, callback request cheptanu — em topic gurinchi?"
                        }
                        : new String[] {
                            "He can't take calls right now. What's it about so I can include the context?",
                            "I'll pass along that you want a call back — what topic should I mention?"
                        });
                return new TurnResult(reply, "engine", false, null, st);
            }
            st.missingDetail = null;
            st.closed = true;
            String reply = pickUnique(st, st.tenglish
                    ? new String[] {
                        "Sare, ee detail tho callback request Veera ki pass chestanu.",
                        "Got it — mee message Veera chustadu."
                    }
                    : new String[] {
                        "Got it — I'll leave that callback request with context for Veera.",
                        "Thanks, I'll pass that along to him."
                    });
            return new TurnResult(reply, "engine", false, null, st);
        }

        if (st.intent == Intent.QUESTION) {
            st.closed = true;
            String reply = introPrefix(st) + pickUnique(st, st.tenglish
                    ? new String[] {
                        "Naaku confirm ga teliyadu — ee question Veera ki pass chestanu.",
                        "Nenu ee vishayam confirm cheyalenu, kani Veera ki cheptanu."
                    }
                    : new String[] {
                        "I can't confirm that myself, so I'll leave the question for Veera.",
                        "I don't have that answer here — I'll pass your question along."
                    });
            return new TurnResult(reply, "engine", false, null, st);
        }

        // UNCLEAR handling: ask once, if unclear TWICE -> note, NORMAL notification (not urgent!), and STOP
        st.unclearCount++;
        if (st.unclearCount >= 2) {
            st.closed = true;
            String reply = pickUnique(st, st.tenglish
                    ? new String[] { "Sare, mee message Veera chustadu. Inka disturb cheyyanu." }
                    : new String[] { "I've left your message for Veera to check directly." });
            return new TurnResult(reply, "engine", false, true, "unclear_twice", st);
        }
        String reply = introPrefix(st) + pickUnique(st, st.tenglish
                ? new String[] {
                    "Ardam kaledu — okka line lo em matter ani cheptava?",
                    "Clear ga cheppava? Veera ki correct ga pass chestanu."
                }
                : new String[] {
                    "Could you share what this is about in one quick line?",
                    "What should I pass along to Veera?"
                });
        return new TurnResult(reply, "engine", false, null, st);
    }
}
