#include <android/log.h>
#include <jni.h>

#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"

#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {

constexpr const char* kTag = "BurmeseDictation";

void discardLog(enum ggml_log_level, const char*, void*) {}

void throwIOException(JNIEnv* env, const char* msg) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls != nullptr) {
        env->ThrowNew(cls, msg);
    }
}

struct RajInstance {
    llama_model* model = nullptr;
    mtmd_context* encoder = nullptr;
    std::mutex mutex;

    ~RajInstance() {
        if (encoder != nullptr) {
            mtmd_free(encoder);
        }
        if (model != nullptr) {
            llama_model_free(model);
        }
    }
};

struct StringGuard {
    JNIEnv* env;
    jstring js;
    const char* str;
    StringGuard(JNIEnv* e, jstring s) : env(e), js(s), str(e->GetStringUTFChars(s, nullptr)) {}
    ~StringGuard() {
        if (str != nullptr) {
            env->ReleaseStringUTFChars(js, str);
        }
    }
};

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_yadanar_burmesekeyboard_RajSpeech_nativeOpen(
        JNIEnv* env, jclass, jstring modelPathJs, jstring projectorPathJs, jint threads) {
    static std::once_flag initOnce;
    std::call_once(initOnce, []() {
        llama_log_set(discardLog, nullptr);
        mtmd_helper_log_set(discardLog, nullptr);
        llama_backend_init();
    });

    StringGuard modelPath(env, modelPathJs);
    StringGuard projectorPath(env, projectorPathJs);
    if (modelPath.str == nullptr || projectorPath.str == nullptr) {
        throwIOException(env, "Out of memory reading Raj paths");
        return 0;
    }

    auto inst = std::make_unique<RajInstance>();
    llama_model_params mparams = llama_model_default_params();
    ggml_backend_dev_t cpuOnly[] = {nullptr};
    mparams.devices = cpuOnly;
    mparams.n_gpu_layers = 0;
    mparams.use_extra_bufts = false;

    inst->model = llama_model_load_from_file(modelPath.str, mparams);
    if (inst->model == nullptr) {
        throwIOException(env, "Cannot load Raj decoder GGUF");
        return 0;
    }

    mtmd_context_params aparams = mtmd_context_params_default();
    aparams.use_gpu = false;
    aparams.warmup = false;
    aparams.n_threads = threads > 0 ? threads : 4;

    inst->encoder = mtmd_init_from_file(projectorPath.str, inst->model, aparams);
    if (inst->encoder == nullptr || mtmd_get_audio_sample_rate(inst->encoder) != 16000) {
        throwIOException(env, "Cannot load Raj 16 kHz audio encoder");
        return 0;
    }

    __android_log_print(ANDROID_LOG_INFO, kTag, "RajSpeech opened (threads=%d)", aparams.n_threads);
    return reinterpret_cast<jlong>(inst.release());
}

JNIEXPORT void JNICALL
Java_com_yadanar_burmesekeyboard_RajSpeech_nativeClose(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<RajInstance*>(handle);
}

JNIEXPORT jlong JNICALL
Java_com_yadanar_burmesekeyboard_RajSpeech_nativeAllocCancel(JNIEnv*, jclass) {
    return reinterpret_cast<jlong>(new std::atomic<bool>(false));
}

JNIEXPORT void JNICALL
Java_com_yadanar_burmesekeyboard_RajSpeech_nativeCancel(JNIEnv*, jclass, jlong cancelPtr) {
    auto* flag = reinterpret_cast<std::atomic<bool>*>(cancelPtr);
    if (flag != nullptr) {
        flag->store(true, std::memory_order_release);
    }
}

JNIEXPORT void JNICALL
Java_com_yadanar_burmesekeyboard_RajSpeech_nativeFreeCancel(JNIEnv*, jclass, jlong cancelPtr) {
    delete reinterpret_cast<std::atomic<bool>*>(cancelPtr);
}

JNIEXPORT jstring JNICALL
Java_com_yadanar_burmesekeyboard_RajSpeech_nativeTranscribe(
        JNIEnv* env, jclass, jlong handle, jfloatArray pcmArray, jint threads, jlong cancelPtr) {
    auto* inst = reinterpret_cast<RajInstance*>(handle);
    if (inst == nullptr || pcmArray == nullptr) {
        return nullptr;
    }
    auto* cancelFlag = reinterpret_cast<std::atomic<bool>*>(cancelPtr);
    auto isCancelled = [cancelFlag]() -> bool {
        return cancelFlag != nullptr && cancelFlag->load(std::memory_order_acquire);
    };
    if (isCancelled()) {
        return env->NewStringUTF("");
    }

    jsize nSamples = env->GetArrayLength(pcmArray);
    if (nSamples <= 0) {
        return env->NewStringUTF("");
    }

    std::vector<float> samples(static_cast<size_t>(nSamples));
    env->GetFloatArrayRegion(pcmArray, 0, nSamples, samples.data());
    if (env->ExceptionCheck()) {
        return nullptr;
    }

    std::lock_guard<std::mutex> lock(inst->mutex);
    if (isCancelled()) {
        return env->NewStringUTF("");
    }

    auto t0 = std::chrono::steady_clock::now();

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = 1536;
    cparams.n_batch = 128;
    cparams.n_ubatch = 128;
    cparams.n_threads = threads > 0 ? threads : 4;
    cparams.n_threads_batch = cparams.n_threads;
    cparams.offload_kqv = false;
    cparams.op_offload = false;

    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
        llama_init_from_model(inst->model, cparams), llama_free);
    if (!ctx) {
        throwIOException(env, "Cannot create Raj inference context");
        return nullptr;
    }

    struct BitmapDeleter {
        void operator()(mtmd_bitmap* b) const { if (b) mtmd_bitmap_free(b); }
    };
    std::unique_ptr<mtmd_bitmap, BitmapDeleter> audio(
        mtmd_bitmap_init_from_audio(samples.size(), samples.data()));
    if (!audio) {
        throwIOException(env, "Cannot prepare Raj audio buffer");
        return nullptr;
    }

    std::string prompt = std::string("<|im_start|>system\n<|im_end|>\n<|im_start|>user\n")
        + mtmd_get_marker(inst->encoder) + "<|im_end|>\n<|im_start|>assistant\n";
    mtmd_input_text input{prompt.data(), prompt.size(), false, true};

    struct ChunksDeleter {
        void operator()(mtmd_input_chunks* c) const { if (c) mtmd_input_chunks_free(c); }
    };
    std::unique_ptr<mtmd_input_chunks, ChunksDeleter> chunks(mtmd_input_chunks_init());
    const mtmd_bitmap* media[] = {audio.get()};
    if (!chunks || mtmd_tokenize(inst->encoder, chunks.get(), &input, media, 1) != 0) {
        throwIOException(env, "Cannot tokenize Raj audio");
        return nullptr;
    }

    llama_pos position = 0;
    if (mtmd_helper_eval_chunks(inst->encoder, ctx.get(), chunks.get(), 0, 0, cparams.n_batch, true, &position) != 0) {
        if (isCancelled()) {
            return env->NewStringUTF("");
        }
        throwIOException(env, "Raj audio encoding failed");
        return nullptr;
    }

    const llama_vocab* vocab = llama_model_get_vocab(inst->model);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_init_greedy(), llama_sampler_free);

    std::string result;
    std::vector<char> piece(128);
    int generated = 0;
    for (int step = 0; step < 1024; ++step) {
        if (isCancelled()) {
            return env->NewStringUTF("");
        }
        llama_token token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) {
            break;
        }
        int len = llama_token_to_piece(vocab, token, piece.data(), static_cast<int>(piece.size()), 0, true);
        if (len < 0) {
            piece.resize(static_cast<size_t>(-len));
            len = llama_token_to_piece(vocab, token, piece.data(), static_cast<int>(piece.size()), 0, true);
        }
        if (len > 0) {
            result.append(piece.data(), static_cast<size_t>(len));
        }
        if (llama_decode(ctx.get(), llama_batch_get_one(&token, 1)) != 0) {
            throwIOException(env, "Raj decoding failed");
            return nullptr;
        }
        generated++;
    }

    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0).count();
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "RajSpeech decoded samples=%d tokens=%d elapsedMs=%lld",
        static_cast<int>(nSamples), generated, static_cast<long long>(ms));

    return env->NewStringUTF(result.c_str());
}

} // extern "C"
