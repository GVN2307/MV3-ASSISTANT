# Roadmap

## Phase 1: Rust Bilingual LLM (Telugu + English) & PC Fine-Tuning Pipeline [COMPLETE]
**Goal:** Run quantized `Gemma 3 270M` (Q4_K_M) in Rust on `Galaxy_J2_Core_API_27` (`emulator-5554`) within ≤230 MB RSS, and set up the local `training/` folder for Telugu+English LoRA fine-tuning.
- **1.1** Scaffold Rust crate (`rust-llm/`) + Android NDK cross-compilation (`i686-linux-android27` + `armv7a-linux-androideabi27`).
- **1.2** Load quantized `Gemma 3 270M` (Q4_K_M) and benchmark cold-load time, tokens/sec, and peak RSS on `emulator-5554`.
- **1.3** Create `training/` on this PC: bilingual Telugu + English call-screening dataset + LoRA fine-tuning + GGUF Q4 export script.
- **Verify:** Run Rust binary on `emulator-5554` via `adb`, test Telugu & English caller transcripts, confirm peak RSS ≤ 230 MB and clean unload.

## Phase 2: Android `InCallService` + Lazy-Load JNI Bridge
**Goal:** Minimal Android 8.1 app that detects unanswered calls after 30s, wakes the Rust LLM via JNI, and unloads it on hangup.

## Phase 3: Voice Pipeline (STT + TTS) & Audio Routing [VERIFIED ON EMULATOR]
**Goal:** Add lightweight STT + TTS and test audio routing on physical Galaxy J2 Core (root / 3.5mm TRRS).

## Phase 4: Production Product UI (v1.0)
**Goal:** Replace MVP prototype tabs (`Test`, `Logs`) and developer RAM/JSON chrome with a real consumer product experience: `Home`, `Assistant`, `Activity`, and `Settings`.

## Phase 5: Urgency Alerts & Carrier CCF Integration
**Goal:** Send instant urgent alerts to Device A and configure Conditional Call Forwarding between the two Indian SIMs.
