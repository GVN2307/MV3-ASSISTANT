package com.veera.mv3;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.CallLog;
import android.telephony.SmsManager;
import android.telephony.TelephonyManager;
import android.util.Log;

public class MissedCallReceiver extends BroadcastReceiver {
    private static final String PREFS = "mv3_call_state";
    private static final String KEY_RINGING = "was_ringing";
    private static final String KEY_ANSWERED = "was_answered";
    private static final String KEY_NUMBER = "last_number";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(intent.getAction())) {
            return;
        }
        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
        String number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
        if (state == null) return;

        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Log.i("MV3_MISSED", "state=" + state + " hasNumber=" + (number != null && !number.trim().isEmpty()));

        if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
            SharedPreferences.Editor ed = sp.edit()
                    .putBoolean(KEY_RINGING, true)
                    .putBoolean(KEY_ANSWERED, false);
            if (number != null && !number.trim().isEmpty()) {
                ed.putString(KEY_NUMBER, number.trim());
            }
            ed.apply();
        } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) {
            sp.edit().putBoolean(KEY_ANSWERED, true).apply();
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) {
            boolean wasRinging = sp.getBoolean(KEY_RINGING, false);
            boolean wasAnswered = sp.getBoolean(KEY_ANSWERED, false);
            String lastNum = sp.getString(KEY_NUMBER, null);
            sp.edit().clear().apply();

            if (wasRinging && !wasAnswered) {
                if (lastNum == null || lastNum.trim().isEmpty()) {
                    lastNum = number;
                }
                if (lastNum == null || lastNum.trim().isEmpty()) {
                    lastNum = queryLatestMissedNumber(context);
                }
                if (lastNum != null && !lastNum.trim().isEmpty()) {
                    handleMissedCall(context, lastNum.trim());
                } else {
                    Log.w("MV3_MISSED", "Missed call detected but could not resolve caller number.");
                }
            }
        }
    }

    private String queryLatestMissedNumber(Context context) {
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        Cursor cur = null;
        try {
            long cutoff = System.currentTimeMillis() - 90_000L;
            cur = context.getContentResolver().query(
                    CallLog.Calls.CONTENT_URI,
                    new String[] { CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE },
                    CallLog.Calls.DATE + " >= ?",
                    new String[] { String.valueOf(cutoff) },
                    CallLog.Calls.DATE + " DESC"
            );
            if (cur != null && cur.moveToFirst()) {
                int type = cur.getInt(1);
                if (type == CallLog.Calls.MISSED_TYPE || type == CallLog.Calls.REJECTED_TYPE) {
                    return cur.getString(0);
                }
            }
        } catch (Exception e) {
            Log.w("MV3_MISSED", "CallLog query error: " + e.getMessage());
        } finally {
            if (cur != null) cur.close();
        }
        return null;
    }

    private void handleMissedCall(Context context, String number) {
        if (GamingModeHelper.isGamingActive(context)) {
            Log.i("MV3_MISSED", "Skipped: Gaming Mode active");
            return;
        }
        if (!AgentMemoryStore.isAgentEnabled(context)) {
            Log.i("MV3_MISSED", "Skipped: Busy Mode OFF");
            CallLogBus.log("[MISSED] Busy Mode OFF — skipped");
            return;
        }
        if (!isNormalMobileNumber(number)) {
            Log.i("MV3_MISSED", "Skipped: non-mobile/short-code");
            CallLogBus.log("[MISSED] Skipped non-mobile/short-code number");
            return;
        }
        String displaySender = AgentMemoryStore.resolveContactName(context, number);
        if (displaySender == null) displaySender = number;
        if (AgentMemoryStore.isContactExplicitlyDisabled(context, number)
                || AgentMemoryStore.isContactExplicitlyDisabled(context, displaySender)) {
            Log.i("MV3_MISSED", "Skipped: contact explicitly OFF");
            return;
        }
        if (SendGate.isChatPaused(context, displaySender) || SendGate.isChatPaused(context, number)) {
            Log.i("MV3_MISSED", "Skipped: paused 30m by owner");
            CallLogBus.log("[MISSED] Paused by owner (30m) — skipped");
            return;
        }
        if (AgentMemoryStore.hasIntroBeenSent(context, "SMS", displaySender)
                || !AgentMemoryStore.canSendMissedCallSms(context, number)) {
            Log.i("MV3_MISSED", "Skipped: intro already sent / cooldown active");
            CallLogBus.log("[MISSED] Intro already sent or cooldown active — skipped");
            return;
        }
        String intro = AgentMemoryStore.buildMissedCallIntroMessage(context, number);
        AgentMemoryStore.appendNotificationHistory(context, "Call", displaySender, "Missed call");
        AgentMemoryStore.appendChatMessage(context, "Call", displaySender, "in", "Missed call", false);
        try {
            SmsManager sms = SmsManager.getDefault();
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(intro), null, null);
            AgentMemoryStore.markMissedCallSmsSent(context, number);
            AgentMemoryStore.markIntroSent(context, "SMS", displaySender);
            AgentMemoryStore.appendChatMessage(context, "SMS", displaySender, "out", intro, false, "template");
            Log.i("MV3_MISSED", "SMS sent successfully (template)");
            CallLogBus.log("[SMS TEMPLATE] sent missed-call intro");
        } catch (Exception e) {
            Log.e("MV3_MISSED", "SMS send failed: " + e.getMessage());
            CallLogBus.log("[SMS ERR] Failed to send intro: " + e.getMessage());
        }
    }

    private static boolean isNormalMobileNumber(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (!trimmed.matches("^[+]?[0-9\\s()-]+$")) return false;
        String digits = trimmed.replaceAll("[^0-9]", "");
        return digits.length() >= 10 && digits.length() <= 13;
    }
}
