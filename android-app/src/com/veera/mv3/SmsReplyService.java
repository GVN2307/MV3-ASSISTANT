package com.veera.mv3;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.telephony.SmsManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SmsReplyService extends Service {
    public static final String EXTRA_SENDER = "sender";
    public static final String EXTRA_MESSAGE = "message";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        final String sender = intent.getStringExtra(EXTRA_SENDER);
        final String incoming = intent.getStringExtra(EXTRA_MESSAGE);
        if (sender == null || incoming == null || incoming.trim().isEmpty()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        executor.execute(() -> {
            try {
                if (GamingModeHelper.isGamingActive(this)) {
                    CallLogBus.log("[SMS SKIP] Gaming Mode active.");
                    return;
                }
                if (!AgentMemoryStore.isAgentEnabled(this)) {
                    CallLogBus.log("[SMS AI SKIP] Busy Mode is OFF.");
                    return;
                }
                String reply;
                String replySource;
                boolean urgent = false;
                String contactName = AgentMemoryStore.resolveContactName(this, sender);
                String callerLabel = contactName != null ? contactName : sender;
                String ignoreReason = SafetyGuard.shouldIgnoreIncoming(sender, incoming, false);
                if (ignoreReason != null) {
                    CallLogBus.log("[SMS IGNORE][" + ignoreReason + "]");
                    return;
                }
                boolean isOtp = SafetyGuard.isOtpOrScam(incoming);
                boolean isEmergency = SafetyGuard.isEmergencyOrDistress(incoming);
                long t0 = System.currentTimeMillis();
                long freeRamMb = RustLlmRunner.getAvailableRamMb(this);
                boolean looksUrgentNow = isEmergency || SmsReplyReceiver.looksUrgent(incoming)
                        || (isOtp && incoming.toLowerCase().contains("deliver"));
                String safeIncomingLog = SafetyGuard.redactForLog(incoming);
                AgentMemoryStore.appendNotificationHistory(this, "SMS", callerLabel, safeIncomingLog);
                AgentMemoryStore.appendChatMessage(this, "SMS", callerLabel, "in", safeIncomingLog, looksUrgentNow);
                // Emergency alerts to owner are NEVER blocked by SendGate (once per incident!)
                if (isEmergency || (isOtp && incoming.toLowerCase().contains("deliver"))) {
                    AlertNotifier.notifyIncidentOnce(this, callerLabel + " (SMS)",
                            isEmergency ? "emergency" : "delivery_otp",
                            "Urgent SMS received (check MV3 Activity).");
                }
                boolean contactDraftOnly = AgentMemoryStore.isContactDraftOnly(this, callerLabel);
                boolean contactLive = AgentMemoryStore.isContactAutoReplyEnabled(this, callerLabel);
                if ((!contactLive && !contactDraftOnly) || SendGate.isChatPaused(this, callerLabel)) {
                    CallLogBus.log("[SMS SKIP] Contact switch OFF or paused for " + callerLabel);
                    return;
                }
                if (!AgentMemoryStore.isModelEnabled(this) || isEmergency || isOtp) {
                    ConversationEngine.TurnResult tr = ConversationEngine.handleTurn(this, SendGate.canonicalKey(callerLabel), incoming);
                    if (tr.alertOwner) {
                        AlertNotifier.notifyIncidentOnce(this, callerLabel + " (SMS)", tr.alertTag,
                                "Urgent SMS received (check MV3 Activity).");
                    } else if (tr.notifyNormal) {
                        AlertNotifier.notifyNormal(this, "Note from " + callerLabel + " (SMS)",
                                "Unclear SMS left for your review in Activity.");
                    }
                    if (tr.reply == null || tr.reply.trim().isEmpty()) {
                        CallLogBus.log("[SMS SILENT][" + tr.source + "]");
                        return;
                    }
                    reply = tr.reply;
                    replySource = tr.source;
                    urgent = looksUrgentNow || tr.alertOwner;
                } else if (AgentMemoryStore.isModelEnabled(this)) {
                    RustLlmRunner.Result res = RustLlmRunner.runWithMemory(
                            this,
                            callerLabel,
                            incoming,
                            AgentMemoryStore.getCurrentActivity(this),
                            AgentMemoryStore.getMemoryNotes(this)
                    );
                    urgent = looksUrgentNow || res.urgent;
                    reply = res.reply.replace("[URGENT]", "").replace("[NORMAL]", "").trim();
                    replySource = res.source;
                    if (!res.metrics.isEmpty()) {
                        CallLogBus.log(res.metrics);
                    }
                    SafetyGuard.OutputCheck check = SafetyGuard.validateModelOutput(reply);
                    if (!check.safe) {
                        android.util.Log.w("MV3_SAFETY", "[SMS OUTPUT BLOCKED][" + check.reason + "]");
                        replySource = "fallback";
                        reply = urgent
                                ? "I'm flagging this urgent for Veera. What happened?"
                                : AgentMemoryStore.buildFallbackReply(this);
                    }
                } else {
                    urgent = looksUrgentNow;
                    replySource = "fallback";
                    reply = urgent
                            ? "I'm flagging this urgent for Veera. Please share the reason."
                            : AgentMemoryStore.buildFallbackReply(this);
                }

                long elapsedMs = System.currentTimeMillis() - t0;
                if (contactDraftOnly && !contactLive) {
                    AgentMemoryStore.appendChatMessageWithMeta(this, "SMS", callerLabel, "out",
                            reply, urgent, "draft", freeRamMb, elapsedMs);
                    android.util.Log.i("MV3_REPLY", "[SMS][draft] ram=" + freeRamMb + "MB time=" + elapsedMs + "ms");
                    CallLogBus.log("[SMS DRAFT -> " + sender + "] " + reply);
                    return;
                }
                SendGate.Decision gate = SendGate.check(this, callerLabel, reply, replySource, urgent);
                if (!gate.allowed) {
                    AgentMemoryStore.appendChatMessageWithMeta(this, "SMS", callerLabel, "out",
                            reply, urgent, "blocked:" + gate.reason, freeRamMb, elapsedMs);
                    android.util.Log.i("MV3_GATE", "[SMS BLOCKED][" + gate.reason + "] src=" + replySource
                            + " ram=" + freeRamMb + "MB time=" + elapsedMs + "ms");
                    return;
                }

                SmsManager sms = SmsManager.getDefault();
                sms.sendMultipartTextMessage(sender, null, sms.divideMessage(reply), null, null);
                AgentMemoryStore.appendChatMessageWithMeta(this, "SMS", callerLabel, "out",
                        reply, urgent, replySource, freeRamMb, elapsedMs);
                android.util.Log.i("MV3_REPLY", "[SMS][" + replySource + "] ram=" + freeRamMb + "MB time=" + elapsedMs + "ms");
                CallLogBus.log("[SMS " + replySource.toUpperCase() + " -> " + sender + "] " + reply);
            } catch (Exception e) {
                CallLogBus.log("[SMS AI ERR] " + e.getMessage());
            } finally {
                stopSelf(startId);
            }
        });

        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        executor.shutdown();
        super.onDestroy();
    }
}
