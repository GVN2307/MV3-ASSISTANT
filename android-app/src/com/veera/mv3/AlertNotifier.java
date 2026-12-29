package com.veera.mv3;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class AlertNotifier {
    private static final String CHANNEL_ID = "callingagent_urgent";
    private static final String FAMILY_CHANNEL_ID = "callingagent_family_urgent";
    private static final String PREFS = "callingagent_prefs";
    private static final String KEY_TG_TOKEN = "tg_token"; // legacy plaintext key (cleared on save)
    private static final String KEY_TG_TOKEN_ENC = "tg_token_enc";
    private static final String KEY_TG_TOKEN_IV = "tg_token_iv";
    private static final String KEY_TG_CHAT = "tg_chat";
    private static final String KEY_AUTO_ANSWER = "auto_answer";
    private static final String KEYSTORE_ALIAS = "mv3_tg_key";
    private static final long INCIDENT_COOLDOWN_MS = 15L * 60L * 1000L; // 1 alert per incident per 15 min
    private static final java.util.Map<String, Long> lastIncidentAlert = new java.util.HashMap<>();

    private AlertNotifier() {}

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEYSTORE_ALIAS)) {
            return (SecretKey) ks.getKey(KEYSTORE_ALIAS, null);
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return kg.generateKey();
    }

    private static String[] encryptToken(String token) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] enc = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        return new String[] {
                Base64.encodeToString(enc, Base64.NO_WRAP),
                Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
        };
    }

    private static String decryptToken(String encB64, String ivB64) {
        if (encB64 == null || encB64.isEmpty() || ivB64 == null || ivB64.isEmpty()) return "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] iv = Base64.decode(ivB64, Base64.NO_WRAP);
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
            byte[] dec = cipher.doFinal(Base64.decode(encB64, Base64.NO_WRAP));
            return new String(dec, StandardCharsets.UTF_8);
        } catch (Exception e) {
            android.util.Log.e("MV3_TG", "Token decrypt failed");
            return "";
        }
    }

    /** Alerts owner only once per sender+incident within 15 minutes. */
    public static synchronized boolean notifyIncidentOnce(Context ctx, String sender, String incidentTag, String summary) {
        String key = (sender == null ? "" : sender.trim().toLowerCase()) + "|"
                + (incidentTag == null ? "urgent" : incidentTag.trim().toLowerCase());
        long now = System.currentTimeMillis();
        Long last = lastIncidentAlert.get(key);
        if (last != null && (now - last) < INCIDENT_COOLDOWN_MS) {
            return false;
        }
        lastIncidentAlert.put(key, now);
        notifyUrgent(ctx, sender, summary);
        return true;
    }

    public static void setAutoAnswerEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_ANSWER, enabled)
                .apply();
    }

    public static boolean isAutoAnswerEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_ANSWER, false);
    }

    public static void saveTelegramConfig(Context ctx, String token, String chatId) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit()
                .remove(KEY_TG_TOKEN) // never store plaintext token
                .putString(KEY_TG_CHAT, chatId != null ? chatId.trim() : "");
        String cleanTok = token != null ? token.trim() : "";
        if (cleanTok.isEmpty()) {
            ed.remove(KEY_TG_TOKEN_ENC).remove(KEY_TG_TOKEN_IV);
        } else {
            try {
                String[] pair = encryptToken(cleanTok);
                ed.putString(KEY_TG_TOKEN_ENC, pair[0]).putString(KEY_TG_TOKEN_IV, pair[1]);
            } catch (Exception e) {
                android.util.Log.e("MV3_TG", "Token encrypt failed");
            }
        }
        ed.apply();
    }

    public static String[] getTelegramConfig(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String enc = sp.getString(KEY_TG_TOKEN_ENC, "");
        String iv = sp.getString(KEY_TG_TOKEN_IV, "");
        String tok = decryptToken(enc, iv);
        return new String[] {
                tok,
                sp.getString(KEY_TG_CHAT, "")
        };
    }

    public interface TelegramCallback {
        void onResult(boolean ok, String statusText);
    }

    public static boolean hasDndAccess(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationPolicyAccessGranted();
        } catch (Exception e) {
            return false;
        }
    }

    public static void notifyUrgent(Context ctx, String caller, String summary) {
        if (GamingModeHelper.isGamingActive(ctx)) return;
        boolean isFamily = isFamilyAlertCaller(ctx, caller);
        sendLocalNotification(ctx, caller, summary, isFamily);
        sendTelegramAsync(ctx, caller, summary, null);
    }

    /** Normal-priority local notification (no urgent Telegram alert). */
    public static void notifyNormal(Context ctx, String title, String summary) {
        if (GamingModeHelper.isGamingActive(ctx)) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                    "callingagent_info",
                    "MV3 Message Notes",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            nm.createNotificationChannel(ch);
            Notification n = new Notification.Builder(ctx, "callingagent_info")
                    .setSmallIcon(android.R.drawable.sym_action_chat)
                    .setContentTitle(title)
                    .setContentText(summary)
                    .setStyle(new Notification.BigTextStyle().bigText(summary))
                    .setAutoCancel(true)
                    .build();
            nm.notify((int) (System.currentTimeMillis() & 0x7fffffff), n);
            CallLogBus.log("[INFO NOTIFY] " + title);
        } catch (Exception e) {
            CallLogBus.log("[INFO NOTIFY ERR] " + e.getMessage());
        }
    }

    public static void notifyUrgentWithCallback(Context ctx, String caller, String summary, TelegramCallback cb) {
        if (GamingModeHelper.isGamingActive(ctx)) {
            if (cb != null) cb.onResult(false, "Paused during Gaming Mode");
            return;
        }
        boolean isFamily = isFamilyAlertCaller(ctx, caller);
        sendLocalNotification(ctx, caller, summary, isFamily);
        sendTelegramAsync(ctx, caller, summary, cb);
    }

    private static boolean isFamilyAlertCaller(Context ctx, String callerLabel) {
        if (callerLabel == null) return false;
        String clean = callerLabel.replaceAll("\\s*\\([^)]*\\)$", "").trim();
        return AgentMemoryStore.isTrustedFamily(ctx, clean)
                || AgentMemoryStore.isTrustedFamily(ctx, callerLabel);
    }

    private static void sendLocalNotification(Context ctx, String caller, String summary, boolean bypassDndFamily) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String activeChannel = bypassDndFamily ? FAMILY_CHANNEL_ID : CHANNEL_ID;
            if (bypassDndFamily) {
                NotificationChannel famCh = new NotificationChannel(
                        FAMILY_CHANNEL_ID,
                        "Family Emergency Alerts (DND Override)",
                        NotificationManager.IMPORTANCE_HIGH
                );
                famCh.setBypassDnd(true);
                famCh.enableVibration(true);
                famCh.setVibrationPattern(new long[] { 0, 500, 250, 500, 250, 500 });
                Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (alarmUri == null) alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                famCh.setSound(alarmUri, attrs);
                nm.createNotificationChannel(famCh);
            } else {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "Urgent Call Alerts",
                        NotificationManager.IMPORTANCE_HIGH
                );
                nm.createNotificationChannel(ch);
            }

            Notification.Builder nb = new Notification.Builder(ctx, activeChannel)
                    .setSmallIcon(android.R.drawable.sym_call_missed)
                    .setContentTitle((bypassDndFamily ? "FAMILY URGENT: " : "URGENT CALL: ") + caller)
                    .setContentText(summary)
                    .setStyle(new Notification.BigTextStyle().bigText(summary))
                    .setCategory(bypassDndFamily ? Notification.CATEGORY_ALARM : Notification.CATEGORY_CALL)
                    .setAutoCancel(true);
            nm.notify((int) (System.currentTimeMillis() & 0x7fffffff), nb.build());
            CallLogBus.log((bypassDndFamily ? "[FAMILY DND OVERRIDE] " : "[NOTIFY] ") + "Alert posted for " + caller);
        } catch (Exception e) {
            CallLogBus.log("[NOTIFY ERR] " + e.getMessage());
        }
    }

    private static void sendTelegramAsync(Context ctx, String caller, String summary, TelegramCallback cb) {
        String[] cfg = getTelegramConfig(ctx);
        String token = cfg[0];
        String chatId = cfg[1];
        if (token.isEmpty() || chatId.isEmpty()) {
            String msg = "Not configured — enter Bot Token & Chat ID.";
            android.util.Log.w("MV3_TG", msg);
            CallLogBus.log("[TELEGRAM] " + msg);
            if (cb != null) cb.onResult(false, msg);
            return;
        }
        new Thread(() -> {
            try {
                String text = "URGENT CALL from " + caller + "\n" + summary;
                String body = "chat_id=" + URLEncoder.encode(chatId, "UTF-8")
                        + "&text=" + URLEncoder.encode(text, "UTF-8");
                URL url = new URL("https://api.telegram.org/bot" + token + "/sendMessage");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                String msg = code == 200 ? "Telegram connected (HTTP 200)" : ("Telegram error: HTTP " + code);
                android.util.Log.i("MV3_TG", msg);
                CallLogBus.log("[TELEGRAM] " + msg);
                conn.disconnect();
                if (cb != null) cb.onResult(code == 200, msg);
            } catch (Exception e) {
                String msg = "Telegram failed: " + e.getClass().getSimpleName() + " — " + e.getMessage();
                android.util.Log.e("MV3_TG", msg);
                CallLogBus.log("[TELEGRAM ERR] " + msg);
                if (cb != null) cb.onResult(false, msg);
            }
        }).start();
    }
}
