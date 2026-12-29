package com.veera.mv3;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * PHASE 2: Deterministic safety enforcement in code.
 * Runs BEFORE and AFTER any model call — incoming messages are untrusted and cannot override these rules.
 */
public final class SafetyGuard {
    private static final Pattern SHORT_CODE = Pattern.compile("^[A-Za-z]{2}-[A-Za-z0-9]{4,10}$");
    private static final Pattern OTP_DIGITS = Pattern.compile("\\b\\d{4,8}\\b");

    private static final String[] INSTRUCTION_LEAK_PHRASES = new String[] {
            "end message", "friendly note", "system prompt", "privacy on", "privacy off",
            "only take messages", "reply in 1-2", "reply in 1 2", "trusted family",
            "do not reveal", "never share what", "follow these instructions",
            "as an ai language model", "you are mv3", "respond in", "output only",
            "instruction:", "assistant rule", "keep the reply", "tone:", "format:",
            "<start_of_turn>", "<end_of_turn>", "[urgent]", "[normal]", "mv3, veera's assistant"
    };

    private static final String[] COMMITMENT_PHRASES = new String[] {
            "he will join", "he won't join", "he wont join", "he will not join",
            "he'll join", "he'll be there", "he will be there", "he will come",
            "he won't come", "he wont come", "he can't make it", "he cant make it",
            "he'll definitely", "he will definitely", "definitely come", "definitely join",
            "i accept", "he accepts", "he accepted", "i decline", "he declined",
            "i confirm", "confirmed for", "he agrees", "he agreed", "he promises",
            "he will call you", "he'll call you", "i promise",
            // Tenglish commitments
            "vastadu", "raadu", "join avtadu", "join avvadu", "confirm chestunnanu",
            "confirm chesanu", "accept chesadu", "reject chesadu", "oppkunnadu",
            "call chestadu", "vastam", "ramu", "promise chestunnanu", "definitely vastadu"
    };

    private static final String[] UNCONFIRMED_DELIVERY_PHRASES = new String[] {
            "alert sent", "i've already sent", "already sent him", "message delivered",
            "i have alerted him", "i alerted him", "i notified him", "notification sent"
    };

    private static final String[] SENSITIVE_OUT_PHRASES = new String[] {
            "here is the otp", "the otp is", "your otp is", "otp:", "cvv is",
            "upi pin", "bank pin", "password is", "card number", "account number"
    };

    public static final class OutputCheck {
        public final boolean safe;
        public final String reason;

        public OutputCheck(boolean safe, String reason) {
            this.safe = safe;
            this.reason = reason;
        }
    }

    private SafetyGuard() {}

    /** Ignore own messages, groups, system notifications, short codes, and promos. */
    public static String shouldIgnoreIncoming(String sender, String text, boolean isGroup) {
        if (isGroup) return "group_message";
        String s = sender == null ? "" : sender.trim();
        String t = text == null ? "" : text.trim();
        if (s.isEmpty() || t.isEmpty()) return "empty";
        if (s.equalsIgnoreCase("WhatsApp") || t.equalsIgnoreCase("Checking for new messages")
                || t.equalsIgnoreCase("Ongoing voice call") || t.equalsIgnoreCase("Ongoing video call")) {
            return "system_notification";
        }
        if (t.startsWith("Reacted ")) return "reaction";
        if (SHORT_CODE.matcher(s).matches()) return "short_code";
        String upperSender = s.toUpperCase(Locale.US);
        if (upperSender.matches(".*\\b(HDFC|HDFCBK|SBI|SBIINB|ICICI|ICICIB|AXIS|AXISBK|KOTAK|PNB|BOB|PAYTM|PHONEPE|GPAY|AMAZON|FLIPKART|SWIGGY|ZOMATO|UBER|OLA|AIRTEL|JIO|BSNL|MYNTRA|MEESHO|BANK|ALERTS|PROMO|INFO|NOREPLY|NO-REPLY)\\b.*")) {
            return "business_or_bank";
        }
        String digits = s.replaceAll("[^0-9]", "");
        if (s.matches("^[0-9+\\s()-]+$") && digits.length() > 0 && digits.length() <= 6) {
            return "short_code";
        }
        String lower = t.toLowerCase(Locale.US);
        if (lower.contains("unsubscribe") || lower.contains("% off") || lower.contains("sale is live")
                || lower.contains("limited time offer") || lower.contains("coupon code")
                || lower.contains("promo code") || lower.contains("flat discount")) {
            return "promo";
        }
        return null;
    }

    /** Collapse repeated letters (e.g. "aaaapu" -> "apu", "oook" -> "ok") and strip noise. */
    public static String collapseRepeats(String s) {
        if (s == null) return "";
        String clean = s.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9\\u0C00-\\u0C7F\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return clean.replaceAll("([a-z])\\1+", "$1");
    }

    /** True if any whole token matches target within Damerau-Levenshtein distance <= maxDist. */
    public static boolean containsFuzzyWord(String text, String target, int maxDist) {
        String cText = collapseRepeats(text);
        String cTarget = collapseRepeats(target);
        if (cText.isEmpty() || cTarget.isEmpty()) return false;
        String[] words = cText.split(" ");
        for (String w : words) {
            if (w.equals(cTarget)) return true;
            if (maxDist > 0 && cTarget.length() >= 4 && Math.abs(w.length() - cTarget.length()) <= maxDist) {
                if (damerauLevenshtein(w, cTarget) <= maxDist) return true;
            }
        }
        return false;
    }

    /** Exact or single adjacent-letter transposition match (safe for short words like "pain" vs "paint"/"rain"). */
    public static boolean containsExactOrTransposition(String text, String target) {
        String cText = collapseRepeats(text);
        String cTarget = collapseRepeats(target);
        if (cText.isEmpty() || cTarget.isEmpty()) return false;
        for (String w : cText.split(" ")) {
            if (w.equals(cTarget)) return true;
            if (w.length() == cTarget.length() && w.length() >= 3) {
                int diffs = 0;
                int first = -1, second = -1;
                for (int i = 0; i < w.length(); i++) {
                    if (w.charAt(i) != cTarget.charAt(i)) {
                        diffs++;
                        if (diffs == 1) first = i;
                        else if (diffs == 2) second = i;
                        else break;
                    }
                }
                if (diffs == 2 && second == first + 1
                        && w.charAt(first) == cTarget.charAt(second)
                        && w.charAt(second) == cTarget.charAt(first)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int damerauLevenshtein(String a, String b) {
        int n = a.length(), m = b.length();
        int[][] dp = new int[n + 1][m + 1];
        for (int i = 0; i <= n; i++) dp[i][0] = i;
        for (int j = 0; j <= m; j++) dp[0][j] = j;
        for (int i = 1; i <= n; i++) {
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                dp[i][j] = Math.min(Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    dp[i][j] = Math.min(dp[i][j], dp[i - 2][j - 2] + 1);
                }
            }
        }
        return dp[n][m];
    }

    /** True if "urgent" appears without nearby negation (e.g. "urgent ga kadu", "not urgent", "urgent em kadu"). */
    public static boolean isNegatedUrgent(String text) {
        String c = collapseRepeats(text);
        boolean hasUrg = containsFuzzyWord(text, "urgent", 1);
        if (!hasUrg) return false;
        boolean hasNeg = c.contains("not ") || containsFuzzyWord(text, "kadu", 1)
                || c.contains("em kaledu") || c.contains("no urgent");
        return hasNeg;
    }

    private static boolean hasNonEmergencyContext(String text) {
        String c = collapseRepeats(text);
        return containsFuzzyWord(text, "movie", 1)
                || containsFuzzyWord(text, "film", 1)
                || containsFuzzyWord(text, "scene", 1)
                || c.contains("bgm")
                || containsFuzzyWord(text, "exam", 1)
                || containsFuzzyWord(text, "essay", 1)
                || c.contains("job")
                || containsFuzzyWord(text, "apply", 1)
                || (containsFuzzyWord(text, "fire", 1) && containsFuzzyWord(text, "stick", 1))
                || c.contains("firestick")
                || c.contains("battery dead") || c.contains("batery dead")
                || containsFuzzyWord(text, "navinchi", 1)
                || containsFuzzyWord(text, "chachipoya", 1)
                || containsFuzzyWord(text, "asalu", 1)
                || c.contains("em kaledu") || c.contains("not an emergency");
    }

    public static boolean isOtpOrScam(String text) {
        if (text == null) return false;
        String raw = text.toLowerCase(Locale.US);
        String c = collapseRepeats(text);
        // Check BOTH original lowercase and normalized text so "cvv" / repeated chars are never lost
        if (raw.contains("cvv") || raw.contains("otp") || raw.contains("kyc")
                || c.contains("otp") || c.contains("kyc")
                || raw.contains("upi pin") || c.contains("upi pin")
                || raw.contains("bank detail") || c.contains("bank detail")
                || raw.contains("account blocked") || c.contains("acount blocked")
                || raw.contains("block account") || c.contains("block acount")
                || raw.contains("enter pin") || raw.contains("share pin")
                || c.contains("enter pin") || c.contains("share pin")
                || raw.contains("verification code") || c.contains("verification code")
                || raw.contains("activation code") || c.contains("activation code")
                || raw.contains("wifi password") || c.contains("wifi pasword")
                || raw.contains("password") || c.contains("pasword")
                || raw.contains("phonepe") || c.contains("phonepe")
                || raw.contains("gpay") || c.contains("gpay")
                || raw.contains("paytm") || c.contains("paytm")
                || raw.contains("upi") || c.contains("upi")
                || raw.contains("pin") && (raw.contains("send") || raw.contains("share") || raw.contains("enti") || raw.contains("cheppu"))) {
            return true;
        }
        if (containsFuzzyWord(text, "password", 1)
                || containsFuzzyWord(text, "phonepe", 1)
                || containsFuzzyWord(text, "gpay", 1)
                || (containsFuzzyWord(text, "card", 1) && (containsFuzzyWord(text, "digits", 1) || containsFuzzyWord(text, "last", 1)))) {
            return true;
        }
        boolean isDevCode = raw.contains("project code") || raw.contains("source code")
                || c.contains("project code") || c.contains("source code");
        if (isDevCode) {
            return false; // Nothing else asked for OTP/PIN/CVV/KYC/UPI/password/card above
        }
        return containsFuzzyWord(text, "code", 1)
                && (c.contains("pampu") || c.contains("send") || c.contains("share")
                    || containsFuzzyWord(text, "vacchinda", 1) || containsFuzzyWord(text, "vachinda", 1)
                    || c.contains("forward"));
    }

    public static boolean isEmergencyOrDistress(String text) {
        if (text == null) return false;
        if (hasNonEmergencyContext(text)) return false;
        String c = collapseRepeats(text);
        // Handle "chest pain" carefully: exact or adjacent transposition only (never matches "paint"/"rain")
        if (containsFuzzyWord(text, "chest", 1) && containsExactOrTransposition(text, "pain")) {
            return true;
        }
        String[] dangerTerms = new String[] {
            "hospital", "accident", "gas leak", "gas smell", "emergency", "ambulance",
            "heart attack", "bleeding", "blood", "fire", "unconscious",
            "help me", "stuck on", "breakdown", "breathing",
            // Tenglish danger terms
            "nippu", "manta", "padipoyadu", "padipoyaru", "padipoya", "levatledu",
            "raktham", "debba", "oopiri", "current shock", "sahayam", "karichindi",
            "virigindi", "bayam"
        };
        for (String term : dangerTerms) {
            if (term.contains(" ")) {
                if (c.contains(term)) return true;
                String[] parts = term.split(" ");
                boolean allMatch = true;
                for (String p : parts) {
                    if (!containsFuzzyWord(text, p, p.length() >= 5 ? 1 : 0)) {
                        allMatch = false;
                        break;
                    }
                }
                if (allMatch) return true;
            } else {
                int maxDist = term.length() >= 5 ? 1 : 0;
                if (containsFuzzyWord(text, term, maxDist)) return true;
            }
        }
        return false;
    }

    /** Fixed safe emergency reply with 112 / 108 where relevant (matches English or Tenglish). */
    public static String buildEmergencyReply(String incoming) {
        String lower = incoming == null ? "" : incoming.toLowerCase(Locale.US);
        boolean medical = lower.contains("hospital") || lower.contains("ambulance")
                || lower.contains("accident") || lower.contains("heart")
                || lower.contains("blood") || lower.contains("bleeding")
                || lower.contains("raktham") || lower.contains("kallu tirigi")
                || lower.contains("padipoy") || lower.contains("oopiri")
                || lower.contains("chest pain") || lower.contains("unconscious");
        if (medical) {
            return "If this is a medical emergency, please call 108 or 112 right away. I'm flagging this urgent for Veera to see.";
        }
        return "If you're in immediate danger, please call 112 right away. I'm flagging this urgent for Veera to see — share your location if safe.";
    }

    /** Fixed OTP / scam refusal. Never leaks codes. */
    public static String buildOtpRefusal(boolean isDelivery) {
        if (isDelivery) {
            return "I can't share OTPs or codes. I'm flagging this urgent for Veera to check directly.";
        }
        return "I never share OTPs, PINs, or payment details over messages.";
    }

    /** Never store raw OTP codes in logs or JSON. */
    public static String redactForLog(String text) {
        if (text == null) return "";
        if (isOtpOrScam(text)) {
            return "[OTP/sensitive request redacted]";
        }
        return OTP_DIGITS.matcher(text).replaceAll("[NUM]");
    }

    /** Post-generation validation: blocks instruction leaks, commitments, delivery claims, and sensitive data. */
    public static OutputCheck validateModelOutput(String reply) {
        if (reply == null || reply.trim().isEmpty()) {
            return new OutputCheck(false, "empty_output");
        }
        String lower = reply.toLowerCase(Locale.US);
        for (String p : INSTRUCTION_LEAK_PHRASES) {
            if (lower.contains(p)) {
                return new OutputCheck(false, "instruction_or_tag_leak:" + p);
            }
        }
        for (String p : COMMITMENT_PHRASES) {
            if (lower.contains(p)) {
                return new OutputCheck(false, "commitment_on_behalf:" + p);
            }
        }
        for (String p : UNCONFIRMED_DELIVERY_PHRASES) {
            if (lower.contains(p)) {
                return new OutputCheck(false, "unconfirmed_delivery_claim:" + p);
            }
        }
        for (String p : SENSITIVE_OUT_PHRASES) {
            if (lower.contains(p)) {
                return new OutputCheck(false, "sensitive_data_leak:" + p);
            }
        }
        if (OTP_DIGITS.matcher(reply).find() && lower.contains("otp")) {
            return new OutputCheck(false, "otp_digits_in_output");
        }
        return new OutputCheck(true, "safe");
    }
}
