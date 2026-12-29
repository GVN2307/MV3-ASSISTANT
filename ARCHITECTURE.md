# CallingAgent — Architecture Guide (Plain & Simple)

> **What is this app in one sentence?**
> When you are busy and miss a phone call, this app **texts the caller for you** on SMS and **answers their follow-up messages** on SMS or WhatsApp using the plans/facts you told it beforehand — **all privately on your own phone, at ₹0/month.**

---

## 1. The Big Picture (Think of It Like a Personal Secretary)

Imagine you hand a notebook to a trusted assistant before going into a meeting:
1. You write on the cover: **"I'm in a meeting until 5 PM."** (Your **Current Activity**)
2. Inside the notebook, you write notes: **"Tomorrow at 3:30 PM I'm free for the movie and planning to go too."** (Your **Memory**)
3. When someone calls and you don't pick up, the assistant immediately sends them a polite text:
   > *"Hey, you called Veera. He is currently in a meeting until 5 PM. You can reply here with the purpose and I'll pass it along!"*
4. When that person replies *"When is he free for the movie?"*, the assistant **opens your notebook**, finds your 3:30 PM movie note, and replies naturally on your behalf:
   > *"He mentioned he's free tomorrow at 3:30 PM and he's planning to go too!"*
5. If they ask something **not** in your notebook (or something private), the assistant doesn't guess — it says *"I'm not sure, I'll let him know"* and notifies you.
6. If the message sounds **urgent** (like *"hospital"* or *"emergency"*), it immediately pings you with a high-priority alert.

---

## 2. How Every Piece Fits Together

```mermaid
flowchart TD
    You["You (Briefing Chat)"] -->|"Set status & save notes"| Memory["Memory Notebook (On-Phone Storage)"]
    You -->|"Flip ON/OFF switches"| Switches["Busy Mode & Local AI Switches"]

    Call["Missed / Rejected Call"] -->|"Android PHONE_STATE"| Missed["MissedCallReceiver"]
    Missed -->|"Checks Busy Mode & 10-min cooldown"| IntroSMS["Sends Custom Intro SMS"]
    IntroSMS -->|"Saves number for 6 hrs"| Thread["Active Thread List"]

    SmsIn["Caller Replies via SMS"] --> SmsRx["SmsReplyReceiver"]
    Thread -->|"Is this an active caller?"| SmsRx
    WaIn["Incoming WhatsApp Message"] --> WaSvc["WhatsAppAutoReplyService (NotificationListener)"]

    SmsRx --> Brain{"Local AI Switch ON?"}
    WaSvc --> Brain

    Brain -->|"OFF (0 MB LLM RAM)"| Fallback["Simple Safe Fallback Reply"]
    Brain -->|"ON (Spawns one-shot process)"| LLM["Local Rust + llama.cpp Engine (GGUF)"]

    Memory -->|"Only relevant notes"| LLM
    LLM -->|"Reply + [URGENT]/[NORMAL] tag"| Sender["Send Reply (SMS or WA RemoteInput)"]
    LLM -->|"Exits immediately -> 0 MB RAM!"| Done["RAM Freed Back to Android"]

    Sender -->|"If urgent keyword or [URGENT]"| Alert["High-Priority Alert (+ Optional Telegram)"]
```

---

## 3. Pin-to-Pin Breakdown of Every File in `android-app`

| File | Role (Non-Techie Explanation) |
|---|---|
| `MainActivity.java` & `activity_main.xml` | The control screen: Busy Mode ON/OFF switch, Local AI ON/OFF switch, WhatsApp access button, activity status box, memory chat box, reply tester, and live log. |
| `AgentMemoryStore.java` | The **notebook**. Saves your current status, up to 20 timestamped notes, which switches are ON/OFF, and which callers recently received a missed-call SMS (so we ignore random OTPs and promo texts). |
| `MissedCallReceiver.java` | The **doorbell watcher**. Notices when a phone call rings and ends without being answered, waits for no duplicates (10-minute cooldown), and sends your custom intro SMS. |
| `SmsReplyReceiver.java` | The **SMS desk**. When someone you recently missed a call from texts back, it reads your notebook, asks the local AI (if turned ON) to write a reply, sends the SMS back, and checks for emergencies. |
| `WhatsAppAutoReplyService.java` | The **WhatsApp desk**. Uses Android's official **Notification Reply** feature (no WhatsApp Business API needed, no hacking) to read an incoming WhatsApp notification and reply straight back in the notification bar. |
| `RustLlmRunner.java` | The **bridge to the AI brain**. Launches the tiny Rust AI program *only when a message arrives*, hands it your notebook + the message, gets the reply back, and watches it close immediately so your RAM returns to **0 MB**. |
| `AlertNotifier.java` | The **alarm bell**. Fires a loud/high-priority notification on your phone (and optional Telegram message) when a message looks urgent. |
| `CallLogBus.java` | The **activity diary** shown at the bottom of the app so you can see exactly what happened in real time. |

---

## 4. Why SMS + WhatsApp "Hybrid Mode" Instead of WhatsApp-Only?

- **Sending the FIRST message automatically:**
  - **SMS:** Android lets a personal app send an SMS completely silently and automatically in the background (**₹0**, no server).
  - **Personal WhatsApp:** WhatsApp has **no official button/API** for apps to silently start a brand-new message to a stranger without you tapping "Send". (Only WhatsApp Business Cloud API can do that, and it requires Meta verification + paid templates + a server.)
- **Replying to a message someone ALREADY sent you:**
  - **Both SMS and WhatsApp work automatically!** On WhatsApp, Android's `NotificationListenerService` uses the exact same mechanism as tapping "Reply" on a notification banner.

---

## 5. How RAM & "Lazy Loading" Work (Plain English)

Think of an AI model file (`.gguf`) like a **thick cookbook** stored on your phone's storage (disk), and **RAM** like your **kitchen counter**:

- **Without lazy loading (`read everything into RAM`):** You photocopy every single page of the cookbook and spread it all over your kitchen counter at once. Your counter overflows and the app crashes.
- **With `mmap` (what our Rust + `llama.cpp` engine ALREADY uses):** You leave the cookbook **on the bookshelf (storage)** and only open the page you are reading right now. Android automatically handles bringing pages into memory only when needed.
- **The honest catch:** To cook a single sentence (generate a reply), the AI still has to flip through *every chapter* (every layer of the neural network). So during the 2–5 seconds it's writing a reply, your phone's active RAM temporarily climbs close to the quantized model's size:
  - **Gemma 3 270M (`Q4_K_M`):** ~240 MB on disk → ~300–450 MB peak RAM during reply
  - **1B model (`Q4_K_M`):** ~750 MB on disk → ~0.9–1.3 GB peak RAM during reply
  - **3B model (`Q4_K_M`):** ~2.0 GB on disk → ~2.4–3.0 GB peak RAM during reply
- **How we keep your phone fast & crash-free:**
  1. **One-shot process:** The AI starts *only* when a reply is needed and **exits immediately after**. Idle RAM = **0 MB**.
  2. **Manual ON/OFF switch:** Turn the Local AI switch OFF anytime to guarantee **zero** LLM memory spikes (the app still sends safe fallback replies!).
  3. **Small context window (`n_ctx = 512`):** Keeps the AI's short-term scratchpad tiny.

---

## 6. Memory vs. Fine-Tuning (Why We Need Both)

This is the single most important concept in building your own personal AI:

| What it learns | Where it belongs | Example |
|---|---|---|
| **Live, changing facts** | **Memory Notebook** (`AgentMemoryStore`) | *"I'm free tomorrow at 3:30 PM for the movie"*, *"I'm in class until 4"* |
| **Your personality, tone & language** | **Fine-Tuning** (WhatsApp data → LoRA on Colab) | How you greet friends, Telugu/Tenglish/English phrasing, short casual replies, knowing what sounds urgent |

**Why not fine-tune your movie time into the model?**
Because next week your plans change — and you shouldn't have to retrain a neural network every time you go to a movie! You **fine-tune** the model once on your texting style & rules, and you **chat** with the Memory Notebook every day for live plans.

---

## 7. Privacy & Security Rules

- Everything runs **locally on your phone** — no OpenAI/Gemini cloud API receives your messages.
- The app **never shares OTPs, passwords, or private notes** by design in its prompt instructions, and skips non-missed-call SMS threads (like bank OTPs).
- Before fine-tuning on WhatsApp chats, we **strip/anonymize phone numbers, names, OTPs, and sensitive messages** locally on your computer first.
- All Telegram alert tokens are user-entered (never hardcoded in the app).
