# MV3 (CallingAgent)

## What This Is
A ₹0/month, 100% on-device personal virtual manager for unrooted Android phones (**MV3**). When you miss a call because your phone is busy/on vibration, MV3 sends a polite intro SMS, chats naturally in **English + Telugu/Tenglish** with contacts (checking your Calendar and tracking conversation history via JSON), summarizes missed updates, lets you manage Calendar & check location via chat/voice, forwards urgent alerts to **Telegram**, and overrides **Do Not Disturb** for urgent messages from family members.

## Core Value
Private, zero-cost personal call & message management on a single unrooted Android phone—never miss urgent family alerts and never spam callers.

## Constraints & Architecture
- **Target:** Single unrooted Android phone (no second phone, no carrier call forwarding, no live `VOICE_CALL` audio injection).
- **On-Device AI:** Rust + `llama.cpp` (`mmap`, `n_ctx = 512`), on-demand launch with `0 MB` idle LLM RAM.
- **Model:** Fixed **`Gemma 3 1B` (`Q4_K_M`, ~769 MB)** fine-tuned offline via QLoRA (PC / free Google Colab T4 GPU).
- **Languages:** English + Telugu/Tenglish.
- **Budget:** ₹0/month (no paid cloud LLMs, telephony, or hosting).

## Key Decisions
| Decision | Rationale | Outcome |
| :--- | :--- | :--- |
| Single unrooted phone (`MV3 v2.0.0`) | Replaces legacy J2 Core two-phone CCF & live call-audio plan | Locked |
| Fixed `Gemma 3 1B` Q4_K_M | Better local conversational quality for English + Tenglish chat | Locked |
| JSON notification history + Clear button | Anti-spam (no duplicate intros), per-sender context, explicit user control | Locked |
| Telegram Bot + Family DND override | Ensures urgent messages break through silently/DND when it matters | Locked |
