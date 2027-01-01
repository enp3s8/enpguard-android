// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>
#include <android/log.h>
#include <pthread.h>
#include <unistd.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "hev-main.h"

#define LOG_TAG "EnpGuardXrayJNI"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" {
typedef void (*enp_log_cb)(int level, const char* msg);

char* CoreStart(const char* configPayload, int tunFd, const char* protectSockName, const char* bootstrapDnsCsv, const char* workDir);
char* CoreStop(void);
int   CoreIsRunning(void);
char* CoreGetStats(void);
void  CoreNotifyNetworkChanged(void);
char* CoreProbeActiveDelay(int unifiedDelay, int timeoutMs);
char* CoreProbeDelay(const char* configPayload, const char* protectSockName, const char* bootstrapDnsCsv, int unifiedDelay, int timeoutMs);
void  CoreSetLogCallback(enp_log_cb cb);
void  CoreFreeString(char* ptr);
}

namespace {

JavaVM* g_jvm = nullptr;
std::mutex g_state_mutex;
std::mutex g_log_mutex;

jobject g_log_receiver = nullptr;
jmethodID g_log_method = nullptr;

// Single-owner native TUN fd (detached from Kotlin ParcelFileDescriptor).
// Verified in upstream hev-socks5-tunnel.c (tunnel_fini): hev-socks5-tunnel NEVER closes
// an externally provided tun_fd, so this JNI layer is the sole closer.
int g_tun_fd = -1;
pthread_t g_hev_thread;
bool g_hev_thread_joinable = false;
std::atomic<bool> g_hev_running{false};
std::string g_hev_config;

// Safely converts arbitrary standard UTF-8 (including 4-byte emoji or malformed bytes)
// into a Java String via UTF-16 NewString(), avoiding ART CheckJNI SIGABRT in NewStringUTF().
jstring utf8_to_jstring(JNIEnv* env, const char* input) {
    if (input == nullptr) return nullptr;
    const auto* bytes = reinterpret_cast<const uint8_t*>(input);
    const size_t len = std::strlen(input);
    std::vector<jchar> utf16;
    utf16.reserve(len);

    size_t i = 0;
    while (i < len) {
        const uint8_t b0 = bytes[i];
        if (b0 < 0x80) {
            utf16.push_back(static_cast<jchar>(b0));
            ++i;
        } else if ((b0 & 0xE0) == 0xC0 && i + 1 < len) {
            const uint8_t b1 = bytes[i + 1];
            if ((b1 & 0xC0) == 0x80) {
                uint32_t cp = ((b0 & 0x1Fu) << 6) | (b1 & 0x3Fu);
                if (cp >= 0x80) {
                    utf16.push_back(static_cast<jchar>(cp));
                    i += 2;
                    continue;
                }
            }
            utf16.push_back(0xFFFD);
            ++i;
        } else if ((b0 & 0xF0) == 0xE0 && i + 2 < len) {
            const uint8_t b1 = bytes[i + 1];
            const uint8_t b2 = bytes[i + 2];
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80) {
                uint32_t cp = ((b0 & 0x0Fu) << 12) | ((b1 & 0x3Fu) << 6) | (b2 & 0x3Fu);
                if (cp >= 0x800 && !(cp >= 0xD800 && cp <= 0xDFFF)) {
                    utf16.push_back(static_cast<jchar>(cp));
                    i += 3;
                    continue;
                }
            }
            utf16.push_back(0xFFFD);
            ++i;
        } else if ((b0 & 0xF8) == 0xF0 && i + 3 < len) {
            const uint8_t b1 = bytes[i + 1];
            const uint8_t b2 = bytes[i + 2];
            const uint8_t b3 = bytes[i + 3];
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
                uint32_t cp = ((b0 & 0x07u) << 18) | ((b1 & 0x3Fu) << 12) |
                              ((b2 & 0x3Fu) << 6) | (b3 & 0x3Fu);
                if (cp >= 0x10000 && cp <= 0x10FFFF) {
                    cp -= 0x10000;
                    utf16.push_back(static_cast<jchar>(0xD800u | (cp >> 10)));
                    utf16.push_back(static_cast<jchar>(0xDC00u | (cp & 0x3FFu)));
                    i += 4;
                    continue;
                }
            }
            utf16.push_back(0xFFFD);
            ++i;
        } else {
            utf16.push_back(0xFFFD);
            ++i;
        }
    }

    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

struct GoStringGuard {
    char* ptr;
    explicit GoStringGuard(char* p) : ptr(p) {}
    ~GoStringGuard() {
        if (ptr != nullptr) {
            CoreFreeString(ptr);
        }
    }
    GoStringGuard(const GoStringGuard&) = delete;
    GoStringGuard& operator=(const GoStringGuard&) = delete;
};

void close_tun_fd_locked() {
    if (g_tun_fd >= 0) {
        close(g_tun_fd);
        g_tun_fd = -1;
    }
}

void clear_log_receiver_locked(JNIEnv* env) {
    // Stop Go from emitting any new log callbacks before deleting the GlobalRef.
    CoreSetLogCallback(nullptr);
    std::lock_guard<std::mutex> log_lock(g_log_mutex);
    if (g_log_receiver != nullptr) {
        env->DeleteGlobalRef(g_log_receiver);
        g_log_receiver = nullptr;
        g_log_method = nullptr;
    }
}

void on_go_log(int level, const char* msg) {
    if (msg == nullptr || g_jvm == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> log_lock(g_log_mutex);
    if (g_log_receiver == nullptr || g_log_method == nullptr) {
        return;
    }

    JNIEnv* env = nullptr;
    jint env_res = g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (env_res == JNI_EDETACHED) {
        if (g_jvm->AttachCurrentThreadAsDaemon(&env, nullptr) != JNI_OK || env == nullptr) {
            return;
        }
    } else if (env_res != JNI_OK || env == nullptr) {
        return;
    }

    jstring jmsg = utf8_to_jstring(env, msg);
    if (jmsg != nullptr) {
        env->CallVoidMethod(g_log_receiver, g_log_method, static_cast<jint>(level), jmsg);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        env->DeleteLocalRef(jmsg);
    }
}

struct HevThreadArgs {
    std::string config_yaml;
    int tun_fd;
};

void* hev_thread_main(void* arg) {
    auto* args = static_cast<HevThreadArgs*>(arg);
    ALOGI("Starting hev-socks5-tunnel on tunFd=%d", args->tun_fd);
    int res = hev_socks5_tunnel_main_from_str(
        reinterpret_cast<const unsigned char*>(args->config_yaml.data()),
        static_cast<unsigned int>(args->config_yaml.size()),
        args->tun_fd
    );
    g_hev_running.store(false);
    ALOGI("hev-socks5-tunnel exited with code %d", res);
    delete args;
    return nullptr;
}

std::string jstring_to_std(JNIEnv* env, jstring s) {
    if (s == nullptr) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (chars == nullptr) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

jstring go_str_to_jstring_and_free(JNIEnv* env, char* raw) {
    if (raw == nullptr) return nullptr;
    GoStringGuard guard(raw);
    return utf8_to_jstring(env, guard.ptr);
}

} // namespace

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_xray_XrayNativeBridge_nativeStart(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jConfigJson,
    jstring jHevConfigYaml,
    jint jTunFd,
    jstring jProtectSockName,
    jstring jBootstrapDnsCsv,
    jstring jWorkDir,
    jobject jLogReceiver
) {
    std::lock_guard<std::mutex> lock(g_state_mutex);

    const int raw_fd = static_cast<int>(jTunFd);
    auto close_raw_on_error = [&]() {
        if (raw_fd >= 0) {
            close(raw_fd);
        }
    };

    if (g_hev_thread_joinable && !g_hev_running.load()) {
        pthread_join(g_hev_thread, nullptr);
        g_hev_thread_joinable = false;
    }

    if (CoreIsRunning() != 0 || g_hev_thread_joinable) {
        close_raw_on_error();
        return utf8_to_jstring(env, "xray worker is already running");
    }

    const std::string config_json = jstring_to_std(env, jConfigJson);
    const std::string hev_yaml = jstring_to_std(env, jHevConfigYaml);
    const std::string protect_sock = jstring_to_std(env, jProtectSockName);
    const std::string bootstrap_dns = jstring_to_std(env, jBootstrapDnsCsv);
    const std::string work_dir = jstring_to_std(env, jWorkDir);

    if (raw_fd < 0) {
        return env->NewStringUTF("invalid detached tunFd (< 0)");
    }
    if (hev_yaml.empty()) {
        close_raw_on_error();
        return env->NewStringUTF("hev-socks5-tunnel YAML config is empty");
    }

    // Install log callback GlobalRef before starting Go core.
    clear_log_receiver_locked(env);
    if (jLogReceiver != nullptr) {
        jclass cls = env->GetObjectClass(jLogReceiver);
        jmethodID mid = cls ? env->GetMethodID(cls, "onNativeLog", "(ILjava/lang/String;)V") : nullptr;
        if (cls != nullptr) env->DeleteLocalRef(cls);
        if (mid != nullptr) {
            std::lock_guard<std::mutex> log_lock(g_log_mutex);
            g_log_receiver = env->NewGlobalRef(jLogReceiver);
            g_log_method = mid;
            CoreSetLogCallback(on_go_log);
        }
    }

    // 1. Start xray-core in-process on loopback SOCKS5.
    char* start_err = CoreStart(
        config_json.c_str(),
        -1,
        protect_sock.c_str(),
        bootstrap_dns.c_str(),
        work_dir.c_str()
    );
    if (start_err != nullptr) {
        clear_log_receiver_locked(env);
        close_raw_on_error();
        return go_str_to_jstring_and_free(env, start_err);
    }

    // 2. Start hev-socks5-tunnel on a dedicated POSIX thread reading from raw_fd.
    g_tun_fd = raw_fd;
    g_hev_running.store(true);
    auto* thread_args = new HevThreadArgs{hev_yaml, g_tun_fd};
    int pt_res = pthread_create(&g_hev_thread, nullptr, hev_thread_main, thread_args);
    if (pt_res != 0) {
        g_hev_running.store(false);
        delete thread_args;
        GoStringGuard stop_guard(CoreStop());
        clear_log_receiver_locked(env);
        close_tun_fd_locked();
        ALOGE("pthread_create for hev-socks5-tunnel failed: %d", pt_res);
        return utf8_to_jstring(env, "failed to spawn hev-socks5-tunnel thread");
    }

    g_hev_thread_joinable = true;
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_xray_XrayNativeBridge_nativeStop(
    JNIEnv* env,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_state_mutex);

    if (g_hev_thread_joinable) {
        hev_socks5_tunnel_quit();
        pthread_join(g_hev_thread, nullptr);
        g_hev_thread_joinable = false;
    }
    g_hev_running.store(false);

    char* stop_err = CoreStop();
    clear_log_receiver_locked(env);

    // Single close point for detached tunFd (hev-socks5-tunnel never closes external tunFd).
    close_tun_fd_locked();

    return go_str_to_jstring_and_free(env, stop_err);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_enpguard_worker_xray_XrayNativeBridge_nativeIsRunning(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return (CoreIsRunning() != 0 && g_hev_thread_joinable && g_hev_running.load()) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_xray_XrayNativeBridge_nativeGetStatsJson(
    JNIEnv* env,
    jobject /*thiz*/
) {
    char* stats = CoreGetStats();
    return go_str_to_jstring_and_free(env, stats);
}

extern "C" JNIEXPORT void JNICALL
Java_org_enpguard_worker_xray_XrayNativeBridge_nativeNotifyNetworkChanged(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    CoreNotifyNetworkChanged();
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_xray_XrayNativeBridge_nativeProbeActiveDelay(
    JNIEnv* env,
    jobject /*thiz*/,
    jboolean jUnifiedDelay,
    jint jTimeoutMs
) {
    char* res = CoreProbeActiveDelay(jUnifiedDelay == JNI_TRUE ? 1 : 0, static_cast<int>(jTimeoutMs));
    return go_str_to_jstring_and_free(env, res);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_xray_XrayNativeBridge_nativeProbeDelay(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jConfigJson,
    jstring jProtectSockName,
    jstring jBootstrapDnsCsv,
    jboolean jUnifiedDelay,
    jint jTimeoutMs
) {
    const std::string config_json = jstring_to_std(env, jConfigJson);
    const std::string protect_sock = jstring_to_std(env, jProtectSockName);
    const std::string bootstrap_dns = jstring_to_std(env, jBootstrapDnsCsv);
    char* res = CoreProbeDelay(
        config_json.c_str(),
        protect_sock.c_str(),
        bootstrap_dns.c_str(),
        jUnifiedDelay == JNI_TRUE ? 1 : 0,
        static_cast<int>(jTimeoutMs)
    );
    return go_str_to_jstring_and_free(env, res);
}
