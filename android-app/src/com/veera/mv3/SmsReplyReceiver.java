package com.veera.mv3;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.telephony.SmsMessage;

public class SmsReplyReceiver extends BroadcastReceiver {
    private static final String ACTION_SMS_RECEIVED = "android.provider.Telephony.SMS_RECEIVED";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_SMS_RECEIVED.equals(intent.getAction())) {
            return;
        }
        if (!AgentMemoryStore.isAgentEnabled(context)) {
            return;
        }
        Bundle extras = intent.getExtras();
        if (extras == null) return;

        Object[] pdus = (Object[]) extras.get("pdus");
        String format = extras.getString("format");
        if (pdus == null || pdus.length == 0) return;

        String sender = null;
        StringBuilder body = new StringBuilder();
        for (Object pdu : pdus) {
            SmsMessage msg = SmsMessage.createFromPdu((byte[]) pdu, format);
            if (msg == null) continue;
            if (sender == null) {
                sender = msg.getOriginatingAddress();
            }
            String part = msg.getMessageBody();
            if (part != null) body.append(part);
        }
        if (sender == null || body.length() == 0) return;
        if (!AgentMemoryStore.isActiveSmsThread(context, sender)) {
            return; // Ignore non-missed-call SMS (OTPs, promos, etc.)
        }

        String incoming = body.toString().trim();
        CallLogBus.log("[SMS IN <- " + sender + "] " + incoming);

        Intent svc = new Intent(context, SmsReplyService.class);
        svc.putExtra(SmsReplyService.EXTRA_SENDER, sender);
        svc.putExtra(SmsReplyService.EXTRA_MESSAGE, incoming);
        context.startService(svc);
    }

    static boolean looksUrgent(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase();
        return lower.contains("urgent")
                || lower.contains("emergency")
                || lower.contains("hospital")
                || lower.contains("accident")
                || lower.contains("call me now")
                || lower.contains("asap");
    }
}
