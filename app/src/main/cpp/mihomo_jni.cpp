#include <jni.h>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

extern "C" {
void MihomoSetProcessResolver(void* resolver);
void MihomoSetSocketProtector(void* protector);
void MihomoUpdateSystemDNS(char* addresses);
int MihomoStart(char* config, char* home, int tun_fd, char* dns_override, char* overrides_json);
int MihomoAttachTun(int tun_fd);
void MihomoStop();
char* MihomoLastError();
char* MihomoVersion();
char* MihomoTraffic();
char* MihomoProxies();
int MihomoSelectProxy(char* group, char* name);
char* MihomoProxyDelay(char* name, char* url, int timeout_ms);
char* MihomoProxyEndpoint(char* name);
char* MihomoValidateDns(char* dns_yaml);
char* MihomoEvaluateScript(char* config, char* script);
char* MihomoGroupOrder();
char* MihomoRules();
char* MihomoRuntimeInfo();
int MihomoSetMode(char* mode);
char* MihomoTrafficByProxy();
char* MihomoConnections();
int MihomoCloseConnections();
int MihomoCloseConnection(char* id);
void MihomoSetTimezoneOffset(int offset_seconds);
}

// Convert UTF-16 code units (from JNI GetStringChars) into standard RFC 3629
// UTF-8. Valid surrogate pairs combine into 4-byte UTF-8 sequences; unpaired
// surrogates are replaced with U+FFFD.
static std::string utf16ToUtf8(const jchar* chars, jsize len) {
    std::string out;
    if (chars == nullptr || len <= 0) {
        return out;
    }
    out.reserve(static_cast<size_t>(len));
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800u && cp <= 0xDBFFu) {
            if (i + 1 < len && chars[i + 1] >= 0xDC00u && chars[i + 1] <= 0xDFFFu) {
                uint32_t low = chars[++i];
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
            } else {
                cp = 0xFFFDu;
            }
        } else if (cp >= 0xDC00u && cp <= 0xDFFFu) {
            cp = 0xFFFDu;
        }

        if (cp <= 0x7Fu) {
            out.push_back(static_cast<char>(cp));
        } else if (cp <= 0x7FFu) {
            out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else if (cp <= 0xFFFFu) {
            out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else {
            out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        }
    }
    return out;
}

// Convert standard RFC 3629 UTF-8 into UTF-16 code units (for JNI NewString).
// Supplementary code points become surrogate pairs; overlong encodings,
// encoded surrogates, and malformed byte sequences are replaced with U+FFFD.
static std::vector<jchar> utf8ToUtf16(const char* utf8) {
    std::vector<jchar> out;
    if (utf8 == nullptr) {
        return out;
    }
    const auto* s = reinterpret_cast<const unsigned char*>(utf8);
    size_t i = 0;
    while (s[i] != 0) {
        unsigned char b0 = s[i];
        uint32_t cp = 0xFFFDu;
        if (b0 < 0x80u) {
            cp = b0;
            i += 1;
        } else if (b0 >= 0xC2u && b0 <= 0xDFu) {
            unsigned char b1 = s[i + 1];
            if ((b1 & 0xC0u) == 0x80u) {
                cp = (static_cast<uint32_t>(b0 & 0x1Fu) << 6) | (b1 & 0x3Fu);
                i += 2;
            } else {
                i += 1;
            }
        } else if (b0 >= 0xE0u && b0 <= 0xEFu) {
            unsigned char b1 = s[i + 1];
            bool b1_ok = (b0 == 0xE0u) ? (b1 >= 0xA0u && b1 <= 0xBFu)
                       : (b0 == 0xEDu) ? (b1 >= 0x80u && b1 <= 0x9Fu)
                                       : ((b1 & 0xC0u) == 0x80u);
            if (b1_ok && (s[i + 2] & 0xC0u) == 0x80u) {
                unsigned char b2 = s[i + 2];
                cp = (static_cast<uint32_t>(b0 & 0x0Fu) << 12) |
                     (static_cast<uint32_t>(b1 & 0x3Fu) << 6) |
                     (b2 & 0x3Fu);
                i += 3;
            } else {
                i += 1;
            }
        } else if (b0 >= 0xF0u && b0 <= 0xF4u) {
            unsigned char b1 = s[i + 1];
            bool b1_ok = (b0 == 0xF0u) ? (b1 >= 0x90u && b1 <= 0xBFu)
                       : (b0 == 0xF4u) ? (b1 >= 0x80u && b1 <= 0x8Fu)
                                       : ((b1 & 0xC0u) == 0x80u);
            if (b1_ok && (s[i + 2] & 0xC0u) == 0x80u && (s[i + 3] & 0xC0u) == 0x80u) {
                unsigned char b2 = s[i + 2];
                unsigned char b3 = s[i + 3];
                cp = (static_cast<uint32_t>(b0 & 0x07u) << 18) |
                     (static_cast<uint32_t>(b1 & 0x3Fu) << 12) |
                     (static_cast<uint32_t>(b2 & 0x3Fu) << 6) |
                     (b3 & 0x3Fu);
                i += 4;
            } else {
                i += 1;
            }
        } else {
            i += 1;
        }

        if (cp <= 0xFFFFu) {
            out.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000u;
            out.push_back(static_cast<jchar>(0xD800u + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00u + (cp & 0x3FFu)));
        }
    }
    return out;
}

// Exception-safe Java String -> standard UTF-8 conversion. Returns false when
// GetStringChars fails (with OutOfMemoryError pending on env) or when the
// string contains an embedded NUL (throwing IllegalArgumentException when
// throw_on_nul is true, since CGO passes C strings to Go). Callers must return
// immediately when this returns false without issuing further JNI calls.
static bool jstringToUtf8(JNIEnv* env, jstring str, std::string& out, bool throw_on_nul = true) {
    if (str == nullptr) {
        out.clear();
        return true;
    }
    const jsize len = env->GetStringLength(str);
    if (len <= 0) {
        out.clear();
        return true;
    }
    const jchar* chars = env->GetStringChars(str, nullptr);
    if (chars == nullptr) {
        return false;
    }
    for (jsize i = 0; i < len; ++i) {
        if (chars[i] == 0) {
            env->ReleaseStringChars(str, chars);
            out.clear();
            if (throw_on_nul) {
                jclass iae = env->FindClass("java/lang/IllegalArgumentException");
                if (iae != nullptr) {
                    env->ThrowNew(iae, "string contains embedded NUL character");
                    env->DeleteLocalRef(iae);
                }
            }
            return false;
        }
    }
    out = utf16ToUtf8(chars, len);
    env->ReleaseStringChars(str, chars);
    return true;
}

// Exception-safe standard UTF-8 -> Java String conversion via NewString.
// Returns nullptr when NewString fails (with OutOfMemoryError pending).
static jstring utf8ToJstring(JNIEnv* env, const char* utf8) {
    static const jchar empty = 0;
    std::vector<jchar> utf16 = utf8ToUtf16(utf8);
    return env->NewString(utf16.empty() ? &empty : utf16.data(), static_cast<jsize>(utf16.size()));
}

static JavaVM* java_vm = nullptr;
static jclass resolver_class = nullptr;
static jmethodID resolve_method = nullptr;

static char* resolvePackage(int protocol, const char* src, int sp, const char* dst, int dp, int uid) {
    JNIEnv* env = nullptr;
    bool attached = false;
    if (java_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (java_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
        attached = true;
    }
    if (!attached && env->ExceptionCheck()) {
        return nullptr;
    }
    char* result = nullptr;
    if (env->PushLocalFrame(8) == JNI_OK) {
        auto source = utf8ToJstring(env, src);
        auto destination = source ? utf8ToJstring(env, dst) : nullptr;
        if (source && destination) {
            auto value = static_cast<jstring>(env->CallStaticObjectMethod(resolver_class, resolve_method,
                protocol, source, sp, destination, dp, uid));
            if (!env->ExceptionCheck() && value) {
                std::string resolved;
                if (jstringToUtf8(env, value, resolved, false)) {
                    result = strdup(resolved.c_str());
                }
            }
        }
        env->PopLocalFrame(nullptr);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (attached) java_vm->DetachCurrentThread();
    return result;
}

static jclass network_class = nullptr;
static jmethodID protect_method = nullptr;
static int protectSocket(int fd) {
    JNIEnv* env = nullptr;
    bool attached = false;
    if (java_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (java_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return 0;
        attached = true;
    }
    if (!attached && env->ExceptionCheck()) {
        return 0;
    }
    bool result = env->CallStaticBooleanMethod(network_class, protect_method, fd);
    if (env->ExceptionCheck()) { env->ExceptionClear(); result = false; }
    if (attached) java_vm->DetachCurrentThread();
    return result ? 1 : 0;
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    auto local = env->FindClass("com/mikubox/mihomo/core/AndroidProcessResolver");
    if (!local) return JNI_ERR;
    jclass res_cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (!res_cls) return JNI_ERR;
    jmethodID res_method = env->GetStaticMethodID(res_cls, "resolve", "(ILjava/lang/String;ILjava/lang/String;II)Ljava/lang/String;");
    if (!res_method) {
        env->DeleteGlobalRef(res_cls);
        return JNI_ERR;
    }
    auto network_local = env->FindClass("com/mikubox/mihomo/core/AndroidNetworkBridge");
    if (!network_local) {
        env->DeleteGlobalRef(res_cls);
        return JNI_ERR;
    }
    jclass net_cls = static_cast<jclass>(env->NewGlobalRef(network_local));
    env->DeleteLocalRef(network_local);
    if (!net_cls) {
        env->DeleteGlobalRef(res_cls);
        return JNI_ERR;
    }
    jmethodID prot_method = env->GetStaticMethodID(net_cls, "protect", "(I)Z");
    if (!prot_method) {
        env->DeleteGlobalRef(net_cls);
        env->DeleteGlobalRef(res_cls);
        return JNI_ERR;
    }
    resolver_class = res_cls;
    resolve_method = res_method;
    network_class = net_cls;
    protect_method = prot_method;
    java_vm = vm;
    MihomoSetSocketProtector(reinterpret_cast<void*>(protectSocket));
    MihomoSetProcessResolver(reinterpret_cast<void*>(resolvePackage));
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeStart(
        JNIEnv* env, jobject /* thiz */, jstring config, jstring home, jint tun_fd,
        jstring dns_override, jstring overrides_json) {
    std::string config_utf8;
    if (!jstringToUtf8(env, config, config_utf8)) return -1;
    std::string home_utf8;
    if (!jstringToUtf8(env, home, home_utf8)) return -1;
    std::string dns_utf8;
    if (!jstringToUtf8(env, dns_override, dns_utf8)) return -1;
    std::string overrides_utf8;
    if (!jstringToUtf8(env, overrides_json, overrides_utf8)) return -1;
    return MihomoStart(
            const_cast<char*>(config_utf8.c_str()), const_cast<char*>(home_utf8.c_str()), tun_fd,
            const_cast<char*>(dns_utf8.c_str()), const_cast<char*>(overrides_utf8.c_str()));
}

extern "C" JNIEXPORT void JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeStop(JNIEnv* /* env */, jobject /* thiz */) {
    MihomoStop();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeAttachTun(JNIEnv* /* env */, jobject /* thiz */, jint fd) {
    return MihomoAttachTun(fd);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeLastError(JNIEnv* env, jobject /* thiz */) {
    char* error = MihomoLastError();
    jstring result = utf8ToJstring(env, error == nullptr ? "" : error);
    std::free(error);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeVersion(JNIEnv* env, jobject /* thiz */) {
    char* version = MihomoVersion();
    jstring result = utf8ToJstring(env, version == nullptr ? "unknown" : version);
    std::free(version);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeTraffic(JNIEnv* env, jobject /* thiz */) {
    char* traffic = MihomoTraffic();
    jstring result = utf8ToJstring(env, traffic == nullptr ? "{}" : traffic);
    std::free(traffic);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeProxies(JNIEnv* env, jobject /* thiz */) {
    char* proxies = MihomoProxies();
    jstring result = utf8ToJstring(env, proxies == nullptr ? "{}" : proxies);
    std::free(proxies);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeSelectProxy(
        JNIEnv* env, jobject /* thiz */, jstring group, jstring name) {
    std::string group_utf8;
    if (!jstringToUtf8(env, group, group_utf8)) return -1;
    std::string name_utf8;
    if (!jstringToUtf8(env, name, name_utf8)) return -1;
    return MihomoSelectProxy(
            const_cast<char*>(group_utf8.c_str()), const_cast<char*>(name_utf8.c_str()));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeProxyDelay(
        JNIEnv* env, jobject /* thiz */, jstring name, jstring url, jint timeout_ms) {
    std::string name_utf8;
    if (!jstringToUtf8(env, name, name_utf8)) return nullptr;
    std::string url_utf8;
    if (!jstringToUtf8(env, url, url_utf8)) return nullptr;
    char* delay = MihomoProxyDelay(
            const_cast<char*>(name_utf8.c_str()), const_cast<char*>(url_utf8.c_str()), timeout_ms);
    jstring result = utf8ToJstring(env, delay == nullptr ? "{\"error\":\"null\"}" : delay);
    std::free(delay);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeValidateDns(
        JNIEnv* env, jobject /* thiz */, jstring dns_yaml) {
    std::string dns_utf8;
    if (!jstringToUtf8(env, dns_yaml, dns_utf8)) return nullptr;
    char* err = MihomoValidateDns(const_cast<char*>(dns_utf8.c_str()));
    jstring result = utf8ToJstring(env, err == nullptr ? "" : err);
    std::free(err);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeGroupOrder(JNIEnv* env, jobject /* thiz */) {
    char* order = MihomoGroupOrder();
    jstring result = utf8ToJstring(env, order == nullptr ? "[]" : order);
    std::free(order);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeRules(JNIEnv* env, jobject /* thiz */) {
    char* rules = MihomoRules();
    jstring result = utf8ToJstring(env, rules == nullptr ? "[]" : rules);
    std::free(rules);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeRuntimeInfo(JNIEnv* env, jobject /* thiz */) {
    char* info = MihomoRuntimeInfo();
    jstring result = utf8ToJstring(env, info == nullptr ? "{}" : info);
    std::free(info);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeSetMode(
        JNIEnv* env, jobject /* thiz */, jstring mode) {
    std::string mode_utf8;
    if (!jstringToUtf8(env, mode, mode_utf8)) return -1;
    return MihomoSetMode(const_cast<char*>(mode_utf8.c_str()));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeTrafficByProxy(JNIEnv* env, jobject /* thiz */) {
    char* traffic = MihomoTrafficByProxy();
    jstring result = utf8ToJstring(env, traffic == nullptr ? "{}" : traffic);
    std::free(traffic);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeConnections(JNIEnv* env, jobject /* thiz */) {
    char* connections = MihomoConnections();
    jstring result = utf8ToJstring(env, connections == nullptr ? "{}" : connections);
    std::free(connections);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeCloseConnections(JNIEnv* /* env */, jobject /* thiz */) {
    return MihomoCloseConnections();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeCloseConnection(
        JNIEnv* env, jobject /* thiz */, jstring id) {
    std::string id_utf8;
    if (!jstringToUtf8(env, id, id_utf8)) return -1;
    return MihomoCloseConnection(const_cast<char*>(id_utf8.c_str()));
}

extern "C" JNIEXPORT void JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeUpdateSystemDns(JNIEnv* env, jobject, jstring addresses) {
    std::string value;
    if (!jstringToUtf8(env, addresses, value)) return;
    MihomoUpdateSystemDNS(const_cast<char*>(value.c_str()));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeEvaluateScript(JNIEnv* env, jobject, jstring config, jstring script) {
    std::string config_utf8;
    if (!jstringToUtf8(env, config, config_utf8)) return nullptr;
    std::string script_utf8;
    if (!jstringToUtf8(env, script, script_utf8)) return nullptr;
    char* result = MihomoEvaluateScript(
            const_cast<char*>(config_utf8.c_str()), const_cast<char*>(script_utf8.c_str()));
    jstring out = utf8ToJstring(env, result ? result : "{}");
    std::free(result);
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeProxyEndpoint(
        JNIEnv* env, jobject, jstring name) {
    std::string name_utf8;
    if (!jstringToUtf8(env, name, name_utf8)) return nullptr;
    char* value = MihomoProxyEndpoint(const_cast<char*>(name_utf8.c_str()));
    jstring result = utf8ToJstring(env, value ? value : "{}");
    std::free(value);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_mikubox_mihomo_core_MihomoCore_nativeSetTimezoneOffset(
        JNIEnv* /* env */, jobject /* thiz */, jint offset_seconds) {
    MihomoSetTimezoneOffset(offset_seconds);
}
