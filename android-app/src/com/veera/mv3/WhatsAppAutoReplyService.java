package com.veera.mv3;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WhatsAppAutoReplyService extends NotificationListenerService {
    private static final String PKG_WHATSAPP = "com.whatsapp";
    private static final String PKG_WHATSAPP_BIZ = "com.whatsapp.w4b";
    private static final String PKG_GMAIL = "com.google.android.gm";
    private static final long DEDUPE_WINDOW_MS = 15000L;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Map<String, Long> recentMessages = new HashMap<>();
    private final Map<String, Long> recentOutgoing = new HashMap<>();
    private final Map<String, Long> senderCooldown = new HashMap<>();
    private static final long SENDER_COOLDOWN_MS = 20000L;

    private synchronized boolean isSenderOnCooldown(String sender) {
        String key = sender == null ? "" : sender.trim().toLowerCase();
        Long last = senderCooldown.get(key);
        long now = System.currentTimeMillis();
        if (last != null && (now - last) < SENDER_COOLDOWN_MS) {
            return true;
        }
        senderCooldown.put(key, now);
        return false;
    }

    private synchronized void rememberOutgoing(String text) {
        if (text == null || text.trim().isEmpty()) return;
        recentOutgoing.put(text.trim(), System.currentTimeMillis());
        if (recentOutgoing.size() > 32) recentOutgoing.clear();
    }

    private synchronized boolean isRecentOutgoing(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.contains("I'm MV3,")) return true;
        Long ts = recentOutgoing.get(t);
        return ts != null && (System.currentTimeMillis() - ts) < 60000L;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        if (GamingModeHelper.isGamingActive(this)) return;
        String pkg = sbn.getPackageName();
        if (PKG_GMAIL.equals(pkg)) {
            captureGmailNotification(sbn);
            return;
        }
        if (!PKG_WHATSAPP.equals(pkg) && !PKG_WHATSAPP_BIZ.equals(pkg)) return;
        if (!AgentMemoryStore.isAgentEnabled(this)) return;

        Notification notification = sbn.getNotification();
        if (notification == null) return;
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        Bundle extras = notification.extras;
        if (extras == null) return;

        if (isGroupMessage(extras)) {
            CharSequence grpTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            if (grpTitle == null) grpTitle = extras.getCharSequence(Notification.EXTRA_TITLE);
            CallLogBus.log("[WA SKIP] Ignored group message: " + grpTitle);
            return;
        }

        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        if (titleCs == null || textCs == null) return;

        String sender = titleCs.toString().trim();
        String message = textCs.toString().trim();
        if (sender.isEmpty() || message.isEmpty()) return;
        // If owner typed in this chat manually, pause auto-replies for 30 minutes
        if (sender.equalsIgnoreCase("You")) {
            if (!isRecentOutgoing(message)) {
                CharSequence convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
                if (convTitle != null) SendGate.pauseChatForOwner(this, convTitle.toString());
            }
            return;
        }
        String ignoreReason = SafetyGuard.shouldIgnoreIncoming(sender, message, isGroupMessage(extras));
        if (ignoreReason != null) {
            CallLogBus.log("[WA IGNORE][" + ignoreReason + "]");
            return;
        }
        // Repeated or updated WhatsApp notification counts as one message
        if (SendGate.markNotificationSeen(sbn.getKey(), sender, message)) return;
        if (isDuplicate(sender, message) || isRecentOutgoing(message)) return;

        boolean isOtp = SafetyGuard.isOtpOrScam(message);
        boolean isEmergency = SafetyGuard.isEmergencyOrDistress(message);
        boolean looksUrgentNow = isEmergency || SmsReplyReceiver.looksUrgent(message)
                || (isOtp && message.toLowerCase().contains("deliver"));
        // Never log raw OTP text
        String safeIncomingLog = SafetyGuard.redactForLog(message);
        AgentMemoryStore.appendNotificationHistory(this, "WhatsApp", sender, safeIncomingLog);
        AgentMemoryStore.appendChatMessage(this, "WhatsApp", sender, "in", safeIncomingLog, looksUrgentNow);
        CallLogBus.log("[WA IN <- " + sender + "] " + safeIncomingLog);

        // Emergency alerts to the owner are NEVER blocked by SendGate (once per incident!)
        if (isEmergency || (isOtp && message.toLowerCase().contains("deliver"))) {
            AlertNotifier.notifyIncidentOnce(this, sender + " (WhatsApp)",
                    isEmergency ? "emergency" : "delivery_otp",
                    "Urgent message received (check MV3 Activity).");
        }

        // Per-contact switch is OFF by default (drafts-only also allowed without sending)
        boolean contactDraftOnly = AgentMemoryStore.isContactDraftOnly(this, sender);
        boolean contactLive = AgentMemoryStore.isContactAutoReplyEnabled(this, sender);
        if ((!contactLive && !contactDraftOnly) || SendGate.isChatPaused(this, sender)) {
            CallLogBus.log("[WA SKIP] Contact switch OFF or paused for " + sender);
            return;
        }
        if (!looksUrgentNow && isSenderOnCooldown(sender)) {
            CallLogBus.log("[WA COOLDOWN] Saved message for context; skipped rapid reply to " + sender);
            return;
        }

        Notification.Action replyAction = findReplyAction(notification);
        if (replyAction == null) return;

        final String contactKey = SendGate.canonicalKey(sender);
        executor.execute(() -> {
            long t0 = System.currentTimeMillis();
            long freeRamMb = RustLlmRunner.getAvailableRamMb(this);
            try {
                String reply;
                String replySource;
                boolean urgent = looksUrgentNow;
                // Phase 3: Offline ConversationEngine is primary when local model is OFF (default)
                if (!AgentMemoryStore.isModelEnabled(this) || isEmergency || isOtp) {
                    ConversationEngine.TurnResult tr = ConversationEngine.handleTurn(this, contactKey, message);
                    if (tr.alertOwner) {
                        AlertNotifier.notifyIncidentOnce(this, sender + " (WhatsApp)", tr.alertTag,
                                "Urgent message received (check MV3 Activity).");
                    } else if (tr.notifyNormal) {
                        AlertNotifier.notifyNormal(this, "Note from " + sender + " (WhatsApp)",
                                "Unclear message left for your review in Activity.");
                    }
                    if (tr.reply == null || tr.reply.trim().isEmpty()) {
                        CallLogBus.log("[WA SILENT][" + tr.source + "]");
                        return;
                    }
                    reply = tr.reply;
                    replySource = tr.source;
                    urgent = urgent || tr.alertOwner;
                } else {
                    RustLlmRunner.Result res = RustLlmRunner.runWithMemory(
                            this,
                            sender,
                            message,
                            AgentMemoryStore.getCurrentActivity(this),
                            AgentMemoryStore.getMemoryNotes(this)
                    );
                    urgent = urgent || res.urgent;
                    reply = res.reply.replace("[URGENT]", "").replace("[NORMAL]", "").trim();
                    replySource = res.source;
                    if (!res.metrics.isEmpty()) {
                        CallLogBus.log(res.metrics);
                    }
                    SafetyGuard.OutputCheck check = SafetyGuard.validateModelOutput(reply);
                    if (!check.safe) {
                        android.util.Log.w("MV3_SAFETY", "[WA OUTPUT BLOCKED][" + check.reason + "]");
                        replySource = "fallback";
                        reply = urgent
                                ? "I'm flagging this urgent for Veera. What happened?"
                                : "I'll pass your message along to Veera.";
                    }
                }

                long elapsedMs = System.currentTimeMillis() - t0;
                if (contactDraftOnly && !contactLive) {
                    AgentMemoryStore.appendChatMessageWithMeta(this, "WhatsApp", sender, "out",
                            reply, urgent, "draft", freeRamMb, elapsedMs);
                    android.util.Log.i("MV3_REPLY", "[WA][draft] ram=" + freeRamMb + "MB time=" + elapsedMs + "ms");
                    CallLogBus.log("[WA DRAFT -> " + sender + "] " + reply);
                    return;
                }
                SendGate.Decision gate = SendGate.check(this, sender, reply, replySource, urgent);
                if (!gate.allowed) {
                    AgentMemoryStore.appendChatMessageWithMeta(this, "WhatsApp", sender, "out",
                            reply, urgent, "blocked:" + gate.reason, freeRamMb, elapsedMs);
                    android.util.Log.i("MV3_GATE", "[WA BLOCKED][" + gate.reason + "] src=" + replySource
                            + " ram=" + freeRamMb + "MB time=" + elapsedMs + "ms");
                    CallLogBus.log("[WA BLOCKED] " + gate.reason + " (" + replySource + ")");
                    return;
                }

                if (AgentMemoryStore.hasIntroBeenSent(this, "WhatsApp", sender)
                        && reply.contains("I'm MV3")) {
                    reply = reply.replaceFirst("(?i)^(hi|hey)[^.]*mv3[^.]*\\.\\s*", "").trim();
                    if (reply.isEmpty()) return;
                }
                rememberOutgoing(reply);
                sendRemoteInputReply(replyAction, reply);
                if (reply.contains("MV3")) {
                    AgentMemoryStore.markIntroSent(this, "WhatsApp", sender);
                }
                AgentMemoryStore.appendChatMessageWithMeta(this, "WhatsApp", sender, "out",
                        reply, urgent, replySource, freeRamMb, elapsedMs);
                android.util.Log.i("MV3_REPLY", "[WA][" + replySource + "] ram=" + freeRamMb + "MB time=" + elapsedMs + "ms");
                CallLogBus.log("[WA " + replySource.toUpperCase() + " -> " + sender + "] " + reply);
            } catch (Exception e) {
                CallLogBus.log("[WA AI ERR] " + e.getMessage());
            }
        });
    }

    private void captureGmailNotification(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        if (notification == null || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle extras = notification.extras;
        if (extras == null) return;
        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigCs = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        String sender = titleCs != null ? titleCs.toString().trim() : "Gmail";
        String subject = textCs != null ? textCs.toString().trim() : "";
        String snippet = bigCs != null ? bigCs.toString().trim() : subject;
        if (subject.isEmpty() && snippet.isEmpty()) return;
        if (isDuplicate("gmail:" + sender, subject)) return;
        boolean isUrgent = SmsReplyReceiver.looksUrgent(subject + " " + snippet);
        AgentMemoryStore.appendNotificationHistory(this, "Gmail", sender,
                subject.isEmpty() ? snippet : subject);
        AgentMemoryStore.appendEmail(this, sender, subject, snippet);
        AgentMemoryStore.appendChatMessage(this, "Gmail", sender, "in",
                subject.isEmpty() ? snippet : subject, isUrgent);
        CallLogBus.log("[GMAIL SAVED" + (isUrgent ? " URGENT" : "") + "] " + sender + " — " + subject);
        if (isUrgent) {
            AlertNotifier.notifyUrgent(this, sender + " (Gmail)",
                    "Subject: " + subject + (snippet.isEmpty() ? "" : "\n" + snippet));
        }
    }

    private boolean isGroupMessage(Bundle extras) {
        if (extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) {
            return true;
        }
        CharSequence convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        if (convTitle != null && convTitle.toString().trim().length() > 0) {
            return true;
        }
        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        if (titleCs != null) {
            String title = titleCs.toString().trim();
            // WhatsApp often formats group titles as "Group Name: Sender" or "Group Name (N messages)"
            if (title.contains(": ") || title.matches(".*\\(\\d+\\s+messages?\\).*")) {
                return true;
            }
        }
        return false;
    }

    private Notification.Action findReplyAction(Notification notification) {
        if (notification.actions == null) return null;
        for (Notification.Action action : notification.actions) {
            if (action.getRemoteInputs() == null || action.actionIntent == null) continue;
            for (RemoteInput ri : action.getRemoteInputs()) {
                if (ri.getAllowFreeFormInput()) {
                    return action;
                }
            }
        }
        return null;
    }

    private void sendRemoteInputReply(Notification.Action action, String replyText) throws PendingIntent.CanceledException {
        RemoteInput[] remoteInputs = action.getRemoteInputs();
        Intent fillIn = new Intent();
        Bundle bundle = new Bundle();
        for (RemoteInput ri : remoteInputs) {
            bundle.putCharSequence(ri.getResultKey(), replyText);
        }
        RemoteInput.addResultsToIntent(remoteInputs, fillIn, bundle);
        action.actionIntent.send(this, 0, fillIn);
    }

    private synchronized boolean isDuplicate(String sender, String message) {
        long now = System.currentTimeMillis();
        String key = sender + "|" + message;
        Long last = recentMessages.get(key);
        if (last != null && (now - last) < DEDUPE_WINDOW_MS) {
            return true;
        }
        recentMessages.put(key, now);
        if (recentMessages.size() > 64) {
            recentMessages.clear();
            recentMessages.put(key, now);
        }
        return false;
    }

    @Override
    public void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }
}
