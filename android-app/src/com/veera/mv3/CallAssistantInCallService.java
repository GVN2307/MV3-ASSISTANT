package com.veera.mv3;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.telecom.VideoProfile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class CallAssistantInCallService extends InCallService implements TextToSpeech.OnInitListener {
    private static final String UTTERANCE_GREETING = "greeting";
    private static final String UTTERANCE_REPLY = "reply";

    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private String pendingGreeting = null;
    private String activeCallerNumber = "Other";
    private SpeechRecognizer speechRecognizer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService llmExecutor = Executors.newSingleThreadExecutor();
    private final Set<Call> handledCalls = new HashSet<>();

    @Override
    public void onCreate() {
        super.onCreate();
        tts = new TextToSpeech(this, this);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {}

            @Override
            public void onDone(String utteranceId) {
                if (UTTERANCE_GREETING.equals(utteranceId)) {
                    handler.post(() -> startListeningForCaller());
                }
            }

            @Override
            public void onError(String utteranceId) {}
        });
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            tts.setLanguage(Locale.US);
            ttsReady = true;
            if (pendingGreeting != null) {
                speak(pendingGreeting, UTTERANCE_GREETING);
                pendingGreeting = null;
            }
        }
    }

    private void speak(String text, String utteranceId) {
        if (ttsReady && tts != null) {
            tts.setLanguage(RustLlmRunner.containsTelugu(text) ? new Locale("te", "IN") : Locale.US);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId);
        } else if (UTTERANCE_GREETING.equals(utteranceId)) {
            pendingGreeting = text;
        }
    }

    private void startListeningForCaller() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            CallLogBus.log("[STT] SpeechRecognizer unavailable on this device/emulator.");
            return;
        }
        try {
            if (speechRecognizer != null) {
                speechRecognizer.destroy();
            }
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) { CallLogBus.log("[STT] Listening (Telugu/English)..."); }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onError(int error) {
                    CallLogBus.log("[STT] Recognition ended/error code=" + error);
                }

                @Override
                public void onResults(Bundle results) {
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) {
                        String transcript = matches.get(0);
                        CallLogBus.log("[STT] Caller said: \"" + transcript + "\"");
                        handleCallerTranscript(activeCallerNumber, transcript);
                    }
                }
            });

            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            intent.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"te-IN", "en-IN"});
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            CallLogBus.log("[STT ERR] " + e.getMessage());
        }
    }

    private void handleCallerTranscript(String number, String transcript) {
        llmExecutor.execute(() -> {
            try {
                RustLlmRunner.Result res = RustLlmRunner.run(this, number, transcript);
                String tag = res.urgent ? "[URGENT]" : "[NORMAL]";
                CallLogBus.log("[AI " + tag + "] " + res.reply);
                if (res.urgent) {
                    AlertNotifier.notifyUrgent(this, number, "Caller: \"" + transcript + "\"\nAI: " + res.reply);
                }
                String spoken = res.reply.replace("[URGENT]", "").replace("[NORMAL]", "").trim();
                if (!spoken.isEmpty()) {
                    speak(spoken, UTTERANCE_REPLY);
                }
            } catch (Exception e) {
                CallLogBus.log("[LLM ERR] " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        });
    }

    private String extractForwardedNumber(Call.Details details) {
        if (details == null || details.getExtras() == null) return null;
        Bundle extras = details.getExtras();
        StringBuilder keys = new StringBuilder();
        for (String k : extras.keySet()) {
            keys.append(k).append("=").append(extras.get(k)).append("; ");
        }
        if (keys.length() > 0) {
            CallLogBus.log("[EXTRAS] " + keys.toString());
        }
        String fwd = extras.getString("android.telecom.extra.LAST_FORWARDED_NUMBER");
        if (fwd == null && extras.containsKey("android.telecom.extra.LAST_FORWARDED_NUMBER")) {
            try {
                ArrayList<String> list = extras.getStringArrayList("android.telecom.extra.LAST_FORWARDED_NUMBER");
                if (list != null && !list.isEmpty()) {
                    fwd = list.get(0);
                }
            } catch (ClassCastException ignored) {}
        }
        return fwd;
    }

    private void maybeAnswerForwardedCall(Call call) {
        if (handledCalls.contains(call)) return;
        if (!AlertNotifier.isAutoAnswerEnabled(this)) return;
        if (call.getState() != Call.STATE_RINGING) return;

        Call.Details details = call.getDetails();
        String forwardedFrom = extractForwardedNumber(details);
        if (forwardedFrom == null || forwardedFrom.trim().isEmpty()) {
            CallLogBus.log("[CALL] Direct call (not forwarded) — NOT lifting.");
            return;
        }

        handledCalls.add(call);
        Uri handle = details != null ? details.getHandle() : null;
        String number = handle != null ? handle.getSchemeSpecificPart() : "Unknown";
        activeCallerNumber = number;
        boolean vip = RustLlmRunner.isVipNumber(number);

        CallLogBus.log("[CALL] Forwarded from " + forwardedFrom + " | Caller=" + number + (vip ? " [VIP]" : ""));
        handler.postDelayed(() -> {
            CallLogBus.log("[CALL] Auto-answering forwarded call from " + number);
            call.answer(VideoProfile.STATE_AUDIO_ONLY);
            setAudioRoute(CallAudioState.ROUTE_SPEAKER);
            if (vip) {
                CallLogBus.log("[ALERT] VIP emergency call! Notifying Veera immediately.");
                AlertNotifier.notifyUrgent(this, number, "VIP emergency forwarded call answered.");
                speak("Hello, he is currently busy. Can you please speak up? Why did you call?", UTTERANCE_GREETING);
            } else {
                speak("Hello, I'm Veera's call assistant. May I know the reason you've called?", UTTERANCE_GREETING);
            }
        }, 500);
    }

    @Override
    public void onCallAdded(Call call) {
        super.onCallAdded(call);
        Uri handle = call.getDetails() != null ? call.getDetails().getHandle() : null;
        String number = handle != null ? handle.getSchemeSpecificPart() : "Unknown";
        activeCallerNumber = number;
        boolean vip = RustLlmRunner.isVipNumber(number);

        CallLogBus.log("[CALL] Incoming from: " + number + (vip ? " [VIP EMERGENCY]" : ""));

        if (!AlertNotifier.isAutoAnswerEnabled(this)) {
            CallLogBus.log("[CALL] Auto-Answer is OFF; not lifting call.");
        } else {
            maybeAnswerForwardedCall(call);
        }

        call.registerCallback(new Call.Callback() {
            @Override
            public void onDetailsChanged(Call c, Call.Details details) {
                maybeAnswerForwardedCall(c);
            }

            @Override
            public void onStateChanged(Call c, int state) {
                if (state == Call.STATE_DISCONNECTED) {
                    handledCalls.remove(c);
                    CallLogBus.log("[CALL] Disconnected: " + number);
                    if (speechRecognizer != null) {
                        handler.post(() -> {
                            speechRecognizer.stopListening();
                            speechRecognizer.destroy();
                            speechRecognizer = null;
                        });
                    }
                }
            }
        });
    }

    @Override
    public void onDestroy() {
        llmExecutor.shutdown();
        if (speechRecognizer != null) {
            speechRecognizer.destroy();
        }
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }
}
