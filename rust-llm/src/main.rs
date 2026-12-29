use anyhow::{bail, Result};
use clap::Parser;
use std::ffi::CString;
use std::os::raw::c_char;
use std::path::PathBuf;

extern "C" {
    fn callingagent_infer(
        model_path: *const c_char,
        prompt: *const c_char,
        max_tokens: i32,
        n_threads: i32,
    ) -> i32;
}

#[derive(Parser, Debug)]
#[command(name = "callingagent-llm", about = "Memory-mapped Rust + llama.cpp GGUF inference for Galaxy J2 Core")]
struct Args {
    /// Path to quantized GGUF model (e.g. gemma-3-270m-it-Q4_K_M.gguf)
    #[arg(long)]
    model: PathBuf,

    /// Caller phone number (optional, used for VIP emergency override)
    #[arg(long, default_value = "Other")]
    caller: String,

    /// Caller transcript to screen (Telugu or English)
    #[arg(long)]
    prompt: String,

    /// Maximum tokens to generate
    #[arg(long, default_value_t = 64)]
    max_tokens: i32,

    /// CPU threads
    #[arg(long, default_value_t = 4)]
    threads: i32,

    /// Prompt mode: "caller" (privacy-first SMS screener), "family" (open trusted family), or "owner" (in-app general assistant)
    #[arg(long, default_value = "caller")]
    mode: String,
}

fn read_proc_memory_mb() -> Option<(f64, f64)> {
    let status = std::fs::read_to_string("/proc/self/status").ok()?;
    let mut rss_kb = None;
    let mut hwm_kb = None;
    for line in status.lines() {
        if let Some(rest) = line.strip_prefix("VmRSS:") {
            rss_kb = rest.split_whitespace().next().and_then(|v| v.parse::<f64>().ok());
        } else if let Some(rest) = line.strip_prefix("VmHWM:") {
            hwm_kb = rest.split_whitespace().next().and_then(|v| v.parse::<f64>().ok());
        }
    }
    Some((rss_kb? / 1024.0, hwm_kb.unwrap_or(0.0) / 1024.0))
}

const VIP_NUMBERS: &[&str] = &[];

fn is_vip_emergency(caller: &str) -> bool {
    let digits: String = caller.chars().filter(|c| c.is_ascii_digit()).collect();
    VIP_NUMBERS.iter().any(|vip| digits.ends_with(vip))
}

fn build_gemma3_prompt(caller: &str, caller_text: &str, mode: &str) -> String {
    if mode.eq_ignore_ascii_case("owner") {
        return format!(
            "<start_of_turn>user\n\
            You are MV3, Veera's smart personal secretary and AI assistant chatting directly with Veera inside the app. \
            Answer general knowledge questions accurately and concisely, help manage his schedule/reminders/notes, and be warm and direct. \
            Do NOT add [URGENT] or [NORMAL] tags and do NOT treat Veera like an external caller.\n\n\
            {caller_text}<end_of_turn>\n\
            <start_of_turn>model\n"
        );
    }

    let system = if mode.eq_ignore_ascii_case("family") {
        let label = if caller.trim().is_empty() { "Family".to_string() } else { caller.trim().to_string() };
        format!(
            "MV3, Veera's assistant (he/him). Trusted family ({label}) — share his status openly. \
            Only take messages: never accept, decline, promise, or invent names. \
            Reply in 1-2 natural sentences in their language (English/Tenglish)."
        )
    } else {
        "MV3, Veera's assistant (he/him). Privacy ON: never share what he's doing. \
        Only take messages: never accept, decline, promise, or invent names. \
        Reply in 1-2 natural sentences in the caller's language (English/Tenglish). \
        Never share OTPs.".to_string()
    };

    // Parse "Caller: ..." / "MV3: ..." history lines into real Gemma multi-turn blocks
    let mut turns: Vec<(&str, String)> = Vec::new();
    let mut context_lines: Vec<String> = Vec::new();
    let mut latest_msg: Option<String> = None;

    for raw_line in caller_text.lines() {
        let line = raw_line.trim();
        if line.is_empty()
            || line.starts_with("Conversation history")
            || line.starts_with("Recent chat")
        {
            continue;
        }
        if let Some(rest) = line.strip_prefix("Caller:") {
            turns.push(("user", rest.trim().to_string()));
        } else if let Some(rest) = line.strip_prefix("MV3:") {
            turns.push(("model", rest.trim().to_string()));
        } else if let Some(idx) = line.find("latest message:") {
            latest_msg = Some(line[idx + "latest message:".len()..].trim().to_string());
        } else if let Some(rest) = line.strip_prefix("Msg from ") {
            if let Some(colon) = rest.find(':') {
                latest_msg = Some(rest[colon + 1..].trim().to_string());
            } else {
                latest_msg = Some(rest.trim().to_string());
            }
        } else {
            context_lines.push(line.to_string());
        }
    }

    let mut out = String::new();
    let preamble = if context_lines.is_empty() {
        system
    } else {
        format!("{system}\n{}", context_lines.join("\n"))
    };

    if turns.is_empty() {
        let msg = latest_msg.unwrap_or_else(|| caller_text.trim().to_string());
        out.push_str(&format!(
            "<start_of_turn>user\n{preamble}\n\n{msg}<end_of_turn>\n<start_of_turn>model\n"
        ));
        return out;
    }

    // First turn carries the system preamble + first caller message
    let mut first_user = true;
    for (role, text) in turns {
        if role == "user" && first_user {
            out.push_str(&format!("<start_of_turn>user\n{preamble}\n\n{text}<end_of_turn>\n"));
            first_user = false;
        } else if role == "model" && first_user {
            // Ensure Gemma alternating turn structure starts with user
            out.push_str(&format!("<start_of_turn>user\n{preamble}<end_of_turn>\n"));
            out.push_str(&format!("<start_of_turn>model\n{text}<end_of_turn>\n"));
            first_user = false;
        } else {
            out.push_str(&format!("<start_of_turn>{role}\n{text}<end_of_turn>\n"));
        }
    }

    if let Some(msg) = latest_msg {
        if !msg.is_empty() {
            out.push_str(&format!("<start_of_turn>user\n{msg}<end_of_turn>\n"));
        }
    }
    out.push_str("<start_of_turn>model\n");
    out
}

fn main() -> Result<()> {
    let args = Args::parse();
    let vip = is_vip_emergency(&args.caller);
    let model_c = CString::new(args.model.to_string_lossy().as_ref())?;
    let formatted = build_gemma3_prompt(&args.caller, &args.prompt, &args.mode);
    let prompt_c = CString::new(formatted)?;

    let rc = unsafe { callingagent_infer(model_c.as_ptr(), prompt_c.as_ptr(), args.max_tokens, args.threads) };
    if vip {
        eprintln!("[alert] VIP emergency override triggered for {}", args.caller);
    }
    if let Some((rss, hwm)) = read_proc_memory_mb() {
        eprintln!("[mem] after_unload: RSS={rss:.1} MB, Peak_VmHWM={hwm:.1} MB");
    }
    if rc != 0 {
        bail!("callingagent_infer failed with code {rc}");
    }
    Ok(())
}
