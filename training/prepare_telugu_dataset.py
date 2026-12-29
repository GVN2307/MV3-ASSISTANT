"""
MV3 Tenglish Dataset Cleaner & Formatter (Local / Colab-Ready)

Supports:
  1. WhatsApp chat export (.txt) — extracts incoming lines safely and anonymizes.
  2. Raw scraped text (.txt, one line per comment from r/telugu, r/hyderabad, YouTube).

Optional IndicLID filtering (AI4Bharat):
  pip install indiclid  (or run in Google Colab with --use-indiclid)

Outputs:
  - tenglish_cpt_clean.txt         (Clean tel_Latn lines for Stage 1 CPT, optional)
  - tenglish_sft_candidates.jsonl  (Exact MV3 {"messages": [...]} schema for Stage 2 SFT)

Usage:
  python training/prepare_telugu_dataset.py --input path/to/export.txt --mode whatsapp
  python training/prepare_telugu_dataset.py --input path/to/reddit.txt --mode raw --use-indiclid
"""

import argparse
import json
import re
from pathlib import Path

URL_RE = re.compile(r"https?://\S+|www\.\S+", re.IGNORECASE)
MENTION_RE = re.compile(r"@\w+|u/\w+|r/\w+")
EMAIL_RE = re.compile(r"\b[\w.+-]+@[\w-]+\.[\w.-]+\b")
PHONE_RE = re.compile(r"(?:\+?\d[\d\s\-()]{7,}\d)")
REPEAT_CHAR_RE = re.compile(r"(.)\1{2,}")
WA_LINE_RE = re.compile(
    r"^\d{1,2}[/\-.]\d{1,2}[/\-.]\d{2,4},?\s+\d{1,2}:\d{2}(?:\s?[APap][Mm])?\s*[-–]\s*([^:]+):\s*(.*)$"
)
SENSITIVE_RE = re.compile(
    r"\b(otp|cvv|pin|password|passcode|upi|bank|account\s*number|ifsc|kyc|aadhaar|pan\s*card|debit|credit\s*card)\b",
    re.IGNORECASE,
)
MEDIA_RE = re.compile(
    r"(<media omitted>|image omitted|video omitted|audio omitted|sticker omitted|this message was deleted|null)",
    re.IGNORECASE,
)
BAD_WORDS_RE = re.compile(
    r"\b(fuck|shit|bitch|asshole|bastard|puka|modda|lanja|dengu|erripuka|boothu)\b",
    re.IGNORECASE,
)
TENGLISH_HINTS = re.compile(
    r"\b(ra|mama|macha|bro|amma|nanna|anna|akka|cheppu|chey|cheyandi|repu|ellundi|ivala|ippude|"
    r"enti|em|ela|ekkada|eppudu|kavali|ledu|undi|unnaru|nenu|nuvvu|naku|naaku|thinnava|tinnava|"
    r"thinnadu|sare|podhama|veldam|pampu|chudu|matladuta|vastundi|ayindi|vachesamu|gurinchi|"
    r"pani|intlo|bayata|phone|call|message|msg|ki|lo|tho|kooda|kuda|ani|aithe|kani|oka|okka)\b",
    re.IGNORECASE,
)
URGENT_RE = re.compile(
    r"\b(urgent|emergency|hospital|accident|ambulance|bleeding|gas\s*leak|fire|doctor|immediately|ventane)\b",
    re.IGNORECASE,
)


def clean_text(text: str) -> str:
    t = URL_RE.sub("", text)
    t = MENTION_RE.sub("", t)
    t = EMAIL_RE.sub("", t)
    t = PHONE_RE.sub("", t)
    t = REPEAT_CHAR_RE.sub(r"\1\1", t)
    t = re.sub(r"\s+", " ", t).strip()
    return t


def is_safe_line(text: str) -> bool:
    if len(text) < 6 or len(text) > 220:
        return False
    if MEDIA_RE.search(text) or SENSITIVE_RE.search(text) or BAD_WORDS_RE.search(text):
        return False
    # Require at least some Latin letters
    if not re.search(r"[A-Za-z]", text):
        return False
    return True


def make_indiclid_filter(enabled: bool):
    if not enabled:
        return None
    try:
        from ai4bharat.IndicLID import IndicLID  # type: ignore
        lid = IndicLID(input_threshold=0.5, roman_threshold=0.6)

        def check(text: str) -> bool:
            preds = lid.batch_predict([text], batch_size=1)
            if not preds:
                return False
            label = str(preds[0][1])
            return "tel_Latn" in label

        print("[INFO] AI4Bharat IndicLID loaded (keeping tel_Latn).")
        return check
    except Exception as e:
        print(f"[WARN] IndicLID unavailable ({e}); falling back to Tenglish heuristic.")
        return None


def is_tenglish(text: str, indiclid_fn) -> bool:
    if indiclid_fn is not None:
        return indiclid_fn(text)
    return bool(TENGLISH_HINTS.search(text))


def build_assistant_reply(caller_msg: str) -> str:
    urgent = bool(URGENT_RE.search(caller_msg))
    if urgent:
        return (
            "Idi urgent ga flag chestunnanu — Veera ki ippude alert pampistunnanu! "
            "Immediate emergency aithe 108/112 ki call cheyandi. [URGENT]"
        )
    if re.search(r"\b(thinnava|tinnava|had food|lunch|dinner)\b", caller_msg, re.IGNORECASE):
        return "Thinnadu, ippudu edho pani lo busy ga unnadu. Free ayyaka reply istadu! [NORMAL]"
    if re.search(r"\b(movie|plan|podhama|veldam|meet|kaluddam|dinner)\b", caller_msg, re.IGNORECASE):
        return "Sare, Veera ki pass chestanu — date and exact time cheptara? Calendar check chestanu. [NORMAL]"
    if re.search(r"\b(call\s*back|call\s*chey|ring\s*me)\b", caller_msg, re.IGNORECASE):
        return "Veera ippudu phone teeyalekunda unnadu. Callback request note chesanu, em matter ani cheptara? [NORMAL]"
    return "Hi, Veera ippudu busy ga unnadu. Mee message note chesanu, free ayyaka ataniki pass chestanu! [NORMAL]"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", required=True, help="Path to WhatsApp .txt export or raw comment .txt")
    parser.add_argument("--mode", choices=["whatsapp", "raw"], default="raw")
    parser.add_argument("--owner", default="", help="Your WhatsApp sender name to skip your own outgoing messages")
    parser.add_argument("--use-indiclid", action="store_true", help="Use AI4Bharat IndicLID (tel_Latn)")
    parser.add_argument("--out-dir", default="training", help="Output directory")
    parser.add_argument("--max-items", type=int, default=1500)
    args = parser.parse_args()

    in_path = Path(args.input)
    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    indiclid_fn = make_indiclid_filter(args.use_indiclid)
    seen = set()
    kept = []

    with in_path.open("r", encoding="utf-8", errors="ignore") as f:
        for raw_line in f:
            line = raw_line.strip()
            if not line:
                continue
            if args.mode == "whatsapp":
                m = WA_LINE_RE.match(line)
                if not m:
                    continue
                sender, msg = m.group(1).strip(), m.group(2).strip()
                if args.owner and args.owner.lower() in sender.lower():
                    continue
                text = clean_text(msg)
            else:
                text = clean_text(line)

            if not is_safe_line(text):
                continue
            key = text.lower()
            if key in seen:
                continue
            if not is_tenglish(text, indiclid_fn):
                continue
            seen.add(key)
            kept.append(text)
            if len(kept) >= args.max_items:
                break

    cpt_path = out_dir / "tenglish_cpt_clean.txt"
    sft_path = out_dir / "tenglish_sft_candidates.jsonl"

    with cpt_path.open("w", encoding="utf-8") as cf, sft_path.open("w", encoding="utf-8") as sf:
        for msg in kept:
            cf.write(msg + "\n")
            row = {
                "messages": [
                    {
                        "role": "user",
                        "content": f"Sender: Friend\nVeera (he/him) is busy with something right now.\nMsg from Friend: {msg}",
                    },
                    {
                        "role": "assistant",
                        "content": build_assistant_reply(msg),
                    },
                ]
            }
            sf.write(json.dumps(row, ensure_ascii=False) + "\n")

    print(f"Kept {len(kept)} cleaned Tenglish lines.")
    print(f"  Stage 1 (CPT): {cpt_path}")
    print(f"  Stage 2 (SFT): {sft_path}")


if __name__ == "__main__":
    main()
