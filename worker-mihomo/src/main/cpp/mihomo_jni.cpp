// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>
#include <android/log.h>
#include <unistd.h>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "EnpGuardMihomoJNI"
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

void clear_log_receiver_locked(JNIEnv* env) {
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

// Ownership contract (zero double-close):
// Kotlin calls tunFd.detachFd() and passes raw fd here. Ownership transfers directly into
// Go CoreStart -> sing-tun NativeTun (os.NewFile), which closes it ONCE on CoreStop()
// (or CoreStart closes it itself if config parsing fails before ApplyConfig).
// Therefore this JNI layer NEVER calls close(jTunFd) after invoking CoreStart.
extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_mihomo_MihomoNativeBridge_nativeStart(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jConfigYaml,
    jint jTunFd,
    jstring jProtectSockName,
    jstring jBootstrapDnsCsv,
    jstring jWorkDir,
    jobject jLogReceiver
) {
    std::lock_guard<std::mutex> lock(g_state_mutex);

    const int raw_fd = static_cast<int>(jTunFd);
    if (CoreIsRunning() != 0) {
        if (raw_fd >= 0) {
            close(raw_fd);
        }
        return utf8_to_jstring(env, "mihomo core is already running");
    }

    const std::string config_yaml = jstring_to_std(env, jConfigYaml);
    const std::string protect_sock = jstring_to_std(env, jProtectSockName);
    const std::string bootstrap_dns = jstring_to_std(env, jBootstrapDnsCsv);
    const std::string work_dir = jstring_to_std(env, jWorkDir);

    if (raw_fd < 0) {
        return utf8_to_jstring(env, "invalid detached tunFd (< 0)");
    }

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

    char* start_err = CoreStart(
        config_yaml.c_str(),
        raw_fd,
        protect_sock.c_str(),
        bootstrap_dns.c_str(),
        work_dir.c_str()
    );
    if (start_err != nullptr) {
        clear_log_receiver_locked(env);
        return go_str_to_jstring_and_free(env, start_err);
    }

    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_mihomo_MihomoNativeBridge_nativeStop(
    JNIEnv* env,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    char* stop_err = CoreStop();
    clear_log_receiver_locked(env);
    return go_str_to_jstring_and_free(env, stop_err);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_enpguard_worker_mihomo_MihomoNativeBridge_nativeIsRunning(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return (CoreIsRunning() != 0) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_mihomo_MihomoNativeBridge_nativeGetStatsJson(
    JNIEnv* env,
    jobject /*thiz*/
) {
    char* stats = CoreGetStats();
    return go_str_to_jstring_and_free(env, stats);
}

extern "C" JNIEXPORT void JNICALL
Java_org_enpguard_worker_mihomo_MihomoNativeBridge_nativeNotifyNetworkChanged(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    CoreNotifyNetworkChanged();
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_mihomo_MihomoNativeBridge_nativeProbeActiveDelay(
    JNIEnv* env,
    jobject /*thiz*/,
    jboolean jUnifiedDelay,
    jint jTimeoutMs
) {
    char* res = CoreProbeActiveDelay(jUnifiedDelay == JNI_TRUE ? 1 : 0, static_cast<int>(jTimeoutMs));
    return go_str_to_jstring_and_free(env, res);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_enpguard_worker_mihomo_MihomoNativeBridge_nativeProbeDelay(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jConfigYaml,
    jstring jProtectSockName,
    jstring jBootstrapDnsCsv,
    jboolean jUnifiedDelay,
    jint jTimeoutMs
) {
    const std::string config_yaml = jstring_to_std(env, jConfigYaml);
    const std::string protect_sock = jstring_to_std(env, jProtectSockName);
    const std::string bootstrap_dns = jstring_to_std(env, jBootstrapDnsCsv);
    char* res = CoreProbeDelay(
        config_yaml.c_str(),
        protect_sock.c_str(),
        bootstrap_dns.c_str(),
        jUnifiedDelay == JNI_TRUE ? 1 : 0,
        static_cast<int>(jTimeoutMs)
    );
    return go_str_to_jstring_and_free(env, res);
}
