use std::env;
use std::path::PathBuf;

fn main() {
    let target = env::var("TARGET").unwrap_or_default();
    let manifest_dir = PathBuf::from(env::var("CARGO_MANIFEST_DIR").unwrap());
    let repo_root = manifest_dir.parent().unwrap();

    let build_dir = if target.contains("aarch64") {
        repo_root.join("vendor").join("build-arm64")
    } else if target.contains("armv7") {
        repo_root.join("vendor").join("build-armv7")
    } else if target.contains("x86_64") {
        repo_root.join("vendor").join("build-x86_64")
    } else {
        repo_root.join("vendor").join("build-x86")
    };

    let llama_inc = repo_root.join("vendor").join("llama.cpp").join("include");
    let ggml_inc = repo_root
        .join("vendor")
        .join("llama.cpp")
        .join("ggml")
        .join("include");

    cc::Build::new()
        .cpp(true)
        .std("c++17")
        .file("src/llama_bridge.cpp")
        .include(&llama_inc)
        .include(&ggml_inc)
        .compile("llama_bridge");

    println!("cargo:rustc-link-search=native={}", build_dir.join("src").display());
    println!(
        "cargo:rustc-link-search=native={}",
        build_dir.join("ggml").join("src").display()
    );
    println!("cargo:rustc-link-lib=static=llama");
    println!("cargo:rustc-link-lib=static=ggml");
    println!("cargo:rustc-link-lib=static=ggml-cpu");
    println!("cargo:rustc-link-lib=static=ggml-base");

    if target.contains("android") {
        println!("cargo:rustc-link-lib=omp");
        println!("cargo:rustc-link-lib=log");
    }

    println!("cargo:rerun-if-changed=src/llama_bridge.cpp");
}
