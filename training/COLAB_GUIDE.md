# Google Colab Training Guide (Free T4 GPU)

Follow these exact steps to fine-tune `Gemma 3 270M` on your expanded Telugu + English + Disaster-Response dataset and bring the trained `.gguf` back to your Galaxy J2 Core emulator.

---

## Step 1: Open Google Colab & Enable Free GPU
1. Go to [colab.research.google.com](https://colab.research.google.com/) and click **New notebook**.
2. In the top menu: **Runtime → Change runtime type → Hardware accelerator: `T4 GPU` → Save**.

## Step 2: Upload Your Training Files
In the left sidebar, click the **Files (📁)** icon and upload these two files from your PC:
- `training/dataset_telugu_english.jsonl`
- `training/colab_finetune_gemma3_270m.py`

## Step 3: Install Dependencies & Run Training
In the first Colab cell, run:
```python
!pip install -q unsloth transformers datasets trl accelerate peft
```

In the second Colab cell, run:
```python
!python colab_finetune_gemma3_270m.py
```
- Training on ~40–60 examples takes **~2–4 minutes** on a free T4 GPU.
- At the end, it prints a live Telugu disaster-response test output and exports `gemma3-270m-callingagent/*Q4_K_M.gguf`.

## Step 4: Download & Test on `emulator-5554`
1. In Colab's **Files (📁)** sidebar, expand `gemma3-270m-callingagent/`, right-click the `*Q4_K_M.gguf` file (~241 MB), and click **Download**.
2. Save it into `c:\Users\veera\Desktop\Codes for fun\Callingagent\models\gemma3-270m-callingagent-Q4_K_M.gguf`.
3. Push it to your running Android 8.1 emulator and test:
   ```powershell
   adb -s emulator-5554 push models\gemma3-270m-callingagent-Q4_K_M.gguf /data/local/tmp/callingagent/
   adb -s emulator-5554 shell "LD_LIBRARY_PATH=/data/local/tmp/callingagent /data/local/tmp/callingagent/callingagent-llm --model /data/local/tmp/callingagent/gemma3-270m-callingagent-Q4_K_M.gguf --prompt 'Nenu hospital nunchi call chestunnanu, urgent!'"
   ```
