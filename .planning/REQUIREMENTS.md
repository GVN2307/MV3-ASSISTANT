# Requirements — MV3 (Locked v2.0.0)

> **Status:** Locked by user on 2026-12-27.
> **Scope:** Single unrooted Android phone personal virtual manager (**MV3**) powered by an on-device **Gemma 3 1B (`Q4_K_M`)** model.

---

## 1. Core Constraints (Locked)
- **CON-01 (Zero Cost):** ₹0/month — no paid cloud APIs, telephony services, DID numbers, or hosting.
- **CON-02 (Privacy & Local-First):** 100% on-device inference and storage. No messages or notes are sent to OpenAI, Gemini, or any external LLM API (only optional Telegram Bot alerts configured by the user).
- **CON-03 (Unrooted Single Device):** Runs on a single unrooted Android phone without `VOICE_CALL` audio injection or carrier call forwarding to a second phone.
- **CON-04 (Zero Idle AI RAM):** On-demand Rust + `llama.cpp` (`mmap`, `n_ctx = 512`) binary launches only for inference and exits immediately after (`0 MB` idle LLM RAM).
- **CON-05 (Fixed Model):** **`Gemma 3 1B` (`Q4_K_M`, ~769 MB)** is fixed for local chatting, screening, and auto-replies.
- **CON-06 (Languages):** Natural **English + Telugu/Tenglish**.
- **CON-07 (Offline Fine-Tuning):** QLoRA fine-tuning runs off-device (PC / free Google Colab T4 GPU), exporting a quantized `.gguf` to the phone.

---

## 2. Functional Requirements (Locked)

### A. Virtual Manager & Missed-Call Auto-Reply
- **REQ-01 (Missed-Call Trigger):** When **Busy Mode** is ON and a call is missed/rejected (e.g., phone on vibration/silent), automatically send a polite intro & greeting SMS introducing **MV3** and asking the purpose.
- **REQ-02 (Known Contact vs. Unknown Caller):**
  - **Saved contact:** Conversational, friendly tone in natural English/Tenglish matching the sender.
  - **Unknown caller:** Polite prompt asking for both **name and purpose**.
- **REQ-03 (Multi-Turn Calendar-Aware Screening):**
  - Maintain conversational state across follow-up replies (e.g., casual check-in *"thinnava"* → *"thinnadu ippudu vere work chesuntunnadu"*; question about tomorrow's college → *"I'll ask him and get a reply as soon as possible"*; plan/movie invite → ask for missing **time & date**, check the phone's **Calendar**, inform caller if busy and promise to ask the user).
  - Return the thread cleanly to **standby** once the caller acknowledges/wraps up (e.g., *"okay"*).
- **REQ-04 (Privacy & Safety Guardrails):**
  - Never disclose the user's actual private activity (studying, sleeping, gym, etc.) — only state that the user is busy with work/something right now.
  - Deterministic pre/post-LLM rules: always refuse OTP/KYC/bank scams and never leak passwords or private notes; always flag real emergencies (`hospital`, `accident`, `gas leak`, `urgent`, `ambulance`, etc.) as `URGENT`.

### B. In-App Conversational Chat Module
- **REQ-05 (Personal Assistant Chat):** Full-screen chat interface powered by the on-device `Gemma 3 1B` model supporting:
  - **Updates summary:** *"What are all updates while I was gone?"* (missed calls, SMS, WhatsApp, Gmail — `URGENT` on top).
  - **Calendar Read:** *"What is my schedule for tomorrow?"*
  - **Calendar Create:** *"Add an event of birthday to calendar on Oct 2."*
  - **Calendar Delete / Update:** *"Delete my plan for today and mark holiday."*
  - **Location Query:** *"Where am I?"* (requires Android location permission).
  - **General Chat:** Basic conversational abilities of the local 1B model.
- **REQ-06 (Voice Mode):** Built-in live voice overlay (`SpeechRecognizer` + `TextToSpeech` loop) alongside text chat.

### C. Notification History JSON Tracker & Anti-Spam
- **REQ-07 (Structured JSON Notification Store):**
  - Track incoming notifications (e.g., WhatsApp, SMS, Gmail) in a persistent on-device **JSON file** that grows as notifications arrive.
  - Maintain distinct fields per record/entry: `app` (source app), `sender`, `message` (context/content), timestamp, and intro-sent / read-state tracking so diffs between new and already-processed notifications are preserved.
- **REQ-08 (No Duplicate Intro Spam):** Before sending an introductory message on any channel (SMS/WhatsApp), check the JSON history — if an intro was already sent to that sender, **do not send it again**.
- **REQ-09 (Context-Aware Replies):** When generating a reply to a sender, read that sender's entries/context from the JSON store so responses stay consistent with prior messages.
- **REQ-10 (One-Tap Clear):** Provide an in-app **Clear** action that immediately wipes/resets the notification history JSON file.

### D. Live RAM Usage Display
- **REQ-11 (Live Device RAM Monitor):**
  - Read live RAM usage from the Android device configuration (`ActivityManager.MemoryInfo` / `/proc/meminfo` / app PSS).
  - Refresh every **1 second** **only while the app is open** in the foreground (pause updates when backgrounded).

### E. Urgent Alerts & DND Override
- **REQ-12 (Telegram Bot Urgent Alerts):**
  - Allow the user to configure **Telegram Bot Token** and **Telegram Chat ID** in **Settings** (never hardcoded).
  - Push urgent alerts through the Telegram Bot as urgent messages arrive (delivered promptly / periodically on incoming urgent events).
- **REQ-13 (Do Not Disturb Override for Family Emergencies):**
  - Support a **Family / VIP contacts** list in the app.
  - If the phone is in **Do Not Disturb (DND)** mode and a **family member** sends an **urgent** message, override DND and play an audible alert sound (using Android `NotificationManager` / Do Not Disturb Access policy permission + high-priority bypass-DND notification channel).

### F. Gaming Mode (Full Off Switch)
- **REQ-14 (Gaming Mode — Everything Off):**
  - When **Gaming Mode** is active, **everything** in MV3 must stay completely OFF with zero background activity: no missed-call intro SMS, no SMS/WhatsApp auto-replies, no `Gemma 3 1B` inference, no notification JSON tracking/processing, no live RAM polling, and no urgent alert processing (nothing running at all).
  - **Auto-detect:** Automatically detect when a game app is open in the foreground (via `UsageStatsManager` / `PACKAGE_USAGE_STATS`, checking Android's `CATEGORY_GAME` apps + optional user-selected game list).

---

## 3. Explicitly Out of Scope (Removed Legacy Items)
- ~~Two-phone architecture (Device A → Carrier Conditional Call Forwarding → Device B / Samsung Galaxy J2 Core, Android 8.1, 1 GB RAM).~~
- ~~`Gemma 3 270M` Q4_K_M / ≤ 230 MB RSS target.~~
- ~~Live cellular voice call answering (`InCallService` 30-second auto-answer, streaming STT/TTS, root `tinyalsa` / 3.5mm TRRS loopback audio routing).~~
- ~~Legacy cross-compilation targets (`i686-linux-android` API 27 emulator and `armv7-linux-androideabi` J2 Core).~~

---

## 4. Required Android Permissions
- Calls & Contacts: `READ_PHONE_STATE`, `READ_CALL_LOG`, `READ_CONTACTS`
- Messaging: `SEND_SMS`, `RECEIVE_SMS`
- Notifications & DND: Notification Listener Access (`NotificationListenerService`), `ACCESS_NOTIFICATION_POLICY` (DND Override)
- Calendar: `READ_CALENDAR`, `WRITE_CALENDAR`
- Location (for *"Where am I?"*): `ACCESS_COARSE_LOCATION` / `ACCESS_FINE_LOCATION`
- Gaming Auto-Detect: `PACKAGE_USAGE_STATS` (Usage Access)
- Voice Mode: `RECORD_AUDIO`
- Alerts: `POST_NOTIFICATIONS`, `INTERNET` (solely for optional user-configured Telegram Bot webhook/API)
