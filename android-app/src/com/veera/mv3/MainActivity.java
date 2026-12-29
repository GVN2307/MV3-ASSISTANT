package com.veera.mv3;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    private static final int REQ_PERMS = 1002;
    private static final int REQ_VOICE_CHAT = 1003;
    private static final int REQ_AUDIO_VOICE_MODE = 1004;
    private static final String UTTERANCE_VOICE_REPLY = "mv3_voice_reply";

    private static final int COLOR_YELLOW = Color.parseColor("#E5B84B");
    private static final int COLOR_RED = Color.parseColor("#D95B5B");
    private static final int COLOR_MUTED = Color.parseColor("#8F8C88");
    private static final int COLOR_TEXT = Color.parseColor("#EAE6E1");

    // Top bar
    private TextView tvHeaderTitle;
    private TextView tvHeaderSub;
    private TextView tvPrivacyPill;
    private LinearLayout headerAssistantActions;
    private TextView btnContextPill;
    private ImageButton btnSpeakToggle;
    private View headerDivider;

    // Containers & Tabs
    private ScrollView scrollMain;
    private ScrollView svChat;
    private LinearLayout panelHome;
    private LinearLayout panelAssistant;
    private LinearLayout panelActivity;
    private LinearLayout panelSettings;
    private View tabHome;
    private View tabAssistant;
    private View tabActivity;
    private View tabSettings;
    private android.widget.ImageView iconHome, iconAssistant, iconActivity, iconSettings;
    private TextView labelHome, labelAssistant, labelActivity, labelSettings;

    // Home
    private Switch swBusyMode;
    private Switch swLocalModel;
    private TextView tvRamBadge;
    private EditText etActivity;
    private TextView tvIntroPreview;
    private TextView tvSmsStatus;
    private TextView tvWaStatus;
    private TextView tvCalendarStatus;
    private LinearLayout containerRecentChats;

    // Assistant Chat
    private LinearLayout containerAssistantChat;
    private EditText etMemoryInput;
    private ImageButton btnComposerAction;
    private boolean speakRepliesEnabled = true;
    private volatile boolean isThinking = false;

    // Activity
    private LinearLayout containerActivityFeed;
    private TextView filterAll, filterUrgent, filterSms, filterCalls, filterWa;
    private String activeFilter = "all";

    // Settings
    private EditText etTgToken;
    private EditText etTgChatId;
    private TextView tvTgStatus;
    private TextView tvRamAvail;
    private TextView tvRamUsedTotal;
    private TextView tvRamLlmBadge;
    private TextView tvRamAlert;
    private View barRamUsed;
    private View barRamFree;

    // Live Voice Mode Overlay
    private LinearLayout overlayVoiceMode;
    private View voiceOrbRing;
    private View voiceOrbCore;
    private TextView tvVoiceState;
    private TextView tvVoiceCaption;
    private SpeechRecognizer voiceRecognizer;
    private ObjectAnimator orbRingAnimator;
    private ObjectAnimator orbCoreAnimator;
    private volatile boolean voiceModeActive = false;

    // Speech & Async
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable ramRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!GamingModeHelper.isGamingActive(MainActivity.this)) {
                refreshDeviceReadiness();
            }
            mainHandler.postDelayed(this, 1000L);
        }
    };
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        wireEvents();

        requestRuntimePermissions();
        handleAssistantLaunchIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAssistantLaunchIntent(intent);
    }

    private void handleAssistantLaunchIntent(Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_ASSIST.equals(action) || Intent.ACTION_VOICE_COMMAND.equals(action)) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true);
                setTurnScreenOn(true);
            }
            selectTab(1);
            mainHandler.post(() -> openLiveVoiceMode());
        }
    }

    private void bindViews() {
        tvHeaderTitle = findViewById(R.id.tvHeaderTitle);
        tvHeaderSub = findViewById(R.id.tvHeaderSub);
        tvPrivacyPill = findViewById(R.id.tvPrivacyPill);
        headerAssistantActions = findViewById(R.id.headerAssistantActions);
        btnContextPill = findViewById(R.id.btnContextPill);
        btnSpeakToggle = findViewById(R.id.btnSpeakToggle);
        headerDivider = findViewById(R.id.headerDivider);

        scrollMain = findViewById(R.id.scrollMain);
        svChat = findViewById(R.id.svChat);
        panelHome = findViewById(R.id.panelHome);
        panelAssistant = findViewById(R.id.panelAssistant);
        panelActivity = findViewById(R.id.panelActivity);
        panelSettings = findViewById(R.id.panelSettings);

        tabHome = findViewById(R.id.tabHome);
        tabAssistant = findViewById(R.id.tabAssistant);
        tabActivity = findViewById(R.id.tabActivity);
        tabSettings = findViewById(R.id.tabSettings);
        iconHome = findViewById(R.id.iconHome);
        iconAssistant = findViewById(R.id.iconAssistant);
        iconActivity = findViewById(R.id.iconActivity);
        iconSettings = findViewById(R.id.iconSettings);
        labelHome = findViewById(R.id.labelHome);
        labelAssistant = findViewById(R.id.labelAssistant);
        labelActivity = findViewById(R.id.labelActivity);
        labelSettings = findViewById(R.id.labelSettings);

        swBusyMode = findViewById(R.id.swBusyMode);
        swLocalModel = findViewById(R.id.swLocalModel);
        tvRamBadge = findViewById(R.id.tvRamBadge);
        etActivity = findViewById(R.id.etActivity);
        tvIntroPreview = findViewById(R.id.tvIntroPreview);
        tvSmsStatus = findViewById(R.id.tvSmsStatus);
        tvWaStatus = findViewById(R.id.tvWaStatus);
        tvCalendarStatus = findViewById(R.id.tvCalendarStatus);
        containerRecentChats = findViewById(R.id.containerRecentChats);

        containerAssistantChat = findViewById(R.id.containerAssistantChat);
        etMemoryInput = findViewById(R.id.etMemoryInput);
        btnComposerAction = findViewById(R.id.btnComposerAction);

        containerActivityFeed = findViewById(R.id.containerActivityFeed);
        filterAll = findViewById(R.id.filterAll);
        filterUrgent = findViewById(R.id.filterUrgent);
        filterSms = findViewById(R.id.filterSms);
        filterCalls = findViewById(R.id.filterCalls);
        filterWa = findViewById(R.id.filterWa);

        etTgToken = findViewById(R.id.etTgToken);
        etTgChatId = findViewById(R.id.etTgChatId);
        tvTgStatus = findViewById(R.id.tvTgStatus);
        tvRamAvail = findViewById(R.id.tvRamAvail);
        tvRamUsedTotal = findViewById(R.id.tvRamUsedTotal);
        tvRamLlmBadge = findViewById(R.id.tvRamLlmBadge);
        tvRamAlert = findViewById(R.id.tvRamAlert);
        barRamUsed = findViewById(R.id.barRamUsed);
        barRamFree = findViewById(R.id.barRamFree);

        overlayVoiceMode = findViewById(R.id.overlayVoiceMode);
        voiceOrbRing = findViewById(R.id.voiceOrbRing);
        voiceOrbCore = findViewById(R.id.voiceOrbCore);
        tvVoiceState = findViewById(R.id.tvVoiceState);
        tvVoiceCaption = findViewById(R.id.tvVoiceCaption);
    }

    private void initTtsIfNeeded() {
        if (isFinishing() || isDestroyed() || tts != null) return;
        executor.execute(() -> {
            if (tts != null || isFinishing() || isDestroyed()) return;
            try {
                TextToSpeech instance = new TextToSpeech(getApplicationContext(), this);
                instance.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String utteranceId) {}

                    @Override
                    public void onDone(String utteranceId) {
                        if (UTTERANCE_VOICE_REPLY.equals(utteranceId) && voiceModeActive) {
                            mainHandler.postDelayed(() -> {
                                if (voiceModeActive) {
                                    startInlineVoiceListening();
                                }
                            }, 350);
                        }
                    }

                    @Override
                    public void onError(String utteranceId) {
                        if (UTTERANCE_VOICE_REPLY.equals(utteranceId) && voiceModeActive) {
                            mainHandler.post(() -> setVoiceUiState("Tap mic to speak", "Ready when you are", false));
                        }
                    }
                });
                tts = instance;
            } catch (Exception ignored) {}
        });
    }

    private void wireEvents() {
        tabHome.setOnClickListener(v -> selectTab(0));
        tabAssistant.setOnClickListener(v -> selectTab(1));
        tabActivity.setOnClickListener(v -> selectTab(2));
        tabSettings.setOnClickListener(v -> selectTab(3));

        // Home
        swBusyMode.setChecked(AgentMemoryStore.isAgentEnabled(this));
        swLocalModel.setChecked(AgentMemoryStore.isModelEnabled(this));
        swBusyMode.setOnCheckedChangeListener((btn, checked) -> {
            AgentMemoryStore.setAgentEnabled(this, checked);
            refreshStatusHeader();
        });
        swLocalModel.setOnCheckedChangeListener((btn, checked) -> {
            AgentMemoryStore.setModelEnabled(this, checked);
            refreshStatusHeader();
            refreshDeviceReadiness();
        });
        findViewById(R.id.btnStopAll).setOnClickListener(v -> {
            AgentMemoryStore.stopAllSending(this);
            swBusyMode.setChecked(false);
            swLocalModel.setChecked(false);
            Switch swAll = findViewById(R.id.swReplyAll);
            if (swAll != null) swAll.setChecked(false);
            refreshContactSwitches();
            refreshStatusHeader();
            refreshDeviceReadiness();
            Toast.makeText(this, "All auto-replies stopped", Toast.LENGTH_SHORT).show();
        });

        etActivity.setText(AgentMemoryStore.getCurrentActivity(this));
        findViewById(R.id.btnSaveActivity).setOnClickListener(v -> {
            String act = etActivity.getText().toString().trim();
            AgentMemoryStore.setCurrentActivity(this, act);
            refreshIntroPreview();
            if (CalendarHelper.hasTimeExpression(act)) {
                CalendarHelper.writeEventFromText(this, act);
            }
            Toast.makeText(this, "Status updated", Toast.LENGTH_SHORT).show();
        });

        View.OnClickListener openVoiceFromHome = v -> {
            selectTab(1);
            mainHandler.post(() -> openLiveVoiceMode());
        };
        findViewById(R.id.cardTalkToMv3).setOnClickListener(openVoiceFromHome);
        findViewById(R.id.btnQuickVoice).setOnClickListener(openVoiceFromHome);
        findViewById(R.id.cardSmsChannel).setOnClickListener(v -> requestRuntimePermissions());
        findViewById(R.id.cardWaChannel).setOnClickListener(v -> openNotificationAccess());
        findViewById(R.id.cardCalendarChannel).setOnClickListener(v -> {
            if (!CalendarHelper.hasReadPermission(this) || !CalendarHelper.hasWritePermission(this)) {
                requestRuntimePermissions();
            } else {
                String label = CalendarHelper.getLinkedCalendarLabel(this);
                String msg = label != null ? "Linked to: " + label : "No writable calendar found on device.";
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.tvSeeAllActivity).setOnClickListener(v -> selectTab(2));

        // Assistant header actions
        btnContextPill.setOnClickListener(v -> showSavedContextDialog());
        findViewById(R.id.btnClearChat).setOnClickListener(v -> confirmClearChat());
        btnSpeakToggle.setOnClickListener(v -> {
            speakRepliesEnabled = !speakRepliesEnabled;
            btnSpeakToggle.setImageResource(speakRepliesEnabled ? R.drawable.ic_volume_on : R.drawable.ic_volume_off);
            if (!speakRepliesEnabled && tts != null) tts.stop();
            Toast.makeText(this, speakRepliesEnabled ? "Voice replies on" : "Voice replies muted", Toast.LENGTH_SHORT).show();
        });

        // Assistant composer
        findViewById(R.id.btnPlusAction).setOnClickListener(v -> showQuickActionsDialog());
        findViewById(R.id.btnMicChat).setOnClickListener(v -> startVoiceDictation());
        btnComposerAction.setOnClickListener(v -> {
            String current = etMemoryInput.getText().toString().trim();
            if (current.isEmpty()) {
                openLiveVoiceMode();
            } else {
                sendAssistantChatMessage(current, false);
            }
        });
        etMemoryInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                boolean hasText = s != null && s.toString().trim().length() > 0;
                btnComposerAction.setImageResource(hasText ? R.drawable.ic_send : R.drawable.ic_waveform);
            }
        });
        etMemoryInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                String current = etMemoryInput.getText().toString().trim();
                if (!current.isEmpty()) {
                    sendAssistantChatMessage(current, false);
                }
                return true;
            }
            return false;
        });

        // Live Voice Mode controls
        findViewById(R.id.btnVoiceClose).setOnClickListener(v -> closeLiveVoiceMode());
        findViewById(R.id.btnVoiceMicRetry).setOnClickListener(v -> {
            if (tts != null) tts.stop();
            startInlineVoiceListening();
        });

        // Activity filters
        filterAll.setOnClickListener(v -> setActivityFilter("all"));
        filterUrgent.setOnClickListener(v -> setActivityFilter("urgent"));
        filterSms.setOnClickListener(v -> setActivityFilter("sms"));
        filterCalls.setOnClickListener(v -> setActivityFilter("call"));
        filterWa.setOnClickListener(v -> setActivityFilter("apps"));
        findViewById(R.id.btnClearActivity).setOnClickListener(v -> confirmClearActivity());

        // Settings
        Switch swTestContactsOnly = findViewById(R.id.swTestContactsOnly);
        if (swTestContactsOnly != null) {
            swTestContactsOnly.setChecked(AgentMemoryStore.isTestModeOnly(this));
            swTestContactsOnly.setOnCheckedChangeListener((btn, checked) -> {
                AgentMemoryStore.setTestModeOnly(this, checked);
                Toast.makeText(this,
                        checked ? "Test contacts only ON (drafts for others)" : "Auto-reply enabled for all contacts",
                        Toast.LENGTH_SHORT).show();
            });
        }
        Switch swReplyAll = findViewById(R.id.swReplyAll);
        if (swReplyAll != null) {
            swReplyAll.setChecked(AgentMemoryStore.isReplyAllEnabled(this));
            swReplyAll.setOnCheckedChangeListener((btn, checked) -> {
                AgentMemoryStore.setReplyAllEnabled(this, checked);
                Toast.makeText(this,
                        checked ? "Reply to all ON (switched-off contacts stay off)" : "Reply to all OFF",
                        Toast.LENGTH_SHORT).show();
            });
        }
        findViewById(R.id.btnWaAccess).setOnClickListener(v -> openNotificationAccess());
        EditText etAddContact = findViewById(R.id.etAddTestContact);
        View btnAddContact = findViewById(R.id.btnAddTestContact);
        if (btnAddContact != null && etAddContact != null) {
            btnAddContact.setOnClickListener(v -> {
                String entry = etAddContact.getText().toString().trim();
                if (!entry.isEmpty()) {
                    AgentMemoryStore.addCustomTestContact(this, entry);
                    etAddContact.setText("");
                    refreshContactSwitches();
                    Toast.makeText(this, "Added " + entry + " (OFF by default)", Toast.LENGTH_SHORT).show();
                }
            });
        }
        refreshContactSwitches();
        findViewById(R.id.btnRequestPerms).setOnClickListener(v -> requestRuntimePermissions());
        findViewById(R.id.cardRamMonitor).setOnClickListener(v -> refreshDeviceReadiness());

        String[] tg = AlertNotifier.getTelegramConfig(this);
        etTgToken.setText(tg[0]);
        etTgChatId.setText(tg[1]);
        if (!tg[0].isEmpty() && !tg[1].isEmpty()) {
            tvTgStatus.setText("Telegram alerts connected.");
            tvTgStatus.setTextColor(COLOR_YELLOW);
            tvTgStatus.setVisibility(View.VISIBLE);
        }

        findViewById(R.id.btnSaveTg).setOnClickListener(v -> {
            String tok = etTgToken.getText().toString().trim();
            String cid = etTgChatId.getText().toString().trim();
            AlertNotifier.saveTelegramConfig(this, tok, cid);
            tvTgStatus.setVisibility(View.VISIBLE);
            if (!tok.isEmpty() && !cid.isEmpty()) {
                tvTgStatus.setText("Sending test alert to Telegram...");
                tvTgStatus.setTextColor(COLOR_MUTED);
                AlertNotifier.notifyUrgentWithCallback(this, "MV3 Alerts",
                        "Urgent alerts are connected and ready.",
                        (ok, statusText) -> runOnUiThread(() -> {
                            tvTgStatus.setText(statusText);
                            tvTgStatus.setTextColor(ok ? COLOR_YELLOW : COLOR_RED);
                        }));
            } else {
                tvTgStatus.setText("Telegram alerts cleared.");
                tvTgStatus.setTextColor(COLOR_MUTED);
            }
        });

        android.widget.EditText etFamilyContacts = findViewById(R.id.etFamilyContacts);
        TextView tvSafetyExtrasStatus = findViewById(R.id.tvSafetyExtrasStatus);
        if (etFamilyContacts != null) {
            etFamilyContacts.setText(AgentMemoryStore.getFamilyContactsRaw(this));
        }
        View btnSaveFamily = findViewById(R.id.btnSaveFamily);
        if (btnSaveFamily != null) {
            btnSaveFamily.setOnClickListener(v -> {
                String raw = etFamilyContacts != null ? etFamilyContacts.getText().toString().trim() : "";
                AgentMemoryStore.setFamilyContactsRaw(this, raw);
                updateSafetyExtrasStatus(tvSafetyExtrasStatus);
                Toast.makeText(this, "Family VIP list saved", Toast.LENGTH_SHORT).show();
            });
        }
        View btnDndAccess = findViewById(R.id.btnDndAccess);
        if (btnDndAccess != null) {
            btnDndAccess.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
                } catch (Exception e) {
                    Toast.makeText(this, "Open system DND settings manually", Toast.LENGTH_SHORT).show();
                }
            });
        }
        View btnUsageAccess = findViewById(R.id.btnUsageAccess);
        if (btnUsageAccess != null) {
            btnUsageAccess.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                } catch (Exception e) {
                    Toast.makeText(this, "Open Usage Access settings manually", Toast.LENGTH_SHORT).show();
                }
            });
        }
        updateSafetyExtrasStatus(tvSafetyExtrasStatus);
    }

    private void updateSafetyExtrasStatus(TextView tv) {
        if (tv == null) return;
        boolean dnd = AlertNotifier.hasDndAccess(this);
        boolean usage = GamingModeHelper.hasUsageAccess(this);
        tv.setText("DND override: " + (dnd ? "Enabled" : "Needs access")
                + "  ·  Gaming auto-detect: " + (usage ? "Active" : "Needs Usage Access"));
        tv.setTextColor((dnd && usage) ? COLOR_YELLOW : COLOR_MUTED);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAll();
        updateSafetyExtrasStatus(findViewById(R.id.tvSafetyExtrasStatus));
        mainHandler.removeCallbacks(ramRefreshRunnable);
        mainHandler.postDelayed(ramRefreshRunnable, 1000L);
    }

    @Override
    protected void onPause() {
        mainHandler.removeCallbacks(ramRefreshRunnable);
        super.onPause();
    }

    private void refreshAll() {
        refreshDeviceReadiness();
        refreshStatusHeader();
        refreshChannelStatus();
        refreshIntroPreview();
        refreshContextPill();
        refreshAssistantChat();
        refreshRecentChats();
        refreshActivityFeed();
    }

    private void selectTab(int index) {
        boolean isAssistant = (index == 1);
        scrollMain.setVisibility(isAssistant ? View.GONE : View.VISIBLE);
        panelAssistant.setVisibility(isAssistant ? View.VISIBLE : View.GONE);

        panelHome.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        panelActivity.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        panelSettings.setVisibility(index == 3 ? View.VISIBLE : View.GONE);

        tvPrivacyPill.setVisibility(isAssistant ? View.GONE : View.VISIBLE);
        headerAssistantActions.setVisibility(isAssistant ? View.VISIBLE : View.GONE);
        headerDivider.setVisibility(isAssistant ? View.VISIBLE : View.GONE);

        styleTab(iconHome, labelHome, index == 0);
        styleTab(iconAssistant, labelAssistant, index == 1);
        styleTab(iconActivity, labelActivity, index == 2);
        styleTab(iconSettings, labelSettings, index == 3);

        if (index == 0) {
            tvHeaderTitle.setText("MV3");
            tvHeaderSub.setText("Personal call & message assistant");
            refreshRecentChats();
        } else if (index == 1) {
            tvHeaderTitle.setText("MV3");
            tvHeaderSub.setText("Voice & chat assistant");
            refreshContextPill();
            refreshAssistantChat();
            scrollChatToBottom();
        } else if (index == 2) {
            tvHeaderTitle.setText("Activity");
            tvHeaderSub.setText("Handled calls & messages");
            refreshActivityFeed();
        } else {
            tvHeaderTitle.setText("Settings");
            tvHeaderSub.setText("Alerts, access & privacy");
            refreshDeviceReadiness();
        }
    }

    private void styleTab(android.widget.ImageView icon, TextView label, boolean active) {
        int color = active ? COLOR_YELLOW : COLOR_MUTED;
        icon.setColorFilter(color);
        label.setTextColor(color);
        label.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
    }

    private void refreshContextPill() {
        int count = AgentMemoryStore.getMemoryCount(this);
        btnContextPill.setText("Context · " + count);
    }

    private void refreshStatusHeader() {
        boolean busy = AgentMemoryStore.isAgentEnabled(this);
        boolean model = AgentMemoryStore.isModelEnabled(this);
        tvPrivacyPill.setText(busy ? "\u25CF Active" : "\u25CF Standby");
        tvPrivacyPill.setTextColor(busy ? COLOR_YELLOW : COLOR_MUTED);
        tvPrivacyPill.setBackgroundResource(busy ? R.drawable.bg_pill_amber : R.drawable.bg_btn_ghost);
        tvRamBadge.setText(model ? "On-device AI · runs when needed" : "Using standard auto-reply");
    }

    private void refreshChannelStatus() {
        boolean smsOk = checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED;
        tvSmsStatus.setText(smsOk ? "Ready" : "Allow access");
        tvSmsStatus.setTextColor(smsOk ? COLOR_YELLOW : COLOR_RED);

        boolean waOk = isNotificationListenerEnabled();
        tvWaStatus.setText(waOk ? "Connected" : "Tap to connect");
        tvWaStatus.setTextColor(waOk ? COLOR_YELLOW : COLOR_RED);

        if (tvCalendarStatus != null) {
            if (!CalendarHelper.hasReadPermission(this) || !CalendarHelper.hasWritePermission(this)) {
                tvCalendarStatus.setText("Allow access");
                tvCalendarStatus.setTextColor(COLOR_RED);
            } else {
                String label = CalendarHelper.getLinkedCalendarLabel(this);
                if (label != null) {
                    tvCalendarStatus.setText("Connected · " + label);
                    tvCalendarStatus.setTextColor(COLOR_YELLOW);
                } else {
                    tvCalendarStatus.setText("No writable calendar found");
                    tvCalendarStatus.setTextColor(COLOR_MUTED);
                }
            }
        }
    }

    private boolean isNotificationListenerEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (flat == null || flat.isEmpty()) return false;
        ComponentName cn = new ComponentName(this, WhatsAppAutoReplyService.class);
        return flat.contains(cn.flattenToString()) || flat.contains(getPackageName());
    }

    private void refreshIntroPreview() {
        tvIntroPreview.setText("Auto-reply: \"" + AgentMemoryStore.buildMissedCallIntroMessage(this) + "\"");
    }

    private void refreshDeviceReadiness() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);

            double totalGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0);
            double availGb = mi.availMem / (1024.0 * 1024.0 * 1024.0);
            double usedGb = Math.max(0.0, totalGb - availGb);
            long availMb = mi.availMem / (1024L * 1024L);
            int usedPct = totalGb > 0 ? (int) Math.round((usedGb / totalGb) * 100.0) : 0;
            usedPct = Math.max(1, Math.min(99, usedPct));

            tvRamAvail.setText(String.format(Locale.US, "%.1f GB available", availGb));
            tvRamUsedTotal.setText(String.format(Locale.US, " · %.1f GB total", totalGb));

            LinearLayout.LayoutParams lpUsed = (LinearLayout.LayoutParams) barRamUsed.getLayoutParams();
            LinearLayout.LayoutParams lpFree = (LinearLayout.LayoutParams) barRamFree.getLayoutParams();
            lpUsed.weight = usedPct;
            lpFree.weight = Math.max(1, 100 - usedPct);
            barRamUsed.setLayoutParams(lpUsed);
            barRamFree.setLayoutParams(lpFree);

            if (availMb < 650L) {
                barRamUsed.setBackgroundColor(COLOR_RED);
                tvRamLlmBadge.setText("Low memory");
                tvRamLlmBadge.setTextColor(COLOR_RED);
                tvRamAlert.setText("Smart replies are paused to keep your phone responsive.");
                tvRamAlert.setTextColor(COLOR_RED);
            } else {
                barRamUsed.setBackgroundColor(COLOR_YELLOW);
                tvRamLlmBadge.setText("Ready");
                tvRamLlmBadge.setTextColor(COLOR_YELLOW);
                tvRamAlert.setText("Runs privately on your phone only when replying.");
                tvRamAlert.setTextColor(COLOR_MUTED);
            }
        } catch (Exception ignored) {}
    }

    // ================= ASSISTANT CHAT ENGINE =================

    private void showQuickActionsDialog() {
        String[] options = new String[] {
                "Set status: In a meeting until 5 PM",
                "Share plan: Tomorrow 3:30 PM movie",
                "Add rule: Never share OTPs",
                "Summarize recent emails",
                "Manage saved context",
                "Clear conversation"
        };
        new AlertDialog.Builder(this)
                .setTitle("Quick actions")
                .setItems(options, (d, which) -> {
                    switch (which) {
                        case 0:
                            sendAssistantChatMessage("In a meeting until 5:00 PM. Ask callers to leave a short message.", false);
                            break;
                        case 1:
                            sendAssistantChatMessage("Tomorrow at 3:30 PM I'm free for the movie.", false);
                            break;
                        case 2:
                            sendAssistantChatMessage("Never share OTPs or private info. Let them know I'll follow up.", false);
                            break;
                        case 3:
                            summarizeRecentEmails(false);
                            break;
                        case 4:
                            showSavedContextDialog();
                            break;
                        case 5:
                            confirmClearChat();
                            break;
                    }
                })
                .show();
    }

    private void confirmClearChat() {
        new AlertDialog.Builder(this)
                .setTitle("Clear conversation?")
                .setMessage("This clears the chat history on this screen. Saved context notes stay until you remove them.")
                .setPositiveButton("Clear", (d, w) -> {
                    AgentMemoryStore.clearAssistantChat(this);
                    refreshAssistantChat();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmClearActivity() {
        new AlertDialog.Builder(this)
                .setTitle("Clear all activity?")
                .setMessage("This deletes all logged calls and messages from Activity on this device.")
                .setPositiveButton("Clear All", (d, w) -> {
                    AgentMemoryStore.clearActivityLog(this);
                    refreshActivityFeed();
                    refreshRecentChats();
                    Toast.makeText(this, "Activity cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showSavedContextDialog() {
        JSONArray notes = AgentMemoryStore.getMemoryNotesArray(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        if (notes.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText("No saved context yet. Anything you tell MV3 in chat is remembered automatically.");
            empty.setTextColor(COLOR_MUTED);
            empty.setTextSize(13f);
            box.addView(empty);
        } else {
            for (int i = notes.length() - 1; i >= 0; i--) {
                final int noteIndex = i;
                JSONObject obj = notes.optJSONObject(i);
                if (obj == null) continue;
                String tag = obj.optString("tag", "NOTE");
                String text = obj.optString("text", "");

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackgroundResource(R.drawable.bg_card);
                int p = dp(12);
                row.setPadding(p, p, p, p);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(8);
                row.setLayoutParams(lp);

                TextView t = new TextView(this);
                t.setText(tag + "  ·  " + text);
                t.setTextColor(COLOR_TEXT);
                t.setTextSize(13f);

                LinearLayout actions = new LinearLayout(this);
                actions.setOrientation(LinearLayout.HORIZONTAL);
                actions.setPadding(0, dp(6), 0, 0);

                TextView addCal = new TextView(this);
                addCal.setText("+ Calendar");
                addCal.setTextColor(COLOR_YELLOW);
                addCal.setTextSize(11f);
                addCal.setTypeface(null, Typeface.BOLD);
                addCal.setPadding(0, 0, dp(16), 0);
                addCal.setOnClickListener(v -> openGoogleCalendarForNote(text));

                TextView rm = new TextView(this);
                rm.setText("Remove");
                rm.setTextColor(COLOR_RED);
                rm.setTextSize(11f);
                rm.setOnClickListener(v -> {
                    AgentMemoryStore.deleteMemoryNoteAt(this, noteIndex);
                    refreshContextPill();
                    Toast.makeText(this, "Removed", Toast.LENGTH_SHORT).show();
                    showSavedContextDialog();
                });

                actions.addView(addCal);
                actions.addView(rm);
                row.addView(t);
                row.addView(actions);
                box.addView(row);
            }
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("Saved context (" + notes.length() + ")")
                .setView(sv)
                .setPositiveButton("Done", null)
                .setNeutralButton("Clean up", (d, w) -> showSmartCleanupDialog())
                .show();
    }

    private void summarizeRecentEmails(boolean fromVoiceMode) {
        String emailSummary = AgentMemoryStore.getRecentEmailsSummary(this, 6);
        if (emailSummary.isEmpty()) {
            String msg = "I haven't captured any email notifications yet. Enable Notification Access in Settings and I'll keep track of new Gmail subjects for you.";
            AgentMemoryStore.appendAssistantMessage(this, "assistant", msg);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(msg, fromVoiceMode);
            return;
        }
        AgentMemoryStore.appendAssistantMessage(this, "user", "Summarize my recent emails");
        isThinking = true;
        refreshAssistantChat();
        scrollChatToBottom();

        executor.execute(() -> {
            String reply;
            try {
                if (AgentMemoryStore.isModelEnabled(MainActivity.this)) {
                    RustLlmRunner.Result res = RustLlmRunner.runWithMemory(
                            MainActivity.this,
                            AgentMemoryStore.getOwnerName(MainActivity.this),
                            "Summarize these recent emails concisely in 1-2 sentences:\n" + emailSummary,
                            AgentMemoryStore.getCurrentActivity(MainActivity.this),
                            AgentMemoryStore.getMemoryNotes(MainActivity.this)
                    );
                    reply = res.reply.replace("[URGENT]", "").replace("[NORMAL]", "").trim();
                    if (reply.isEmpty()) reply = "Recent emails:\n" + emailSummary;
                } else {
                    reply = "Recent emails:\n" + emailSummary + "\n(Enable Smart Replies on Home for AI summaries.)";
                }
            } catch (Exception e) {
                reply = "Recent emails:\n" + emailSummary;
            }
            isThinking = false;
            AgentMemoryStore.appendAssistantMessage(MainActivity.this, "assistant", reply);
            final String finalReply = reply;
            runOnUiThread(() -> {
                refreshAssistantChat();
                scrollChatToBottom();
                speakIfNeeded(finalReply, fromVoiceMode);
            });
        });
    }

    private void sendAssistantChatMessage(String rawText, boolean fromVoiceMode) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) return;
        etMemoryInput.setText("");

        String lower = text.toLowerCase(Locale.US);
        if (lower.contains("where am i")
                || lower.contains("where i am")
                || lower.contains("my location")
                || lower.contains("my status")
                || lower.contains("what am i doing")) {
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            isThinking = true;
            refreshAssistantChat();
            scrollChatToBottom();
            executor.execute(() -> {
                String status = AgentMemoryStore.getCurrentActivity(MainActivity.this);
                String loc = LocationHelper.hasPermission(MainActivity.this)
                        ? LocationHelper.getReadableLocation(MainActivity.this)
                        : null;
                String cal = CalendarHelper.getUpcomingScheduleSummary(MainActivity.this);
                StringBuilder reply = new StringBuilder();
                if (loc != null) {
                    reply.append("Location: ").append(loc);
                } else if (!LocationHelper.hasPermission(MainActivity.this)) {
                    reply.append("Location: Permission needed (tap Permissions in Settings)");
                } else {
                    reply.append("Location: No recent GPS fix yet");
                }
                reply.append("\nStatus: ").append(status);
                if (cal != null && !cal.trim().isEmpty()) {
                    String firstEvent = cal.trim().split("\n")[0];
                    reply.append("\nNext event: ").append(firstEvent.replaceFirst("^-\\s*", ""));
                }
                isThinking = false;
                String finalReply = reply.toString();
                AgentMemoryStore.appendAssistantMessage(MainActivity.this, "assistant", finalReply);
                runOnUiThread(() -> {
                    refreshAssistantChat();
                    scrollChatToBottom();
                    speakIfNeeded(finalReply, fromVoiceMode);
                });
            });
            return;
        }
        // Owner tool: search messages/calls/notifications from a specific sender
        Matcher senderMsgMatcher = Pattern.compile(
                "(?:did\\s+i\\s+get\\s+(?:any\\s+)?(?:messages?|msgs?|texts?|calls?|updates?)\\s+from|any\\s+(?:messages?|msgs?|texts?|calls?)\\s+from|(?:show|check|get|list|find)\\s+(?:messages?|msgs?|texts?|calls?)\\s+from|what\\s+did\\s+.+?\\s+say\\s+from|messages?\\s+from)\\s+([A-Za-z0-9\\s+._-]{2,40})\\??$",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        Matcher senderVerbMatcher = Pattern.compile(
                "^did\\s+([A-Za-z0-9\\s+._-]{2,32}?)\\s+(?:message|msg|text|call|ping|whatsapp)\\s*(?:me)?\\??$",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        String senderQuery = null;
        if (senderMsgMatcher.find()) {
            senderQuery = senderMsgMatcher.group(1).trim();
        } else if (senderVerbMatcher.find()) {
            senderQuery = senderVerbMatcher.group(1).trim();
        }
        if (senderQuery != null && !senderQuery.isEmpty()) {
            final String qSender = senderQuery;
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            isThinking = true;
            refreshAssistantChat();
            scrollChatToBottom();
            executor.execute(() -> {
                String hits = AgentMemoryStore.searchMessagesFromSender(MainActivity.this, qSender, 8);
                String facts = hits.isEmpty()
                        ? ("No messages or calls found from " + qSender + " in MV3 local history.")
                        : ("Messages/calls matching " + qSender + ":\n" + hits);
                RustLlmRunner.Result res = RustLlmRunner.runRagOwnerAnswer(MainActivity.this, text, facts);
                String reply = res.reply;
                isThinking = false;
                AgentMemoryStore.appendAssistantMessage(MainActivity.this, "assistant", reply);
                runOnUiThread(() -> {
                    refreshAssistantChat();
                    scrollChatToBottom();
                    speakIfNeeded(reply, fromVoiceMode);
                });
            });
            return;
        }
        // Owner tool: search captured emails
        Matcher emailSearchMatcher = Pattern.compile(
                "^(?:search|find|check)\\s+emails?(?:\\s+(?:from|about|for))?\\s+(.+)$",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        if (emailSearchMatcher.find()) {
            String query = emailSearchMatcher.group(1).trim();
            String hits = AgentMemoryStore.searchEmails(this, query, 6);
            String reply = hits.isEmpty()
                    ? "No captured emails matching \"" + query + "\"."
                    : "Emails matching \"" + query + "\":\n" + hits;
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", reply);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(reply, fromVoiceMode);
            return;
        }
        // Owner tool: reschedule calendar event
        Matcher moveCalMatcher = Pattern.compile(
                "^(?:reschedule|move)\\s+(.+?)\\s+(?:to|at)\\s+(.+)$",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        if (moveCalMatcher.find()) {
            String eventQuery = moveCalMatcher.group(1).trim();
            String newTime = moveCalMatcher.group(2).trim();
            String moved = CalendarHelper.rescheduleEventByTitle(this, eventQuery, newTime);
            String reply = moved != null
                    ? "Rescheduled: " + moved
                    : "Couldn't find an upcoming event matching \"" + eventQuery + "\" (or Calendar permission is missing).";
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", reply);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(reply, fromVoiceMode);
            return;
        }
        // Owner tool: delete plan for today/tomorrow/date & optionally mark holiday
        if ((lower.contains("delete") || lower.contains("clear") || lower.contains("cancel"))
                && (lower.contains("plan") || lower.contains("event") || lower.contains("schedule"))) {
            java.util.Calendar targetDay = CalendarHelper.parseDateFromText(text);
            if (targetDay == null) targetDay = java.util.Calendar.getInstance();
            int removed = CalendarHelper.deleteEventsForDay(this, targetDay);
            StringBuilder sb = new StringBuilder();
            if (!CalendarHelper.hasWritePermission(this)) {
                sb.append("Calendar write permission is needed.");
            } else {
                sb.append("Deleted ").append(removed).append(" event(s).");
                if (lower.contains("holiday")) {
                    String hol = CalendarHelper.markHoliday(this, targetDay, "Holiday");
                    if (hol != null) sb.append("\nMarked holiday: ").append(hol);
                }
            }
            String reply = sb.toString();
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", reply);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(reply, fromVoiceMode);
            return;
        }
        // Owner tool: mark holiday directly
        if (lower.contains("mark") && lower.contains("holiday")) {
            java.util.Calendar targetDay = CalendarHelper.parseDateFromText(text);
            if (targetDay == null) targetDay = java.util.Calendar.getInstance();
            String hol = CalendarHelper.markHoliday(this, targetDay, "Holiday");
            String reply = hol != null
                    ? "Marked holiday: " + hol
                    : "Couldn't mark holiday (check Calendar permission).";
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", reply);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(reply, fromVoiceMode);
            return;
        }
        // Owner tool: schedule for tomorrow / specific date (RAG -> 1B phrasing)
        if (lower.contains("schedule") && (lower.contains("tomorrow") || lower.contains("today") || CalendarHelper.parseDateFromText(text) != null)) {
            final java.util.Calendar parsedDay = CalendarHelper.parseDateFromText(text);
            final java.util.Calendar targetDay = parsedDay != null ? parsedDay : java.util.Calendar.getInstance();
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            isThinking = true;
            refreshAssistantChat();
            scrollChatToBottom();
            executor.execute(() -> {
                String daySummary = CalendarHelper.getScheduleForDay(MainActivity.this, targetDay);
                java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("EEE, MMM d", Locale.US);
                String label = df.format(targetDay.getTime());
                String facts = daySummary.isEmpty()
                        ? (CalendarHelper.hasReadPermission(MainActivity.this)
                            ? "No events scheduled for " + label + "."
                            : "Calendar permission is needed.")
                        : "Schedule for " + label + ":\n" + daySummary;
                RustLlmRunner.Result res = RustLlmRunner.runRagOwnerAnswer(MainActivity.this, text, facts);
                String reply = res.reply;
                isThinking = false;
                AgentMemoryStore.appendAssistantMessage(MainActivity.this, "assistant", reply);
                runOnUiThread(() -> {
                    refreshAssistantChat();
                    scrollChatToBottom();
                    speakIfNeeded(reply, fromVoiceMode);
                });
            });
            return;
        }
        // Owner tool: upcoming calendar / next event
        if (lower.contains("my calendar")
                || lower.contains("next event")
                || lower.contains("upcoming event")
                || lower.contains("upcoming calendar")) {
            String cal = CalendarHelper.getUpcomingScheduleSummary(this);
            String reply = cal.isEmpty()
                    ? (CalendarHelper.hasReadPermission(this)
                        ? "No upcoming events in the next 48 hours."
                        : "Calendar permission is needed — tap Calendar on Home to connect.")
                    : "Upcoming calendar (next 48h):\n" + cal;
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", reply);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(reply, fromVoiceMode);
            return;
        }
        // Owner tool: draft/send SMS with confirmation
        Matcher smsCmdMatcher = Pattern.compile(
                "^(?:send\\s+sms\\s+to|sms|text)\\s+([^:]+?)\\s*:\\s*(.+)$",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        if (smsCmdMatcher.find()) {
            String target = smsCmdMatcher.group(1).trim();
            String smsBody = smsCmdMatcher.group(2).trim();
            String number = AgentMemoryStore.findContactNumberByName(this, target);
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            if (number == null) {
                String reply = "Couldn't find a phone number for \"" + target + "\". Try including the number directly.";
                AgentMemoryStore.appendAssistantMessage(this, "assistant", reply);
                refreshAssistantChat();
                scrollChatToBottom();
                speakIfNeeded(reply, fromVoiceMode);
                return;
            }
            String draftReply = "Draft ready for " + target + " (" + number + "):\n\"" + smsBody + "\"\nConfirm in the popup to send.";
            AgentMemoryStore.appendAssistantMessage(this, "assistant", draftReply);
            refreshAssistantChat();
            scrollChatToBottom();
            confirmAndSendOwnerSms(target, number, smsBody);
            return;
        }
        if (lower.contains("what did i do")
                || lower.contains("what have i done")
                || lower.contains("my day")
                || lower.contains("today's schedule")
                || lower.contains("schedule today")
                || lower.contains("what do i have today")) {
            String daySummary = AgentMemoryStore.buildDayScheduleSummary(this);
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", daySummary);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(daySummary, fromVoiceMode);
            return;
        }
        if (lower.contains("summarize everything")
                || lower.contains("catch me up")
                || lower.contains("what did i miss")
                || lower.contains("update me")
                || lower.contains("any updates")
                || lower.contains("brief me")
                || lower.contains("what's new")
                || lower.contains("whats new")
                || lower.equals("updates")
                || (lower.contains("summar") && !lower.contains("email") && !lower.contains("gmail"))) {
            String summary = AgentMemoryStore.buildActivitySummary(this, 30);
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", summary);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(summary, fromVoiceMode);
            return;
        }
        // Owner tool: "I'm back" / "free now" resets status instantly
        if (lower.matches("^(i'?m\\s+back|back\\s+(home|now|at\\s+desk)|i'?m\\s+free|free\\s+now|available\\s+now|done\\s+with\\s+.+)[.!]?$")) {
            AgentMemoryStore.setCurrentActivity(this, "available");
            etActivity.setText("available");
            refreshIntroPreview();
            AgentMemoryStore.addMemoryNote(this, text, "STATUS");
            refreshContextPill();
            String reply = "Welcome back — updated:\n• Status: available\n• Saved note: [STATUS] " + text;
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", reply);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(reply, fromVoiceMode);
            return;
        }
        // Owner tool: smart note-taker for status/activity updates
        Matcher activityUpdateMatcher = Pattern.compile(
                "^(?:i'?m|im|i\\s+am|just|currently)?\\s*(going\\s+(?:out|to)\\b.+|stepping\\s+out\\b.+|heading\\s+(?:out|to)\\b.+|in\\s+a\\s+meeting\\b.*|driving\\b.*|sleeping\\b.*|studying\\b.*|working\\s+on\\b.+|woring\\s+on\\b.+|writing\\b.+|doing\\b.+|preparing\\b.+|reading\\b.+|coding\\b.+|playing\\b.+|at\\s+(?:work|office|class|college|home|gym)\\b.*|busy\\s+(?:with|in|at)\\b.+)$",
                Pattern.CASE_INSENSITIVE
        ).matcher(text);
        if (activityUpdateMatcher.find()) {
            String newStatus = activityUpdateMatcher.group(1).trim();
            // Strip calendar command instructions so status stays clean
            newStatus = newStatus.replaceAll("(?i)\\b(create|add|make|schedule|set)\\s+(an?\\s+)?(event|reminder|calendar\\s+event)\\b.*$", "").trim();
            newStatus = newStatus.replaceAll("(?i)\\b(add|put|save)\\s+(it\\s+)?(to|on)\\s+(my\\s+)?calendar\\b.*$", "").trim();
            newStatus = newStatus.replaceAll("(?i)\\bnow\\s*$", "").trim();
            newStatus = newStatus.replaceAll("[.,;:!?-]+$", "").replaceAll("\\s{2,}", " ").trim();
            if (newStatus.isEmpty()) newStatus = activityUpdateMatcher.group(1).trim();
            AgentMemoryStore.setCurrentActivity(this, newStatus);
            etActivity.setText(newStatus);
            refreshIntroPreview();
            AgentMemoryStore.addMemoryNote(this, text, "STATUS");
            refreshContextPill();

            String calAdded = CalendarHelper.hasTimeExpression(text)
                    ? CalendarHelper.writeEventFromText(this, text)
                    : null;

            StringBuilder reply = new StringBuilder();
            reply.append("Got it — updated your status & noted it:\n");
            reply.append("• Status: ").append(newStatus).append("\n");
            reply.append("• Saved note: [STATUS] ").append(text).append("\n");
            if (calAdded != null && !calAdded.isEmpty()) {
                reply.append("• Calendar: Added ").append(calAdded).append("\n");
            }
            reply.append("• Auto-replies: Family sees this status; others only hear you're busy.");
            if (!AgentMemoryStore.isAgentEnabled(this)) {
                reply.append("\n(Busy Mode is OFF, so auto-replies stay off.)");
            }
            String finalReply = reply.toString();
            AgentMemoryStore.appendAssistantMessage(this, "user", text);
            AgentMemoryStore.appendAssistantMessage(this, "assistant", finalReply);
            refreshAssistantChat();
            scrollChatToBottom();
            speakIfNeeded(finalReply, fromVoiceMode);
            return;
        }

        AgentMemoryStore.appendAssistantMessage(this, "user", text);
        if (shouldSaveAsMemoryNote(text)) {
            AgentMemoryStore.addMemoryNote(this, text);
            refreshContextPill();
        }

        if (lower.contains("email") && (lower.contains("check") || lower.contains("summar") || lower.contains("inbox") || lower.contains("gmail"))) {
            summarizeRecentEmails(fromVoiceMode);
            return;
        }

        String calConfirmation = null;
        if (CalendarHelper.hasTimeExpression(text)) {
            calConfirmation = CalendarHelper.writeEventFromText(this, text);
        }
        final String calMsg = calConfirmation;

        isThinking = true;
        refreshAssistantChat();
        scrollChatToBottom();

        if (fromVoiceMode) {
            setVoiceUiState("Thinking...", "\"" + text + "\"", true);
        }

        executor.execute(() -> {
            String reply;
            try {
                if (AgentMemoryStore.isModelEnabled(MainActivity.this)) {
                    RustLlmRunner.Result res = RustLlmRunner.runWithMemory(
                            MainActivity.this,
                            AgentMemoryStore.getOwnerName(MainActivity.this),
                            text,
                            AgentMemoryStore.getCurrentActivity(MainActivity.this),
                            AgentMemoryStore.getMemoryNotes(MainActivity.this)
                    );
                    reply = res.reply.replace("[URGENT]", "").replace("[NORMAL]", "").trim();
                    if (reply.isEmpty()) reply = "Got it — I've saved that and will keep it in mind.";
                } else {
                    reply = "Got it — saved to your context. Turn on Smart Replies for conversational AI answers.";
                }
            } catch (Exception e) {
                reply = "Got it — saved to your context.";
            }
            if (calMsg != null && !calMsg.isEmpty()) {
                reply = reply + "\nAdded to Calendar: " + calMsg;
            }
            isThinking = false;
            AgentMemoryStore.appendAssistantMessage(MainActivity.this, "assistant", reply);
            final String finalReply = reply;
            runOnUiThread(() -> {
                refreshAssistantChat();
                scrollChatToBottom();
                speakIfNeeded(finalReply, fromVoiceMode);
            });
        });
    }

    private void speakIfNeeded(String text, boolean fromVoiceMode) {
        if (fromVoiceMode) {
            initTtsIfNeeded();
            setVoiceUiState("Speaking...", text, true);
            if (ttsReady && tts != null) {
                tts.setLanguage(RustLlmRunner.containsTelugu(text) ? new Locale("te", "IN") : Locale.US);
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_VOICE_REPLY);
            } else {
                mainHandler.postDelayed(() -> {
                    if (voiceModeActive) setVoiceUiState("Tap mic to speak", text, false);
                }, 1500);
            }
        } else if (speakRepliesEnabled) {
            initTtsIfNeeded();
            if (ttsReady && tts != null) {
                tts.setLanguage(RustLlmRunner.containsTelugu(text) ? new Locale("te", "IN") : Locale.US);
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "chat_tts");
            }
        }
    }

    private void scrollChatToBottom() {
        svChat.post(() -> svChat.fullScroll(View.FOCUS_DOWN));
    }

    private void refreshAssistantChat() {
        if (containerAssistantChat == null) return;
        containerAssistantChat.removeAllViews();
        JSONArray chat = AgentMemoryStore.getAssistantChat(this);

        if (chat.length() == 0 && !isThinking) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(64);
            empty.setLayoutParams(elp);

            View orb = new View(this);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(dp(56), dp(56));
            olp.bottomMargin = dp(16);
            orb.setLayoutParams(olp);
            orb.setBackgroundResource(R.drawable.bg_orb_glow);

            TextView title = new TextView(this);
            title.setText("What can I help with?");
            title.setTextColor(COLOR_TEXT);
            title.setTextSize(21f);
            title.setTypeface(null, Typeface.BOLD);
            title.setGravity(Gravity.CENTER);

            TextView sub = new TextView(this);
            sub.setText("Talk or type to update your status, add plans, or summarize your inbox.");
            sub.setTextColor(COLOR_MUTED);
            sub.setTextSize(13f);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(dp(24), dp(8), dp(24), dp(24));

            empty.addView(orb);
            empty.addView(title);
            empty.addView(sub);

            String[] prompts = new String[] {
                    "In a meeting until 5 PM",
                    "Summarize my recent emails",
                    "Tomorrow 3:30 PM movie",
                    "Never share OTPs"
            };
            for (String p : prompts) {
                TextView chip = new TextView(this);
                chip.setText(p);
                chip.setTextColor(COLOR_TEXT);
                chip.setTextSize(13f);
                chip.setBackgroundResource(R.drawable.bg_card);
                chip.setPadding(dp(16), dp(12), dp(16), dp(12));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                clp.bottomMargin = dp(8);
                clp.leftMargin = dp(12);
                clp.rightMargin = dp(12);
                chip.setLayoutParams(clp);
                chip.setGravity(Gravity.CENTER);
                chip.setOnClickListener(v -> sendAssistantChatMessage(p, false));
                empty.addView(chip);
            }
            containerAssistantChat.addView(empty);
            return;
        }

        int start = Math.max(0, chat.length() - 30);
        for (int i = start; i < chat.length(); i++) {
            JSONObject obj = chat.optJSONObject(i);
            if (obj == null) continue;
            boolean isUser = "user".equals(obj.optString("role", "user"));
            String text = obj.optString("text", "");
            String stamp = obj.optString("timestamp", "");

            addBubbleView(isUser, text, stamp);
        }

        if (isThinking) {
            addBubbleView(false, "Thinking...", "MV3");
        }
    }

    private void addBubbleView(boolean isUser, String text, String metaText) {
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setGravity(isUser ? Gravity.END : Gravity.START);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = dp(12);
        wrapper.setLayoutParams(wlp);

        TextView bubble = new TextView(this);
        bubble.setText(text);
        bubble.setTextSize(15f);
        bubble.setLineSpacing(dp(2), 1f);
        bubble.setTextColor(COLOR_TEXT);
        bubble.setBackgroundResource(isUser ? R.drawable.bg_bubble_user : R.drawable.bg_bubble_ai);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        int maxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.80f);
        bubble.setMaxWidth(maxW);

        TextView meta = new TextView(this);
        meta.setText(isUser ? metaText : ("MV3" + (metaText.isEmpty() || "MV3".equals(metaText) ? "" : " · " + metaText)));
        meta.setTextColor(Color.parseColor("#6E6A65"));
        meta.setTextSize(10f);
        meta.setPadding(dp(6), dp(3), dp(6), 0);

        wrapper.addView(bubble);
        wrapper.addView(meta);
        containerAssistantChat.addView(wrapper);
    }

    // ================= LIVE VOICE MODE OVERLAY =================

    private void openLiveVoiceMode() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_VOICE_MODE);
            return;
        }
        voiceModeActive = true;
        overlayVoiceMode.setVisibility(View.VISIBLE);
        startOrbPulse();
        startInlineVoiceListening();
    }

    private void closeLiveVoiceMode() {
        voiceModeActive = false;
        stopOrbPulse();
        if (tts != null) tts.stop();
        if (voiceRecognizer != null) {
            try {
                voiceRecognizer.stopListening();
                voiceRecognizer.destroy();
            } catch (Exception ignored) {}
            voiceRecognizer = null;
        }
        overlayVoiceMode.setVisibility(View.GONE);
    }

    private void setVoiceUiState(String state, String caption, boolean pulsing) {
        tvVoiceState.setText(state);
        tvVoiceCaption.setText(caption);
        if (pulsing) startOrbPulse();
        else stopOrbPulse();
    }

    private void startOrbPulse() {
        if (orbRingAnimator == null) {
            orbRingAnimator = ObjectAnimator.ofPropertyValuesHolder(
                    voiceOrbRing,
                    PropertyValuesHolder.ofFloat("scaleX", 0.92f, 1.18f),
                    PropertyValuesHolder.ofFloat("scaleY", 0.92f, 1.18f),
                    PropertyValuesHolder.ofFloat("alpha", 0.85f, 0.25f)
            );
            orbRingAnimator.setDuration(1100);
            orbRingAnimator.setRepeatCount(ValueAnimator.INFINITE);
            orbRingAnimator.setRepeatMode(ValueAnimator.REVERSE);
        }
        if (orbCoreAnimator == null) {
            orbCoreAnimator = ObjectAnimator.ofPropertyValuesHolder(
                    voiceOrbCore,
                    PropertyValuesHolder.ofFloat("scaleX", 0.96f, 1.05f),
                    PropertyValuesHolder.ofFloat("scaleY", 0.96f, 1.05f)
            );
            orbCoreAnimator.setDuration(900);
            orbCoreAnimator.setRepeatCount(ValueAnimator.INFINITE);
            orbCoreAnimator.setRepeatMode(ValueAnimator.REVERSE);
        }
        if (!orbRingAnimator.isRunning()) orbRingAnimator.start();
        if (!orbCoreAnimator.isRunning()) orbCoreAnimator.start();
    }

    private void stopOrbPulse() {
        if (orbRingAnimator != null) orbRingAnimator.cancel();
        if (orbCoreAnimator != null) orbCoreAnimator.cancel();
        voiceOrbRing.setScaleX(1f);
        voiceOrbRing.setScaleY(1f);
        voiceOrbRing.setAlpha(0.6f);
        voiceOrbCore.setScaleX(1f);
        voiceOrbCore.setScaleY(1f);
    }

    private void startInlineVoiceListening() {
        if (!voiceModeActive) return;
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setVoiceUiState("Using system mic", "Tap the mic button to speak", false);
            startVoiceDictation();
            return;
        }
        try {
            if (voiceRecognizer != null) {
                voiceRecognizer.destroy();
            }
            voiceRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            voiceRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {
                    setVoiceUiState("Listening...", "Speak naturally in English or Telugu", true);
                }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {
                    setVoiceUiState("Got it...", "Processing what you said", true);
                }
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onPartialResults(Bundle partialResults) {
                    ArrayList<String> partial = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (partial != null && !partial.isEmpty()) {
                        tvVoiceCaption.setText("\"" + partial.get(0) + "\"");
                    }
                }

                @Override
                public void onError(int error) {
                    if (voiceModeActive) {
                        setVoiceUiState("Tap mic to speak", "Didn't catch that — ready whenever you are", false);
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) {
                        String spoken = matches.get(0).trim();
                        if (!spoken.isEmpty()) {
                            sendAssistantChatMessage(spoken, true);
                        }
                    }
                }
            });

            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            intent.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"te-IN", "en-IN"});
            voiceRecognizer.startListening(intent);
        } catch (Exception e) {
            setVoiceUiState("Tap mic to speak", "Voice service unavailable right now", false);
        }
    }

    private void startVoiceDictation() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            intent.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"te-IN", "en-IN"});
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to MV3...");
            startActivityForResult(intent, REQ_VOICE_CHAT);
        } catch (Exception e) {
            Toast.makeText(this, "Voice input unavailable on this device", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VOICE_CHAT && resultCode == RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                selectTab(1);
                sendAssistantChatMessage(matches.get(0).trim(), false);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshChannelStatus();
        if (requestCode == REQ_AUDIO_VOICE_MODE && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            openLiveVoiceMode();
        }
    }

    // ================= ACTIVITY & CLEANUP HELPERS =================

    private void setActivityFilter(String filter) {
        activeFilter = filter;
        styleFilter(filterAll, "all".equals(filter));
        styleFilter(filterUrgent, "urgent".equals(filter));
        styleFilter(filterSms, "sms".equals(filter));
        styleFilter(filterCalls, "call".equals(filter));
        styleFilter(filterWa, "apps".equals(filter));
        refreshActivityFeed();
    }

    private void styleFilter(TextView tv, boolean active) {
        tv.setTextColor(active ? COLOR_YELLOW : COLOR_MUTED);
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        tv.setBackgroundResource(active ? R.drawable.bg_pill_amber : R.drawable.bg_btn_ghost);
    }

    private void refreshRecentChats() {
        JSONArray recent = AgentMemoryStore.getRecentChats(this, 4);
        renderActivityList(containerRecentChats, recent, "all",
                "No recent activity yet. Handled calls and messages will appear here.");
    }

    private void refreshActivityFeed() {
        if (containerActivityFeed == null) return;
        JSONArray all = AgentMemoryStore.getRecentChats(this, 50);
        String emptyMsg = "all".equals(activeFilter)
                ? "No calls or messages handled yet."
                : "No matching items for this filter.";
        renderActivityList(containerActivityFeed, all, activeFilter, emptyMsg);
    }

    private void renderActivityList(LinearLayout container, JSONArray items, String filter, String emptyMsg) {
        container.removeAllViews();
        int shown = 0;

        for (int i = 0; i < items.length(); i++) {
            JSONObject msg = items.optJSONObject(i);
            if (msg == null) continue;
            String sender = msg.optString("sender", "Unknown");
            String channel = msg.optString("channel", "Message");
            String dir = msg.optString("direction", "in");
            String text = msg.optString("text", "");
            String stamp = msg.optString("timestamp", "");
            String source = msg.optString("source", "");
            boolean urgent = msg.optBoolean("urgent", false);

            String chLower = channel.toLowerCase(Locale.US);
            if ("urgent".equals(filter) && !urgent) continue;
            if ("sms".equals(filter) && !chLower.contains("sms")) continue;
            if ("call".equals(filter) && !chLower.contains("call")) continue;
            if ("apps".equals(filter) && (chLower.contains("sms") || chLower.contains("call"))) continue;

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(urgent ? R.drawable.bg_card_active : R.drawable.bg_card);
            int pad = dp(14);
            card.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(10);
            card.setLayoutParams(lp);

            LinearLayout headRow = new LinearLayout(this);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView head = new TextView(this);
            head.setText(sender);
            head.setTextColor(COLOR_TEXT);
            head.setTextSize(14f);
            head.setTypeface(null, Typeface.BOLD);
            head.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView badge = new TextView(this);
            if (urgent) {
                badge.setText("Urgent");
                badge.setTextColor(COLOR_RED);
                badge.setBackgroundResource(R.drawable.bg_pill_red);
            } else {
                badge.setText(channel);
                badge.setTextColor(COLOR_YELLOW);
                badge.setBackgroundResource(R.drawable.bg_pill_amber);
            }
            badge.setTextSize(10f);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setPadding(dp(8), dp(2), dp(8), dp(2));

            headRow.addView(head);
            headRow.addView(badge);

            TextView body = new TextView(this);
            body.setText(text);
            body.setTextColor(COLOR_TEXT);
            body.setTextSize(13f);
            body.setLineSpacing(dp(2), 1f);
            body.setPadding(0, dp(6), 0, 0);

            TextView meta = new TextView(this);
            String dirLabel = "out".equals(dir) ? "Replied" : "Received";
            String srcLabel = ("out".equals(dir) && !source.isEmpty()) ? (" · " + source) : "";
            meta.setText(dirLabel + srcLabel + " · " + channel + (stamp.isEmpty() ? "" : " · " + stamp));
            meta.setTextColor(COLOR_MUTED);
            meta.setTextSize(11f);
            meta.setPadding(0, dp(6), 0, 0);

            card.addView(headRow);
            card.addView(body);
            card.addView(meta);
            container.addView(card);
            shown++;
        }

        if (shown == 0) {
            TextView empty = new TextView(this);
            empty.setText(emptyMsg);
            empty.setTextColor(COLOR_MUTED);
            empty.setTextSize(13f);
            empty.setBackgroundResource(R.drawable.bg_card);
            int pad = dp(16);
            empty.setPadding(pad, pad, pad, pad);
            container.addView(empty);
        }
    }

    private void openGoogleCalendarForNote(String noteText) {
        try {
            Calendar cal = Calendar.getInstance();
            String lower = noteText.toLowerCase(Locale.US);
            if (lower.contains("tomorrow")) cal.add(Calendar.DAY_OF_YEAR, 1);
            Matcher m = Pattern.compile("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)", Pattern.CASE_INSENSITIVE).matcher(noteText);
            if (m.find()) {
                int hour = Integer.parseInt(m.group(1));
                int minute = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
                String ampm = m.group(3).toLowerCase(Locale.US);
                if (ampm.equals("pm") && hour < 12) hour += 12;
                if (ampm.equals("am") && hour == 12) hour = 0;
                cal.set(Calendar.HOUR_OF_DAY, hour);
                cal.set(Calendar.MINUTE, minute);
                cal.set(Calendar.SECOND, 0);
            }
            long startMs = cal.getTimeInMillis();
            String title = noteText.length() > 40 ? (noteText.substring(0, 37) + "...") : noteText;
            Intent intent = new Intent(Intent.ACTION_INSERT)
                    .setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, title)
                    .putExtra(CalendarContract.Events.DESCRIPTION, noteText)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 60L * 60L * 1000L);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open Calendar", Toast.LENGTH_SHORT).show();
        }
    }

    private void showSmartCleanupDialog() {
        AgentMemoryStore.CleanupReport report = AgentMemoryStore.scanForCleanup(this);
        if (!report.hasSuggestions()) {
            new AlertDialog.Builder(this)
                    .setTitle("Up to date")
                    .setMessage(report.summary)
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Clean up old items?")
                .setMessage("Safety rules are always preserved:\n\n" + report.summary)
                .setPositiveButton("Clean Up", (d, w) -> {
                    AgentMemoryStore.applyApprovedCleanup(this);
                    refreshContextPill();
                    refreshRecentChats();
                    refreshActivityFeed();
                    Toast.makeText(this, "Old items removed", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Keep All", null)
                .show();
    }

    private void openNotificationAccess() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Exception e) {
            Toast.makeText(this, "Could not open Notification Access", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean shouldSaveAsMemoryNote(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.length() < 6 || t.endsWith("?")) return false;
        String lower = t.toLowerCase(Locale.US);
        if (lower.matches("^(what|where|when|who|whom|whose|why|how|which|can|could|would|should|is|are|was|were|do|does|did|tell|show|give|check|search|find|update|brief|summarize|summary|remove|delete|capital)\\b.*")) {
            return false;
        }
        return true;
    }

    private void refreshContactSwitches() {
        LinearLayout container = findViewById(R.id.containerContactSwitches);
        if (container == null) return;
        container.removeAllViews();
        java.util.List<String> contacts = AgentMemoryStore.getCustomTestContacts(this);
        if (contacts.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No contacts added yet. Add a name or number above to enable Draft or Send.");
            empty.setTextColor(COLOR_MUTED);
            empty.setTextSize(11f);
            empty.setPadding(0, dp(4), 0, dp(4));
            container.addView(empty);
            return;
        }
        for (String name : contacts) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));

            TextView label = new TextView(this);
            label.setText(name);
            label.setTextColor(COLOR_TEXT);
            label.setTextSize(13f);
            label.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView draftLbl = new TextView(this);
            draftLbl.setText("Draft ");
            draftLbl.setTextColor(COLOR_MUTED);
            draftLbl.setTextSize(11f);
            Switch swDraft = new Switch(this);
            swDraft.setChecked(AgentMemoryStore.isContactDraftOnly(this, name));
            swDraft.setOnCheckedChangeListener((btn, checked) -> {
                AgentMemoryStore.setContactDraftOnly(this, name, checked);
                Toast.makeText(this, name + (checked ? " drafts-only ON" : " drafts-only OFF"), Toast.LENGTH_SHORT).show();
            });

            TextView liveLbl = new TextView(this);
            liveLbl.setText(" Send ");
            liveLbl.setTextColor(COLOR_MUTED);
            liveLbl.setTextSize(11f);
            Switch sw = new Switch(this);
            sw.setChecked(AgentMemoryStore.isContactAutoReplyEnabled(this, name));
            sw.setOnCheckedChangeListener((btn, checked) -> {
                AgentMemoryStore.setContactAutoReplyEnabled(this, name, checked);
                Toast.makeText(this, name + (checked ? " auto-reply ON" : " auto-reply OFF"), Toast.LENGTH_SHORT).show();
            });
            row.addView(label);
            row.addView(draftLbl);
            row.addView(swDraft);
            row.addView(liveLbl);
            row.addView(sw);
            container.addView(row);
        }
    }

    private void confirmAndSendOwnerSms(String targetName, String number, String body) {
        new AlertDialog.Builder(this)
                .setTitle("Send SMS to " + targetName + "?")
                .setMessage("To: " + number + "\n\n" + body)
                .setPositiveButton("Send", (d, w) -> {
                    try {
                        android.telephony.SmsManager sms = android.telephony.SmsManager.getDefault();
                        sms.sendMultipartTextMessage(number, null, sms.divideMessage(body), null, null);
                        SendGate.pauseChatForOwner(this, targetName);
                        AgentMemoryStore.appendChatMessage(this, "SMS", targetName, "out", body, false, "owner");
                        AgentMemoryStore.appendAssistantMessage(this, "assistant", "SMS sent to " + targetName + ".");
                        refreshAssistantChat();
                        scrollChatToBottom();
                        Toast.makeText(this, "SMS sent", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(this, "Failed to send SMS: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    AgentMemoryStore.appendAssistantMessage(this, "assistant", "SMS cancelled.");
                    refreshAssistantChat();
                    scrollChatToBottom();
                })
                .show();
    }

    private void requestRuntimePermissions() {
        String[] wanted = new String[] {
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.SEND_SMS,
                Manifest.permission.RECEIVE_SMS,
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.RECORD_AUDIO
        };
        List<String> missing = new ArrayList<>();
        for (String p : wanted) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                missing.add(p);
            }
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true;
        }
    }

    @Override
    protected void onDestroy() {
        closeLiveVoiceMode();
        CallLogBus.clearListener();
        executor.shutdownNow();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }
}
