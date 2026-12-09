#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

#define LOG_TAG "CompactLlm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Provided by pinned llama-server-impl (tools/server/server.cpp)
int llama_server(int argc, char ** argv);
void llama_server_terminate();

namespace {

std::mutex g_lifecycle_mutex;
std::thread g_server_thread;
std::atomic<bool> g_running{false};
std::atomic<int> g_last_exit_code{0};
std::once_flag g_backends_once;

std::string from_jstring(JNIEnv * env, jstring jstr) {
    if (!jstr) return {};
    const char * chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

void ensure_backends_loaded(const std::string & native_lib_dir) {
    std::call_once(g_backends_once, [&native_lib_dir]() {
        // Favor 2-row KleidiAI thread chunks on heterogeneous ARM64 big.LITTLE clusters.
        setenv("GGML_KLEIDIAI_CHUNK_MULTIPLIER", "2", 0);
        if (!native_lib_dir.empty()) {
            LOGI("Loading dynamic ggml ARM64 CPU/KleidiAI kernels from %s", native_lib_dir.c_str());
            ggml_backend_load_all_from_path(native_lib_dir.c_str());
        } else {
            ggml_backend_load_all();
        }
        llama_backend_init();
    });
}

struct PerfClusterInfo {
    std::string mask_hex;
    int count = 0;
};

// Detect the non-little CPU cluster on heterogeneous ARM64 Android SoCs so decode
// workers never migrate onto slow efficiency cores during token generation barriers.
PerfClusterInfo detect_perf_cpu_cluster() {
    uint64_t freqs[64] = {};
    uint64_t min_val = UINT64_MAX;
    uint64_t max_val = 0;
    int seen = 0;

    auto read_sysfs_u64 = [](const char * path, uint64_t * out) -> bool {
        FILE * f = std::fopen(path, "r");
        if (!f) {
            return false;
        }
        unsigned long long v = 0;
        const bool ok = (std::fscanf(f, "%llu", &v) == 1 && v > 0);
        std::fclose(f);
        if (ok) {
            *out = static_cast<uint64_t>(v);
        }
        return ok;
    };

    for (int cpu = 0; cpu < 64; ++cpu) {
        char path[128];
        uint64_t v = 0;
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
        if (!read_sysfs_u64(path, &v)) {
            std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", cpu);
            if (!read_sysfs_u64(path, &v)) {
                continue;
            }
        }
        freqs[cpu] = v;
        if (v < min_val) {
            min_val = v;
        }
        if (v > max_val) {
            max_val = v;
        }
        ++seen;
    }

    PerfClusterInfo info;
    if (seen < 2 || max_val <= min_val) {
        return info;
    }

    uint64_t mask = 0;
    int count = 0;
    for (int cpu = 0; cpu < 64; ++cpu) {
        if (freqs[cpu] > min_val) {
            mask |= (1ULL << cpu);
            ++count;
        }
    }

    if (count < 2) {
        return info;
    }

    char hex[24];
    std::snprintf(hex, sizeof(hex), "0x%llx", static_cast<unsigned long long>(mask));
    info.mask_hex = hex;
    info.count = count;
    return info;
}

void stop_locked() {
    if (g_server_thread.joinable()) {
        LOGI("Requesting llama_server_terminate()...");
        llama_server_terminate();
        g_server_thread.join();
    }
    g_running.store(false);
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_in_compactintelligence_app_LocalModelPlugin_nativeStartServer(
    JNIEnv * env,
    jclass /* clazz */,
    jstring j_model_path,
    jstring j_alias,
    jstring j_native_lib_dir,
    jint j_port,
    jint j_ctx_size,
    jint j_threads
) {
    const std::string model_path = from_jstring(env, j_model_path);
    const std::string alias = from_jstring(env, j_alias);
    const std::string native_lib_dir = from_jstring(env, j_native_lib_dir);
    const int port = static_cast<int>(j_port);
    const int ctx_size = static_cast<int>(j_ctx_size);
    const int threads = static_cast<int>(j_threads);

    if (model_path.empty()) {
        LOGE("Model path is empty");
        return JNI_FALSE;
    }

    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
    stop_locked();
    ensure_backends_loaded(native_lib_dir);

    const PerfClusterInfo perf = detect_perf_cpu_cluster();
    int target_threads = threads > 0 ? threads : 4;
    if (perf.count >= 2 && target_threads > perf.count) {
        target_threads = perf.count;
    }
    const std::string n_threads = std::to_string(target_threads);
    std::vector<std::string> args = {
        "llama-server",
        "--model", model_path,
        "--alias", alias.empty() ? "terminus-opd-v16:q4_0" : alias,
        "--host", "127.0.0.1",
        "--port", std::to_string(port > 0 ? port : 11434),
        "--ctx-size", std::to_string(ctx_size > 0 ? ctx_size : 4096),
        "--parallel", "1",
        "--batch-size", "512",
        "--ubatch-size", "512",
        "--threads", n_threads,
        "--threads-batch", n_threads,
        "--threads-http", "2",
        "-fa", "on",
        "--cache-type-k", "q8_0",
        "--cache-type-v", "q8_0",
        "--cache-reuse", "256",
        "--top-k", "40",
        "--repeat-penalty", "1.05",
        "--jinja",
        "--no-webui",
    };
    if (perf.count >= 2 && !perf.mask_hex.empty()) {
        args.push_back("--cpu-mask");
        args.push_back(perf.mask_hex);
        args.push_back("--cpu-strict");
        args.push_back("1");
        args.push_back("--poll");
        args.push_back("100");
        LOGI("Pinned llama-server to performance CPU mask %s (%s threads)", perf.mask_hex.c_str(), n_threads.c_str());
    }

    g_last_exit_code.store(0);
    g_running.store(true);

    g_server_thread = std::thread([args = std::move(args)]() mutable {
        std::vector<char *> argv_ptrs;
        argv_ptrs.reserve(args.size() + 1);
        for (auto & s : args) {
            argv_ptrs.push_back(s.data());
        }
        argv_ptrs.push_back(nullptr);

        LOGI("Starting embedded llama_server for %s on port %s",
             args[2].c_str(), args[8].c_str());

        int rc = 1;
        try {
            rc = llama_server(static_cast<int>(args.size()), argv_ptrs.data());
        } catch (const std::exception & e) {
            LOGE("llama_server threw exception: %s", e.what());
        } catch (...) {
            LOGE("llama_server threw unknown exception");
        }
        g_last_exit_code.store(rc);
        g_running.store(false);
        LOGI("Embedded llama_server exited with code %d", rc);
    });

    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_in_compactintelligence_app_LocalModelPlugin_nativeStopServer(
    JNIEnv * /* env */,
    jclass /* clazz */
) {
    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
    stop_locked();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_in_compactintelligence_app_LocalModelPlugin_nativeIsRunning(
    JNIEnv * /* env */,
    jclass /* clazz */
) {
    return g_running.load() ? JNI_TRUE : JNI_FALSE;
}
