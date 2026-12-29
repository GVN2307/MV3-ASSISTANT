# MV3 — Personal On-Device AI Assistant (Architecture & Explanation)

## 1. What MV3 Actually Is (Goal & Core Constraints)
**MV3** is a **private, ₹0/month personal AI assistant for Android** that handles your everyday communication and schedule while keeping your data completely on your device:

1. **Missed-Call Follow-Up (No Live Call Answering):** When **Busy Mode** is ON and you miss a call, MV3 automatically sends a polite intro SMS introducing itself (*"Hey, I'm MV3, Veera's assistant..."*), checks your Contacts for the caller's name, and asks unknown callers for their **name and purpose**.
2. **Smart Auto-Replies (SMS & WhatsApp DMs):** Replies naturally in **English and Tenglish** using a **fine-tuned on-device Gemma 3 1B model** (`Q4_K_M` GGUF) — with a **5-message sliding memory** only for ongoing conversations (one-off callers get no extra context noise).
3. **Privacy & Safety First:** Never reveals what you are actually doing (e.g., studying, sleeping, gym) — only says you are *"busy with something right now."* Deterministic guardrails **always** refuse OTP/KYC/bank scams and **always** flag real emergencies as `URGENT`.
4. **Personal Assistant Chat & Live Voice Mode:** A full-screen ChatGPT/Gemini-style **Assistant** tab with a pulsing live voice overlay (`SpeechRecognizer` + `TextToSpeech`), **Gmail notification previews**, **Google Calendar** reading/event creation, instant **`"What did I do today?"`**, and **`"Summarize everything meantime"`** (categorized with `URGENT` on top).
5. **₹0 / Month & Unrooted:** Zero paid APIs, zero cloud servers, zero root required.

---

## 2. Why MV3 Focuses on Messaging & Assistant Workflows (Not Live Call Audio)
- Across **Android 8 through Android 16**, Google blocks third-party unrooted apps from injecting audio into cellular calls (`VOICE_CALL` uplink) or bypassing hardware Acoustic Echo Cancellation (AEC).
- Shifting from live call-answering telephony to **missed-call → SMS + WhatsApp + Gmail + voice/chat personal assistant** gives a reliable, real-world product that works cleanly on **any unrooted Android phone**.

---

## 3. How the App Is Structured (`MV3 v2.0.0`)

```mermaid
flowchart TD
    A["Missed Call"] --> B{"Busy Mode ON?"}
    B -- "No" --> Z["Stay Silent"]
    B -- "Yes" --> C{"Saved Contact?"}
    C -- "Yes" --> D["Auto-SMS:<br/>Hey Name, I'm MV3...<br/>share purpose"]
    C -- "No" --> E["Auto-SMS:<br/>Hey, I'm MV3...<br/>share name & purpose"]

    D --> F["Caller Replies<br/>(SMS / WhatsApp DM)"]
    E --> F
    F --> G{"OTP / KYC / Scam?"}
    G -- "Yes" --> H["Instant Safe Refusal<br/>(Never shares OTP)"]
    G -- "No" --> I["On-Device Rust LLM<br/>(Gemma 3 1B + last 5 msgs)"]
    I --> J["Send Reply & Log to Activity"]
    J --> K{"Emergency / VIP?"}
    K -- "Yes" --> L["High-Priority Alert<br/>(Phone + Telegram)"]
    K -- "No" --> M["Included in Assistant Summary"]
```

### App Tabs
- **Home:** `Active`/`Standby` status, **Busy Mode** & **Smart Replies** toggles, current private status editor, **Talk to MV3** quick voice launcher, tappable **Calls & SMS** / **WhatsApp & Gmail** channel cards, and recent activity preview.
- **Assistant:** Full-screen chat stream with starter prompts, floating pill composer (`+`, multi-line input, inline dictation mic, morphing Live Voice Mode / Send button), **`Context · N`** saved notes dialog, speaker toggle, and pulsing **MV3 Voice** overlay.
- **Activity:** Full chronological feed of handled calls, SMS, and WhatsApp messages with filters (`All`, `Urgent`, `SMS`, `Calls`, `Apps`).
- **Settings:** Optional **Telegram** urgent alert forwarding, **Permissions & access**, **On-device AI** memory status, and privacy info.

---

## 4. On-Device AI Engine (Rust + `llama.cpp` `mmap`)
- **Zero Idle AI RAM:** The native Rust binary (`libcallingagent_llm.so`) is **not** kept running in the background. It loads only when generating a reply and unloads immediately afterwards (`0 MB` LLM RAM when idle).
- **Why Rust + `llama.cpp` (`mmap`):** Our earlier `candle` prototype hit ~3.5 GB RAM because it expanded tensors into F32 on heap. Switching to `llama.cpp` with `use_mmap = true` and `n_ctx = 512` keeps memory-mapped quantized weights lightweight and predictable.
- **Model:** Fine-tuned **`gemma-3-1b-it.Q4_K_M.gguf`** (`~769 MB`, English + Tenglish).
- **Deterministic Safety Layer (`RustLlmRunner.java`):** Runs **before** and **after** the 1B model to guarantee OTP/KYC/scam refusals and emergency keyword escalation (`hospital`, `accident`, `gas leak`, `urgent`, `ambulance`, etc.).

---

## 5. Channel Capabilities & Honest Limits
- **Calls (Missed Calls):** Detects unanswered incoming calls via `MissedCallReceiver`, resolves saved contact names (`READ_CONTACTS`), logs to **Activity**, and sends the privacy-safe **MV3** intro SMS.
- **SMS:** Replies automatically inside active missed-call threads (ignores random OTP/promo texts).
- **WhatsApp / WhatsApp Business:** Replies directly to DM notifications using `NotificationListenerService` + `RemoteInput` (skips group chats, deduplicates repeats). Requires **Notification Access**.
- **Gmail:** Captures **new incoming Gmail notifications** (sender, subject, preview snippet) for *"Summarize my recent emails."* Does **not** read old mail, full email bodies, or attachments (no cloud OAuth).
- **Calendar:** Reads upcoming 48h events and adds timed tasks mentioned in chat for instant *"What did I do today?"* responses.

---

## 6. Fine-Tuning Pipeline (Google Colab T4 GPU — ₹0)
Training runs offline on a free **Google Colab T4 GPU** using **QLoRA** (`load_in_4bit=True`, `r=16`, `max_seq_length=512`), then exports a quantized `Q4_K_M` `.gguf` pushed to the phone:
- [dataset_telugu_english.jsonl](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/training/dataset_telugu_english.jsonl) — 60 real-life **English + Tenglish** text examples (`23 URGENT`, `37 NORMAL`, privacy-safe, 4–5 turn ongoing threads).
- [colab_finetune_gemma3_1b.py](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/training/colab_finetune_gemma3_1b.py) — Text-only Gemma 3 1B QLoRA training script matching `rust-llm/src/main.rs` 1:1.
- [FINETUNING_GUIDE.md](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/training/FINETUNING_GUIDE.md) — Beginner guide covering hardware/RAM/VRAM requirements for `270M` to `8B` models.

---

## 7. Key Project Files
- **Android App:** [MainActivity.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/MainActivity.java), [AgentMemoryStore.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/AgentMemoryStore.java), [RustLlmRunner.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/RustLlmRunner.java), [MissedCallReceiver.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/MissedCallReceiver.java), [SmsReplyService.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/SmsReplyService.java), [WhatsAppAutoReplyService.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/WhatsAppAutoReplyService.java), [CalendarHelper.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/CalendarHelper.java), [AlertNotifier.java](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/android-app/src/com/veera/mv3/AlertNotifier.java)
- **Rust Inference Engine:** [rust-llm/src/main.rs](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/rust-llm/src/main.rs), [rust-llm/Cargo.toml](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/rust-llm/Cargo.toml)
- **GSD Planning Docs:** [PROJECT.md](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/.planning/PROJECT.md), [REQUIREMENTS.md](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/.planning/REQUIREMENTS.md), [ROADMAP.md](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/.planning/ROADMAP.md), [STATE.md](file:///c:/Users/veera/Desktop/Codes%20for%20fun/Callingagent/.planning/STATE.md)
