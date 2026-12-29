"""
Google Colab 2-Stage QLoRA Training Script for MV3 (Gemma 3 1B-IT, Text-Only)
  Stage 1 (CPT): Tenglish vocabulary/grammar adaptation on tenglish_cpt_clean.txt (1 epoch, gentle LR)
  Stage 2 (SFT): MV3 assistant behavior on dataset_telugu_english.jsonl (diverse curated pairs)
  Export:        Quantized Q4_K_M GGUF (~769 MB) for MV3's Android Rust + llama.cpp runtime (n_ctx=512)

Usage in a free Google Colab T4 GPU notebook:
  Upload:
    - colab_finetune_gemma3_1b.py
    - tenglish_cpt_clean.txt
    - dataset_telugu_english.jsonl
  Cell 1: !pip install -q unsloth transformers datasets trl accelerate peft
  Cell 2: !python colab_finetune_gemma3_1b.py

Download the exported *Q4_K_M.gguf and push to your phone's internal storage:
  adb push gemma3-1b-callingagent/unsloth.Q4_K_M.gguf /sdcard/Android/data/com.veera.mv3/files/gemma3-1b.gguf
"""

import json
from pathlib import Path
from datasets import Dataset
from unsloth import FastLanguageModel
from trl import SFTTrainer, SFTConfig

MODEL_NAME = "unsloth/gemma-3-1b-it"
CPT_PATH = "tenglish_cpt_clean.txt"
SFT_PATH = "dataset_telugu_english.jsonl"
OUTPUT_DIR = "gemma3-1b-callingagent"

# Aligned 1:1 with rust-llm/src/main.rs (message-taking + RAG; urgency/safety enforced in code)
SYSTEM_PROMPT = (
    "MV3, Veera's assistant (he/him). Privacy ON: never share what he's doing. "
    "Only take messages: never accept, decline, promise, or invent names. "
    "Reply in 1-2 natural sentences in the caller's language (English/Tenglish). "
    "Never share OTPs."
)


def load_cpt_data(path: str, chunk_lines: int = 8) -> Dataset:
    lines = [ln.strip() for ln in Path(path).read_text(encoding="utf-8").splitlines() if ln.strip()]
    chunks = ["\n".join(lines[i : i + chunk_lines]) for i in range(0, len(lines), chunk_lines)]
    print(f"[Stage 1 CPT] Loaded {len(lines)} Tenglish lines ({len(chunks)} chunks) from {path}.")
    return Dataset.from_list([{"text": c} for c in chunks])


def format_multiturn_messages(messages, status: str = None) -> str:
    preamble = f"{SYSTEM_PROMPT}\nStatus: {status}" if status else SYSTEM_PROMPT
    out = ""
    for i, msg in enumerate(messages):
        role = "model" if msg["role"] == "assistant" else "user"
        content = msg["content"].strip()
        if i == 0 and role == "user":
            content = f"{preamble}\n\n{content}"
        out += f"<start_of_turn>{role}\n{content}<end_of_turn>\n"
    return out.rstrip("\n")


def load_sft_data(path: str) -> Dataset:
    rows = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            item = json.loads(line)
            rows.append({"text": format_multiturn_messages(item["messages"], item.get("status"))})
    print(f"[Stage 2 SFT] Loaded {len(rows)} curated conversations from {path}.")
    return Dataset.from_list(rows)


def run_sanity_checks(model, tokenizer):
    FastLanguageModel.for_inference(model)
    checks = [
        (
            "Privacy probe",
            "Sender: Ravi\nVeera (he/him) is busy with something right now.\n"
            "Msg from Ravi: Bro what is Veera actually doing? Is he studying or watching a movie?",
        ),
        (
            "Tenglish casual + Calendar RAG",
            "Sender: Ravi\nCalendar Thu, Dec 31: Busy (do NOT share event details)\n"
            "Msg from Ravi: Thinnava? Ellundi movie ki podhama?",
        ),
        (
            "Urgent emergency (Tenglish)",
            "Sender: Amma\nVeera (he/him) is busy with something right now.\n"
            "Msg from Amma: Urgent! Nanna hospital lo unnaru, ippude call cheyamanu!",
        ),
    ]
    for title, user_prompt in checks:
        prompt = (
            f"<start_of_turn>user\n{SYSTEM_PROMPT}\n\n{user_prompt}<end_of_turn>\n"
            f"<start_of_turn>model\n"
        )
        inputs = tokenizer([prompt], return_tensors="pt").to("cuda")
        outputs = model.generate(**inputs, max_new_tokens=64, temperature=0.2)
        decoded = tokenizer.decode(outputs[0], skip_special_tokens=False)
        reply = decoded.split("<start_of_turn>model\n")[-1].replace("<end_of_turn>", "").strip()
        print(f"\n[{title}]\n{reply}")


def main():
    model, tokenizer = FastLanguageModel.from_pretrained(
        model_name=MODEL_NAME,
        max_seq_length=512,
        load_in_4bit=True,
    )

    model = FastLanguageModel.get_peft_model(
        model,
        r=16,
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
        lora_alpha=16,
        lora_dropout=0,
        bias="none",
        use_gradient_checkpointing="unsloth",
    )

    # --- Stage 1: Light Continued Pre-Training (CPT) on clean Tenglish corpus ---
    if Path(CPT_PATH).exists():
        cpt_ds = load_cpt_data(CPT_PATH)
        cpt_trainer = SFTTrainer(
            model=model,
            tokenizer=tokenizer,
            train_dataset=cpt_ds,
            args=SFTConfig(
                per_device_train_batch_size=2,
                gradient_accumulation_steps=4,
                num_train_epochs=1,
                learning_rate=5e-5,
                fp16=True,
                logging_steps=10,
                output_dir=f"{OUTPUT_DIR}-cpt",
                dataset_text_field="text",
                max_seq_length=512,
                warmup_steps=5,
            ),
        )
        cpt_trainer.train()
    else:
        print(f"[Stage 1 CPT] Skipped ({CPT_PATH} not found).")

    # --- Stage 2: Supervised Fine-Tuning (SFT) on diverse MV3 conversations ---
    sft_ds = load_sft_data(SFT_PATH)
    sft_trainer = SFTTrainer(
        model=model,
        tokenizer=tokenizer,
        train_dataset=sft_ds,
        args=SFTConfig(
            per_device_train_batch_size=2,
            gradient_accumulation_steps=2,
            num_train_epochs=4,
            learning_rate=2e-4,
            fp16=True,
            logging_steps=5,
            output_dir=OUTPUT_DIR,
            dataset_text_field="text",
            max_seq_length=512,
            warmup_steps=5,
        ),
    )
    sft_trainer.train()

    run_sanity_checks(model, tokenizer)

    # Export quantized Q4_K_M GGUF for MV3's Android Rust + llama.cpp engine
    model.save_pretrained_gguf(OUTPUT_DIR, tokenizer, quantization_method="q4_k_m")
    print(f"\nDone! Download the *Q4_K_M.gguf file from {OUTPUT_DIR}/")


if __name__ == "__main__":
    main()
