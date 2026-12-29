package com.veera.mv3;

import android.os.Handler;
import android.os.Looper;

public final class CallLogBus {
    public interface Listener {
        void onLog(String line);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final StringBuilder BUFFER = new StringBuilder();
    private static volatile Listener listener;

    private CallLogBus() {}

    public static void setListener(Listener l) {
        listener = l;
        if (l != null && BUFFER.length() > 0) {
            final String snapshot = BUFFER.toString();
            MAIN.post(() -> l.onLog(snapshot));
        }
    }

    public static void clearListener() {
        listener = null;
    }

    public static void log(String msg) {
        final String line = msg + "\n";
        synchronized (BUFFER) {
            BUFFER.append(line);
        }
        final Listener l = listener;
        if (l != null) {
            MAIN.post(() -> l.onLog(line));
        }
    }
}
