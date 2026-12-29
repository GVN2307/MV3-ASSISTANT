#include "llama.h"
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

static void batch_set_tokens(llama_batch_ext * batch, const llama_token * tokens, int32_t n_tokens, llama_pos pos_0) {
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n_tokens; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos pos = pos_0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    llama_batch_ext_set_output_logits(batch, n_tokens - 1, true);
}

extern "C" int callingagent_infer(
    const char * model_path,
    const char * prompt,
    int32_t max_tokens,
    int32_t n_threads
) {
    llama_backend_init();

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;

    const int64_t t_load_start = ggml_time_us();
    llama_model * model = llama_model_load_from_file(model_path, model_params);
    if (!model) {
        std::fprintf(stderr, "[err] failed to load model: %s\n", model_path);
        return 1;
    }

    const llama_vocab * vocab = llama_model_get_vocab(model);
    const int prompt_len = static_cast<int>(std::strlen(prompt));
    const int n_prompt = -llama_tokenize(vocab, prompt, prompt_len, nullptr, 0, true, true);
    if (n_prompt <= 0) {
        std::fprintf(stderr, "[err] failed to tokenize prompt\n");
        llama_model_free(model);
        return 1;
    }

    std::vector<llama_token> prompt_tokens(n_prompt);
    if (llama_tokenize(vocab, prompt, prompt_len, prompt_tokens.data(), n_prompt, true, true) < 0) {
        std::fprintf(stderr, "[err] tokenize buffer error\n");
        llama_model_free(model);
        return 1;
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = 512;
    ctx_params.n_batch = n_prompt;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;
    ctx_params.no_perf = true;

    llama_context * ctx = llama_init_from_model(model, ctx_params);
    if (!ctx) {
        std::fprintf(stderr, "[err] failed to create llama_context\n");
        llama_model_free(model);
        return 1;
    }

    const int64_t t_load_end = ggml_time_us();
    std::fprintf(stderr, "[mem] model+ctx loaded in %.0f ms (mmap=true, n_ctx=512)\n",
                 (t_load_end - t_load_start) / 1000.0);

    auto sparams = llama_sampler_chain_default_params();
    sparams.no_perf = true;
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.1f, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.95f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(static_cast<uint32_t>(ggml_time_us() & 0xffffffff)));

    llama_batch_ext * batch = llama_batch_ext_init(ctx);
    int n_tokens = n_prompt;
    batch_set_tokens(batch, prompt_tokens.data(), n_prompt, 0);

    const int64_t t_prompt_start = ggml_time_us();
    int64_t t_decode_start = 0;
    int n_decode = 0;

    for (int n_pos = 0; n_pos + n_tokens < n_prompt + max_tokens; ) {
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch)) {
            std::fprintf(stderr, "[err] llama_process failed\n");
            break;
        }
        if (n_decode == 0) {
            t_decode_start = ggml_time_us();
        }
        n_pos += n_tokens;

        llama_token new_token = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, new_token)) {
            break;
        }

        char buf[256];
        int n = llama_token_to_piece(vocab, new_token, buf, sizeof(buf), 0, true);
        if (n > 0) {
            std::string piece(buf, static_cast<size_t>(n));
            if (piece.find("<end_of_turn>") != std::string::npos) {
                break;
            }
            std::fwrite(buf, 1, static_cast<size_t>(n), stdout);
            std::fflush(stdout);
        }

        batch_set_tokens(batch, &new_token, 1, n_pos);
        n_tokens = 1;
        n_decode += 1;
    }
    std::printf("\n");

    const int64_t t_end = ggml_time_us();
    const double prompt_secs = t_decode_start > 0 ? (t_decode_start - t_prompt_start) / 1000000.0 : 0.0;
    const double gen_secs = t_decode_start > 0 ? (t_end - t_decode_start) / 1000000.0 : 0.0;
    const double prompt_tok_s = prompt_secs > 0.0 ? (n_prompt / prompt_secs) : 0.0;
    const double gen_tok_s = gen_secs > 0.0 ? (n_decode / gen_secs) : 0.0;
    std::fprintf(stderr, "[perf] prompt=%d tokens in %.2fs (%.2f tok/s) | gen=%d tokens in %.2fs (%.2f tok/s)\n",
                 n_prompt, prompt_secs, prompt_tok_s, n_decode, gen_secs, gen_tok_s);

    llama_batch_ext_free(batch);
    llama_sampler_free(smpl);
    llama_free(ctx);
    llama_model_free(model);
    llama_backend_free();
    return 0;
}
