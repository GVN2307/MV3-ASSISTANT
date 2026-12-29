# How to Fine-Tune Any Small Language Model (Beginner Guide)

A practical, plain-English guide to fine-tuning **any** open-weight text LLM (Gemma, Llama, Qwen, Phi, Mistral, etc.) using **QLoRA**, exporting it to **GGUF**, and running it on an Android phone or PC for **₹0** on Google Colab.

---

## 1. The Big Picture

Fine-tuning takes a general-purpose AI model and teaches it **your exact style, rules, and tasks** using a small file of example conversations.

```mermaid
flowchart LR
    A["1. Collect Examples<br/>(.jsonl dataset)"] --> B["2. Pick Base Model<br/>(270M / 1B / 3B / 7B)"]
    B --> C["3. Load in 4-Bit<br/>+ Attach LoRA"]
    C --> D["4. Train on GPU<br/>(Colab T4 / Local)"]
    D --> E["5. Test Real Prompts<br/>(Sanity Checks)"]
    E --> F["6. Export & Quantize<br/>(Q4_K_M .gguf)"]
    F --> G["7. Run On-Device<br/>(Android / PC)"]
```

- **Full Fine-Tuning:** Updates *every* parameter in the model → needs huge GPU VRAM and lots of time.
- **QLoRA (What we use):** Freezes the base model in **4-bit** and trains only tiny adapter layers (~1–2% of the model) → fast, cheap, and fits on a free Google Colab T4 GPU!

---

## 2. Requirements (RAM, GPU VRAM & Disk Space)

### Software Requirements
- **Google Colab** (free account with `T4 GPU` — 15 GB VRAM, ~12.7 GB system RAM, ~78 GB disk) **OR** a local PC with an NVIDIA GPU (CUDA)
- Python 3.10+
- Key libraries: `unsloth`, `transformers`, `datasets`, `trl`, `accelerate`, `peft`

### Hardware Requirements by Model Size (QLoRA 4-Bit, `max_seq_length=512`)

| Model Size | Training GPU VRAM | Training System RAM | Colab Free T4? | Typical Training Time *(~60–150 rows)* | Final `Q4_K_M` GGUF Size | Phone Free RAM Needed (Runtime) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **270M – 500M** *(e.g. Gemma 3 270M, Qwen 0.5B)* | **~3 – 4 GB** | ~6 GB | Yes (easy) | ~2 – 4 min | **~180 – 380 MB** | **~300 – 500 MB** *(fits 1 GB Go phones)* |
| **1B – 1.5B** *(e.g. Gemma 3 1B, Llama 3.2 1B)* | **~4 – 6 GB** | ~8 GB | Yes (easy) | ~5 – 8 min | **~700 – 950 MB** | **~1.0 – 1.5 GB** *(2–3 GB+ phones)* |
| **3B – 4B** *(e.g. Llama 3.2 3B, Qwen 3B)* | **~8 – 10 GB** | ~10 – 12 GB | Yes (tight) | ~12 – 20 min | **~1.9 – 2.5 GB** | **~2.5 – 3.5 GB** *(6 GB+ phones)* |
| **7B – 8B** *(e.g. Llama 3 8B, Mistral 7B)* | **~12 – 15 GB** | ~12 – 16 GB | Barely *(small batch)* | ~25 – 45 min | **~4.5 – 5.2 GB** | **~5.5 – 6.5 GB** *(8–12 GB+ phones)* |

> **Rule of thumb for disk space:** Keep **3× the model's unquantized size** free during export (Colab downloads the base model, saves LoRA adapters, merges weights, and writes the final `.gguf`). For a **1B model**, ~10 GB free disk is plenty.

> **Can you train on CPU only?** Technically yes for tiny models (`270M`), but it is **10–50× slower**. Always use a free Colab T4 GPU instead.

---

## 3. Step-by-Step: How to Fine-Tune Any Model

### Step 1: Prepare Your Dataset (`.jsonl`)
Each line is one standalone JSON example with a `user` input and the exact `assistant` output you want:

```json
{"messages": [{"role": "user", "content": "Sender: Ravi\nMsg: Bro movie tickets book chesa!"}, {"role": "assistant", "content": "Got it Ravi! Veera is busy right now, so I'll pass that along when he's free. [NORMAL]"}]}
```

**Dataset quality tips:**
- Start with **50–150 high-quality, realistic examples** (quality beats quantity).
- Include **edge cases**: spam, vague `"Hi"`, angry/urgent messages, privacy questions, multi-turn history.
- Keep the **language consistent** with real usage (e.g., Tenglish instead of formal pure Telugu if users text in Tenglish).
- **Critical rule:** The **system prompt and formatting** used during training must match what your app sends at runtime **word-for-word**.

### Step 2: Open Google Colab & Enable GPU
1. Go to [colab.research.google.com](https://colab.research.google.com/) → **New notebook**.
2. Go to **Runtime → Change runtime type → Hardware accelerator: `T4 GPU` → Save**.
3. Upload your `.jsonl` dataset and training `.py` script in the **Files (📁)** sidebar.

### Step 3: Install Dependencies
```python
!pip install -q unsloth transformers datasets trl accelerate peft
```

### Step 4: Minimal QLoRA Training Template (Works for Any Model)
Just swap `MODEL_NAME`, `DATASET_PATH`, and `SYSTEM_PROMPT`:

```python
import json
from datasets import Dataset
from unsloth import FastLanguageModel
from trl import SFTTrainer, SFTConfig

MODEL_NAME = "unsloth/gemma-3-1b-it"  # Swap with any Hugging Face model
DATASET_PATH = "your_dataset.jsonl"
OUTPUT_DIR = "my-finetuned-model"
SYSTEM_PROMPT = "You are a helpful, concise assistant."

def load_data(path):
    rows = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            item = json.loads(line)
            u = item["messages"][0]["content"]
            a = item["messages"][1]["content"]
            # Match your model's chat template (Gemma example below)
            text = (
                f"<start_of_turn>user\n{SYSTEM_PROMPT}\n\n{u}<end_of_turn>\n"
                f"<start_of_turn>model\n{a}<end_of_turn>"
            )
            rows.append({"text": text})
    return Dataset.from_list(rows)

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

trainer = SFTTrainer(
    model=model,
    tokenizer=tokenizer,
    train_dataset=load_data(DATASET_PATH),
    args=SFTConfig(
        per_device_train_batch_size=2,
        gradient_accumulation_steps=2,
        num_train_epochs=5,
        learning_rate=2e-4,
        fp16=True,
        logging_steps=5,
        output_dir=OUTPUT_DIR,
        dataset_text_field="text",
        max_seq_length=512,
        warmup_steps=5,
    ),
)
trainer.train()

# Export compressed GGUF for llama.cpp / Android / Ollama / LM Studio
model.save_pretrained_gguf(OUTPUT_DIR, tokenizer, quantization_method="q4_k_m")
```

### Step 5: Test Before Deploying
Always test 3–5 **unseen** prompts right after training:
- A normal message
- A privacy/trick question
- An urgent/emergency message
- A scam/OTP message
- A multi-turn follow-up (if your app supports conversation history)

### Step 6: Download Fast (Skip Colab's Slow Sidebar)
Copy the exported `.gguf` straight to Google Drive from Colab:
```python
from google.colab import drive
drive.mount('/content/drive')
!cp my-finetuned-model_gguf/*.Q4_K_M.gguf /content/drive/MyDrive/
```
Then download from Drive (or use `gdown` / `aria2c` for faster resumable downloads).

### Step 7: Deploy to Android (Example: MV3)
```powershell
adb push my-model-Q4_K_M.gguf /data/local/tmp/callingagent/gemma3-1b.gguf
```

---

## 4. Key Hyperparameters Explained Simply

| Setting | What It Controls | Safe Starting Value |
| :--- | :--- | :---: |
| `max_seq_length` | Max tokens the model reads + writes per example | `512` *(match your app's `n_ctx`)* |
| `r` (LoRA rank) | How much new behavior the adapter can learn | `8` (small) or `16` (balanced) |
| `num_train_epochs` | How many times it reads your whole dataset | `3 – 5` *(too high = memorizes/overfits)* |
| `learning_rate` | How big each learning step is | `2e-4` (QLoRA standard) |
| `per_device_train_batch_size` | Examples processed at once *(lower if Out-Of-Memory)* | `1` or `2` |
| `quantization_method` | Compression level of final `.gguf` | `q4_k_m` *(best size vs quality)* |

---

## 5. Common Problems & Quick Fixes

| Problem | Cause | Fix |
| :--- | :--- | :--- |
| **CUDA Out of Memory (OOM)** | Batch size or `max_seq_length` too big | Set `per_device_train_batch_size=1`, keep `load_in_4bit=True`, lower `max_seq_length` to `512` |
| **Trained model ignores rules at runtime** | Runtime prompt doesn't match training prompt | Copy the exact `SYSTEM_PROMPT` word-for-word between training script and app |
| **Model repeats generic phrases** | Dataset too small or repetitive | Add more varied, realistic examples (60–150+) |
| **Colab download is super slow** | Browser sidebar throttling | Copy to Google Drive inside Colab, then download with `gdown` or `aria2c` |
| **Dangerous actions (e.g., sharing OTPs)** | Relying only on a tiny model for security | Always add deterministic keyword/code guardrails on top of the model |
