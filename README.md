# MV3 Assistant

A **₹0/month, 100% on-device personal virtual manager for unrooted Android** powered by a Rust + `llama.cpp` inference engine and a fine-tuned **`Gemma 3 1B` (`Q4_K_M`)** model.

MV3 handles missed calls, auto-replies in natural **English & Telugu/Tenglish**, checks your Calendar, summarizes missed updates across SMS/WhatsApp/Gmail, forwards urgent alerts to **Telegram**, overrides **Do Not Disturb** for urgent family messages, and automatically pauses itself during **Gaming Mode**.

---

## Key Features

- **Missed-Call Virtual Manager (`REQ-01`–`REQ-03`):** When Busy Mode is ON and a call is missed, MV3 sends a polite intro SMS (asking unknown callers for their name & purpose; friendly conversational tone for saved contacts) and checks your Calendar for future plans (e.g., `tomorrow`, `repu`, `ellundi`, `Oct 2`).
- **On-Device RAG → `Gemma 3 1B` (`CON-04`, `CON-05`):**
  - Native Rust + `llama.cpp` (`mmap`, `n_ctx = 512`) binary launches **only** when generating a reply and exits immediately (`0 MB` idle LLM RAM).
  - Pulls relevant lines from `mv3_notification_history.json`, ongoing thread context, and Calendar availability before prompting `Gemma 3 1B`.
- **In-App Assistant Chat & Voice Mode (`REQ-05`–`REQ-06`):**
  - Ask `"where am i"`, `"did i get any message from <name>"`, `"what is my schedule for tomorrow"`, `"add an event of birthday to calendar on oct 2"`, `"delete my plan for today and mark holiday"`, or summarize recent Gmail notifications.
  - Built-in live voice overlay (`SpeechRecognizer` + `TextToSpeech`).
- **Notification History JSON & Anti-Spam (`REQ-07`–`REQ-10`):**
  - Persistent `mv3_notification_history.json` tracks `app`, `sender`, `message`, timestamp, and `intros_sent` so MV3 never spams duplicate intros.
  - One-tap **Clear** in **Activity** wipes both the activity feed and notification JSON.
- **Live 1-Second RAM Monitor (`REQ-11`):** Refreshes available/total RAM every second while the app is open (pauses in background and during Gaming Mode).
- **Deterministic Privacy & Safety Guardrails (`REQ-04`):**
  - Never reveals your real private activity to non-family callers (`Busy`/`Free` only for Calendar checks).
  - Hard pre/post-LLM rules refuse OTP/KYC/bank scams and flag emergencies (`hospital`, `accident`, `gas leak`, `urgent`, `ambulance`).
- **Telegram Urgent Alerts (`REQ-12`):** User-configured Bot Token (encrypted with Android Keystore `AES/GCM`) + Chat ID.
- **Family DND Override (`REQ-13`):** Designated Family/VIP contacts bypass Do Not Disturb with an alarm sound on urgent messages.
- **Gaming Mode Auto-Detect (`REQ-14`):** Automatically detects foreground games via `UsageStatsManager` (`CATEGORY_GAME` / `FLAG_IS_GAME`) and keeps MV3 completely idle.

---

## Architecture

```mermaid
flowchart TD
    Call["Missed Call"] --> Gate{"Gaming Mode / Busy Mode / Anti-Spam"}
    SMS["SMS / WhatsApp DM / Gmail"] --> Gate
    Gate -- "Blocked" --> Idle["Stay Silent"]
    Gate -- "Allowed" --> Safe{"OTP / Scam / Emergency?"}
    Safe -- "OTP / Scam" --> Refuse["Instant Safe Refusal"]
    Safe -- "Emergency" --> Alert["High-Priority Alert (Family DND Override + Telegram)"]
    Safe -- "Normal / Inquiry" --> RAG["Local RAG Context (JSON History + Thread + Calendar)"]
    RAG --> LLM["Rust + llama.cpp (Gemma 3 1B Q4_K_M, mmap)"]
    LLM --> Post["SafetyGuard Output Check"]
    Post --> Reply["Send Reply & Exit (0 MB Idle LLM RAM)"]
```

---

## Project Structure

```text
├── android-app/                  # Android app (Java, minSdk 27, built with aapt2/javac/d8)
│   ├── src/com/veera/mv3/        # MainActivity, RustLlmRunner, AgentMemoryStore,
│   │                             # CalendarHelper, ConversationEngine, GamingModeHelper,
│   │                             # AlertNotifier, SafetyGuard, WhatsAppAutoReplyService
│   ├── res/                      # Layouts, drawables, custom MV3 launcher icons
│   ├── AndroidManifest.xml
│   └── build.ps1                 # PowerShell build script (compiles, dexes, packages, signs)
├── rust-llm/                     # On-demand Rust + llama.cpp C++ bridge (libcallingagent_llm.so)
├── training/                     # Dataset cleaning & Google Colab 2-stage QLoRA scripts
│   ├── prepare_telugu_dataset.py # Cleans WhatsApp/raw text (+ optional AI4Bharat IndicLID)
│   └── colab_finetune_gemma3_1b.py # Stage 1 CPT (Tenglish) -> Stage 2 SFT -> Q4_K_M GGUF
├── .planning/                    # Locked requirements (REQUIREMENTS.md), roadmap, state
├── ARCHITECTURE.md               # Plain-language architecture overview
└── EXPLANATION.md                # Product & engineering walkthrough
```

---

## Quick Start

### 1. Build the Android APK
Prerequisites: Android SDK (`build-tools 35.0.0`, `platforms/android-33`), NDK `27.1.12297006`, JDK, and cross-compiled `rust-llm` binaries.

```powershell
powershell -ExecutionPolicy Bypass -File "android-app\build.ps1"
```

Outputs `android-app\build\mv3-debug.apk`. *(Release signing uses your own `mv3-release.keystore` and `keystore.properties`, both excluded by `.gitignore`.)*

### 2. Push the On-Device `Gemma 3 1B` Model
```powershell
adb push "path\to\gemma3-1b.gguf" "/sdcard/Android/data/com.veera.mv3/files/gemma3-1b.gguf"
```
*(`/sdcard/` is Android's internal emulated storage—no physical SD card required.)*

### 3. Configure Permissions & Alerts
After installing **MV3**:
- Grant standard runtime permissions (Calls, Contacts, SMS, Calendar, Location, Mic, Notifications).
- Enable **Notification Access** for **MV3** (WhatsApp/Gmail listener).
- In **Settings → Urgent alerts**: add your own **Telegram Bot Token** and **Chat ID** (stored encrypted via Android Keystore).
- In **Settings → Family DND override & Gaming Mode**: add comma-separated family names/numbers, then enable **DND access** and **Gaming detect (Usage Access)**.

---

## Fine-Tuning (Free Google Colab T4 GPU)

To personalize Tenglish fluency and tone with a 2-stage QLoRA pipeline:

1. *(Optional)* Clean your own WhatsApp export or scraped text:
   ```powershell
   python training/prepare_telugu_dataset.py --input "path\to\chat.txt" --mode whatsapp --owner "YourName"
   ```
2. Upload these 3 files to a free **Google Colab T4** runtime:
   - `training/colab_finetune_gemma3_1b.py`
   - `training/tenglish_cpt_clean.txt`
   - `training/dataset_telugu_english.jsonl`
3. Run:
   ```python
   !pip install -q unsloth transformers datasets trl accelerate peft
   !python colab_finetune_gemma3_1b.py
   ```
4. Download the exported `*Q4_K_M.gguf` and push it to `/sdcard/Android/data/com.veera.mv3/files/gemma3-1b.gguf`.

---

## Privacy & Security
- **100% local inference & storage:** No messages, contacts, or notes are sent to external LLM APIs.
- **No hardcoded secrets:** Keystores, `keystore.properties`, backups, `.gguf` models, `.env` files, and build artifacts are excluded via [.gitignore](.gitignore).
- **Telegram tokens** are entered directly inside the app and encrypted with Android Keystore (`AES/GCM`).
