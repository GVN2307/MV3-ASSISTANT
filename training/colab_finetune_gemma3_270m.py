"""
Google Colab LoRA Fine-Tuning Script for Gemma 3 270M (Telugu + English Call Screener)
Run this in a free T4 GPU Colab notebook, then download:
  1. gemma3-270m-callingagent/*Q4_K_M.gguf
And push it to your Galaxy J2 Core / emulator via `adb push`.
"""

# Step 1 (Run in Colab cell):
# !pip install -q unsloth transformers datasets trl accelerate peft

import json
from datasets import Dataset
from unsloth import FastLanguageModel
from trl import SFTTrainer, SFTConfig

MODEL_NAME = "unsloth/gemma-3-270m-it"
DATASET_PATH = "dataset_telugu_english.jsonl"
OUTPUT_DIR = "gemma3-270m-callingagent"

SYSTEM_PROMPT = (
    "You are Veera's personal call-answering assistant. Veera cannot pick up right now.\n"
    "Reply briefly (1-2 sentences) in the SAME language as the caller (Telugu or English).\n"
    "Handle family, friends, recruiters, work, deliveries, and emergencies wisely.\n"
    "Never share OTPs or private info. End with [URGENT] or [NORMAL]."
)

def load_data(path: str) -> Dataset:
    rows = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            item = json.loads(line)
            user_msg = item["messages"][0]["content"]
            asst_msg = item["messages"][1]["content"]
            text = (
                f"<start_of_turn>user\n{SYSTEM_PROMPT}\n\n{user_msg}<end_of_turn>\n"
                f"<start_of_turn>model\n{asst_msg}<end_of_turn>"
            )
            rows.append({"text": text})
    return Dataset.from_list(rows)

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

    dataset = load_data(DATASET_PATH)
    print(f"Loaded {len(dataset)} training examples.")

    trainer = SFTTrainer(
        model=model,
        tokenizer=tokenizer,
        train_dataset=dataset,
        args=SFTConfig(
            per_device_train_batch_size=1,
            gradient_accumulation_steps=2,
            num_train_epochs=6,
            learning_rate=3e-4,
            fp16=True,
            logging_steps=5,
            output_dir=OUTPUT_DIR,
            dataset_text_field="text",
            max_seq_length=512,
        ),
    )
    trainer.train()

    # Quick sanity check before exporting GGUF
    FastLanguageModel.for_inference(model)
    test_prompt = (
        f"<start_of_turn>user\n{SYSTEM_PROMPT}\n\n"
        f"Caller said: \"అన్న, ఇంట్లో గ్యాస్ లీక్ అవుతోంది!\"<end_of_turn>\n"
        f"<start_of_turn>model\n"
    )
    inputs = tokenizer([test_prompt], return_tensors="pt").to("cuda")
    outputs = model.generate(**inputs, max_new_tokens=64, temperature=0.2)
    print("Test output:", tokenizer.decode(outputs[0], skip_special_tokens=False))

    # Export quantized Q4_K_M GGUF for Rust + llama.cpp on Galaxy J2 Core
    model.save_pretrained_gguf(OUTPUT_DIR, tokenizer, quantization_method="q4_k_m")
    print(f"Done! Download the *Q4_K_M.gguf file from {OUTPUT_DIR}/")

if __name__ == "__main__":
    main()
