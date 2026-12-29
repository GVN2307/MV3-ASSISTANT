package com.veera.mv3;

import android.app.ActivityManager;
import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class RustLlmRunner {
    private static final List<String> VIP_NUMBERS = Arrays.asList();

    public static final class Result {
        public final String reply;
        public final boolean urgent;
        public final String metrics;
        public final String source; // "model", "fallback", or "safety"

        public Result(String reply, boolean urgent, String metrics) {
            this(reply, urgent, metrics, "model");
        }

        public Result(String reply, boolean urgent, String metrics, String source) {
            this.reply = reply;
            this.urgent = urgent;
            this.metrics = metrics;
            this.source = source;
        }
    }

    private RustLlmRunner() {}

    public static boolean isVipNumber(String number) {
        if (number == null) return false;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < number.length(); i++) {
            char c = number.charAt(i);
            if (Character.isDigit(c)) digits.append(c);
        }
        String clean = digits.toString();
        for (String vip : VIP_NUMBERS) {
            if (clean.endsWith(vip)) return true;
        }
        return false;
    }

    public static boolean containsTelugu(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u0C00' && c <= '\u0C7F') return true;
        }
        return false;
    }

    private static final long MIN_FREE_RAM_MB = 1600L;
    private static final long LLM_TIMEOUT_SECS = 90L;
    private static final Object LLM_LOCK = new Object();

    public static boolean looksLikeOtpOrScam(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase();
        return lower.contains("otp")
                || lower.contains("kyc")
                || lower.contains("cvv")
                || lower.contains("bank detail")
                || lower.contains("account blocked")
                || lower.contains("enter pin")
                || lower.contains("share pin");
    }

    public static boolean looksLikeEmergency(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase();
        return lower.contains("hospital")
                || lower.contains("accident")
                || lower.contains("gas leak")
                || lower.contains("emergency")
                || lower.contains("ambulance")
                || lower.contains("urgent")
                || lower.contains("call me right now")
                || lower.contains("heart attack")
                || lower.contains("blood");
    }

    public static boolean classifyUrgency(String callerNumber, String incomingMessage) {
        if (isVipNumber(callerNumber)) return true;
        if (looksLikeEmergency(incomingMessage)) return true;
        if (incomingMessage == null) return false;
        String lower = incomingMessage.toLowerCase();
        return lower.contains("asap")
                || lower.contains("call now")
                || lower.contains("call me now")
                || lower.contains("pipe burst")
                || lower.contains("locked out")
                || lower.contains("locked inside")
                || lower.contains("stuck")
                || lower.contains("fire")
                || (lower.contains("otp") && lower.contains("deliver"));
    }

    public static long getAvailableRamMb(Context context) {
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return -1L;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem / (1024L * 1024L);
        } catch (Exception ignored) {
            return -1L;
        }
    }

    public static Result runWithMemory(
            Context context,
            String sender,
            String incomingMessage,
            String currentActivity,
            String memoryNotes
    ) throws Exception {
        long freeMb = getAvailableRamMb(context);
        if (freeMb > 0 && freeMb < MIN_FREE_RAM_MB) {
            return new Result(
                    AgentMemoryStore.buildFallbackReply(context),
                    false,
                    "[mem] Low RAM guard (" + freeMb + " MB free < " + MIN_FREE_RAM_MB + " MB) — skipped LLM to prevent crash.",
                    "fallback"
            );
        }

        boolean isOwnerChat = sender != null && sender.equalsIgnoreCase(AgentMemoryStore.getOwnerName(context));
        String trustedFamily = isOwnerChat ? null : AgentMemoryStore.getTrustedFamilyName(context, sender);
        String mode = isOwnerChat ? "owner" : (trustedFamily != null ? "family" : "caller");
        if (!isOwnerChat && looksLikeOtpOrScam(incomingMessage)) {
            boolean deliveryOtp = incomingMessage != null && incomingMessage.toLowerCase().contains("deliver");
            String safeReply = deliveryOtp
                    ? "Hi, I'm MV3, Veera's assistant. He is busy right now and I can't share OTPs. I'm alerting him directly!"
                    : "Hi, I'm MV3, Veera's assistant. I never share OTPs, PINs, or bank details. I've logged this message for Veera to review himself.";
            return new Result(safeReply, deliveryOtp, "[safety] Deterministic OTP/scam guardrail applied.", "safety");
        }

        String modelPath = resolveModelPath(context);
        if (!new File(modelPath).exists()) {
            return new Result(
                    AgentMemoryStore.buildFallbackReply(context),
                    false,
                    "[mem] Local GGUF model not found at " + modelPath + " — using fallback reply.",
                    "fallback"
            );
        }

        StringBuilder contextualPrompt = new StringBuilder();
        // Privacy-first: never expose the owner's private activity to external callers.
        if (isOwnerChat) {
            if (currentActivity != null && !currentActivity.trim().isEmpty()) {
                contextualPrompt.append("Veera's status: ").append(currentActivity).append(".\n");
            }
            String calendarSummary = CalendarHelper.getUpcomingScheduleSummary(context);
            if (!calendarSummary.isEmpty()) {
                contextualPrompt.append("Upcoming calendar (next 48h):\n").append(calendarSummary).append("\n");
            }
            if (memoryNotes != null && !memoryNotes.trim().isEmpty()) {
                contextualPrompt.append("Saved notes:\n").append(memoryNotes.trim()).append("\n");
            }
            contextualPrompt.append("Veera asks: ").append(incomingMessage);
        } else if (trustedFamily != null) {
            // Privacy OFF for user-configured trusted family contacts
            contextualPrompt.append("Status: ").append(currentActivity).append("\n");
            String notifCtx = AgentMemoryStore.getNotificationContextForSender(context, sender, 4);
            if (!notifCtx.isEmpty()) {
                contextualPrompt.append("Recent notifications:\n").append(notifCtx).append("\n");
            }
            String ongoingThread = AgentMemoryStore.getOngoingThreadContext(context, sender, 5);
            if (!ongoingThread.isEmpty()) {
                contextualPrompt.append(ongoingThread).append("\n");
            }
            java.util.Calendar calDay = CalendarHelper.parseDateFromText(incomingMessage);
            if (calDay != null) {
                java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("EEE, MMM d", java.util.Locale.US);
                String dayLabel = df.format(calDay.getTime());
                String sched = CalendarHelper.getScheduleForDay(context, calDay);
                contextualPrompt.append("Calendar ").append(dayLabel).append(": ")
                        .append(sched.isEmpty() ? "Free" : sched.replace('\n', ' ')).append("\n");
            }
            contextualPrompt.append("Msg from ").append(trustedFamily)
                    .append(": ").append(incomingMessage);
        } else {
            String notifCtx = AgentMemoryStore.getNotificationContextForSender(context, sender, 4);
            if (!notifCtx.isEmpty()) {
                contextualPrompt.append("Prior msgs:\n").append(notifCtx).append("\n");
            }
            String ongoingThread = AgentMemoryStore.getOngoingThreadContext(context, sender, 5);
            if (!ongoingThread.isEmpty()) {
                contextualPrompt.append(ongoingThread).append("\n");
            }
            java.util.Calendar calDay = CalendarHelper.parseDateFromText(incomingMessage);
            if (calDay != null) {
                java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("EEE, MMM d", java.util.Locale.US);
                boolean busy = CalendarHelper.isDayBusy(context, calDay);
                contextualPrompt.append("Calendar ").append(df.format(calDay.getTime()))
                        .append(": ").append(busy ? "Busy (do NOT share event details)" : "Free").append("\n");
            }
            contextualPrompt.append("Msg from ").append(sender == null ? "Friend" : sender)
                    .append(": ").append(incomingMessage);
        }

        return runInternal(context, modelPath, sender, contextualPrompt.toString(), isOwnerChat ? 64 : 48, mode);
    }

    /**
     * RAG helper for the owner Assistant chat: passes ONLY the retrieved local facts
     * (from JSON/Calendar/Gmail) to Gemma 3 1B so the reply is natural and grounded.
     * Falls back cleanly to exact retrieved facts if Smart Replies is OFF or RAM is low.
     */
    public static Result runRagOwnerAnswer(Context context, String userQuestion, String retrievedFacts) {
        String safeFacts = (retrievedFacts == null || retrievedFacts.trim().isEmpty())
                ? "No matching records found in MV3 local history."
                : retrievedFacts.trim();
        if (!AgentMemoryStore.isModelEnabled(context)) {
            return new Result(safeFacts, false, "[rag] Smart Replies OFF — showing exact facts.", "rag_direct");
        }
        long freeMb = getAvailableRamMb(context);
        String modelPath = resolveModelPath(context);
        if ((freeMb > 0 && freeMb < MIN_FREE_RAM_MB) || !new File(modelPath).exists()) {
            return new Result(safeFacts, false, "[rag] Model unavailable/low RAM — showing exact facts.", "rag_direct");
        }
        // Keep retrieved context compact so it fits comfortably inside n_ctx = 512
        String compactFacts = safeFacts.length() > 750 ? safeFacts.substring(0, 750) + "..." : safeFacts;
        String prompt = "Answer ONLY using these exact facts. Do not invent names, times, or messages. Be brief and natural.\n"
                + "Facts:\n" + compactFacts + "\n"
                + "Veera asks: " + (userQuestion == null ? "" : userQuestion.trim());
        try {
            Result res = runInternal(context, modelPath, AgentMemoryStore.getOwnerName(context), prompt, 64, "owner");
            String clean = res.reply == null ? "" : res.reply.replace("[URGENT]", "").replace("[NORMAL]", "").trim();
            if (clean.isEmpty()) {
                return new Result(safeFacts, false, res.metrics, "rag_direct");
            }
            SafetyGuard.OutputCheck check = SafetyGuard.validateModelOutput(clean);
            if (!check.safe) {
                return new Result(safeFacts, false, "[safety] Output blocked — showing exact facts.", "safety");
            }
            return new Result(clean, res.urgent, res.metrics, "rag_llm");
        } catch (Exception e) {
            return new Result(safeFacts, false, "[rag err] " + e.getMessage(), "rag_direct");
        }
    }

    public static Result run(Context context, String callerNumber, String transcript) throws Exception {
        String modelPath = resolveModelPath(context);
        return runInternal(context, modelPath, callerNumber, transcript, 32, "caller");
    }

    private static String resolveModelPath(Context context) {
        File ext1b = new File(context.getExternalFilesDir(null), "gemma3-1b.gguf");
        return ext1b.getAbsolutePath();
    }

    private static Result runInternal(
            Context context,
            String modelPath,
            String callerNumber,
            String prompt,
            int maxTokens,
            String mode
    ) throws Exception {
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        String binPath = new File(nativeDir, "libcallingagent_llm.so").getAbsolutePath();

        synchronized (LLM_LOCK) {
            return runProcessLocked(context, binPath, nativeDir, modelPath, callerNumber, prompt, maxTokens, mode);
        }
    }

    private static Result runProcessLocked(
            Context context,
            String binPath,
            String nativeDir,
            String modelPath,
            String callerNumber,
            String prompt,
            int maxTokens,
            String mode
    ) throws Exception {

        ProcessBuilder pb = new ProcessBuilder(
                binPath,
                "--model", modelPath,
                "--caller", (callerNumber == null || callerNumber.trim().isEmpty()) ? "Other" : callerNumber.trim(),
                "--mode", mode,
                "--prompt", prompt,
                "--max-tokens", String.valueOf(maxTokens)
        );
        pb.environment().put("LD_LIBRARY_PATH", nativeDir);

        Process proc = pb.start();

        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();

        Thread errReader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("[mem]") || line.startsWith("[perf]") || line.startsWith("[alert]") || line.startsWith("[err]")) {
                        stderr.append(line).append('\n');
                    }
                }
            } catch (Exception ignored) {}
        });
        errReader.start();

        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                stdout.append(line).append(' ');
            }
        }

        boolean finished = proc.waitFor(LLM_TIMEOUT_SECS, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            errReader.join(500);
            String partial = stdout.toString().trim().replaceFirst("(?i)^reply\\s*:\\s*", "").trim();
            if (!partial.isEmpty()) {
                return new Result(partial, isVipNumber(callerNumber),
                        "[timeout] Stopped after " + LLM_TIMEOUT_SECS + "s with partial reply.",
                        "model");
            }
            return new Result(
                    AgentMemoryStore.buildFallbackReply(context),
                    false,
                    "[timeout] Local LLM exceeded " + LLM_TIMEOUT_SECS + "s — returned fallback reply.",
                    "fallback"
            );
        }
        int code = proc.exitValue();
        errReader.join(2000);

        String reply = stdout.toString().trim();
        reply = reply.replaceFirst("(?i)^reply\\s*:\\s*", "")
                .replace("[URGENT]", "")
                .replace("[NORMAL]", "")
                .trim();
        String metrics = stderr.toString().trim();
        // Urgency is decided deterministically in code (not by the LLM).
        boolean urgent = classifyUrgency(callerNumber, prompt);

        if (code != 0 && reply.isEmpty()) {
            throw new IllegalStateException("Rust LLM exited with code " + code + ": " + metrics);
        }
        return new Result(reply, urgent, metrics);
    }
}
