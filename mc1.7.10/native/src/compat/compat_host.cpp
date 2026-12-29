// Compatibility host: legacy-name bridge for overlay modules (JNI lookup fallback + JVMTI
// class-file translation) so overlays written against obfuscated/MCP names work on the Fabric/Ornithe runtime.
#include <jni.h>
#include <jvmti.h>

#include <windows.h>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace {

    void logLine(const char *fmt, ...) {
        char body[1024];
        va_list ap;
        va_start(ap, fmt);
        vsnprintf(body, sizeof body, fmt, ap);
        va_end(ap);
        char line[1200];
        int n = snprintf(line, sizeof line, "[compat] %s\r\n", body);
        if (n <= 0) return;
        OutputDebugStringA(line);
        wchar_t temp[320];
        DWORD len = GetTempPathW(300, temp);
        if (len && len < 300) {
            const wchar_t name[] = L"astatine-compat.log";
            for (int i = 0; i <= 20 && (int)len + i < 320; i++) temp[len + i] = name[i];
            HANDLE f = CreateFileW(temp, FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
            if (f != INVALID_HANDLE_VALUE) {
                DWORD written = 0;
                WriteFile(f, line, (DWORD)n, &written, nullptr);
                CloseHandle(f);
            }
        }
    }

    JNINativeInterface_ g_orig{};
    bool g_jniPatched = false;
    bool g_legacyActive = false; // a legacy-name JNI lookup needed the fallback
    JavaVM *g_vm = nullptr;
    jclass g_nativeClass = nullptr;
    jmethodID mResolveClass = nullptr;
    jmethodID mResolveMember = nullptr;
    jmethodID mToLegacy = nullptr;
    jmethodID mToRuntime = nullptr;
    jmethodID mPreFix = nullptr;
    jmethodID mVariant = nullptr;
    jmethodID mUnwrapLoader = nullptr;

    jvmtiEnv *g_preEnv = nullptr;
    jvmtiEnv *g_postEnv = nullptr;
    bool g_inGetEnv = false;
    thread_local std::vector<int> t_translated;
    long g_seq = 0; // per class-file-hook pair: 0 = not translated, else variant + 1

    typedef jint (JNICALL *GetEnvFunction)(JavaVM *, void **, jint);
    GetEnvFunction g_origVmGetEnv = nullptr;

    jclass g_glBridge = nullptr;
    wchar_t g_proxyPath[1024]{};
    bool g_proxyTried = false;
    HMODULE g_proxyModule = nullptr;
    void *g_proxyWgl = nullptr;
    void *g_wglStub = nullptr; // jump to the proxy's wglGetProcAddress, allocated inside system opengl32's 32-bit RVA window
    void *g_dllNotifyCookie = nullptr;

    // ---- Java upcalls ----

    std::string readString(JNIEnv *env, jstring value) {
        if (!value) return {};
        const char *chars = env->GetStringUTFChars(value, nullptr);
        std::string text = chars ? chars : "";
        if (chars) env->ReleaseStringUTFChars(value, chars);
        return text;
    }

    void clearJavaException(JNIEnv *env) {
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
    }

    std::string mapClassName(JNIEnv *env, const char *name) {
        jstring input = env->NewStringUTF(name);
        jstring mapped = (jstring) env->CallStaticObjectMethod(g_nativeClass, mResolveClass, input);
        std::string out;
        if (env->ExceptionCheck()) {
            clearJavaException(env);
        } else if (mapped) {
            out = readString(env, mapped);
        }
        if (mapped) env->DeleteLocalRef(mapped);
        env->DeleteLocalRef(input);
        return out;
    }

    jobjectArray resolveMember(JNIEnv *env, jclass owner, const char *name, const char *desc, jboolean method) {
        jstring jname = env->NewStringUTF(name);
        jstring jdesc = env->NewStringUTF(desc);
        jobjectArray res = (jobjectArray) env->CallStaticObjectMethod(g_nativeClass, mResolveMember, (jobject) owner, jname, jdesc, method);
        if (env->ExceptionCheck()) {
            clearJavaException(env);
            res = nullptr;
        }
        env->DeleteLocalRef(jname);
        env->DeleteLocalRef(jdesc);
        return res;
    }

    int currentVariant(JNIEnv *env) {
        jint v = env->CallStaticIntMethod(g_nativeClass, mVariant);
        if (env->ExceptionCheck()) clearJavaException(env);
        return (int) v;
    }

    jbyteArray translateCall(JNIEnv *env, jmethodID method, const char *name, const unsigned char *data, jint len, int variant) {
        jstring jname = env->NewStringUTF(name);
        jbyteArray input = env->NewByteArray(len);
        env->SetByteArrayRegion(input, 0, len, (const jbyte *) data);
        jbyteArray out = (jbyteArray) env->CallStaticObjectMethod(g_nativeClass, method, jname, input, (jint) variant);
        if (env->ExceptionCheck()) {
            clearJavaException(env);
            out = nullptr;
        }
        env->DeleteLocalRef(jname);
        env->DeleteLocalRef(input);
        return out;
    }

    // ---- JNI table fallbacks ----

    jclass JNICALL hookedDefineClass(JNIEnv *env, const char *name, jobject loader, const jbyte *buf, jsize len) {
        jobject real = loader;
        if (loader && mUnwrapLoader) {
            jobject unwrapped = env->CallStaticObjectMethod(g_nativeClass, mUnwrapLoader, loader);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            } else if (unwrapped) {
                real = unwrapped;
            }
        }
        jclass cls = g_orig.DefineClass(env, name, real, buf, len);
        if (real != loader) env->DeleteLocalRef(real);
        return cls;
    }

    void markLegacyActive(const char *kind, const char *name) {
        if (!g_legacyActive) {
            logLine("legacy namespace activated: %s %s", kind, name ? name : "?");
        }
        g_legacyActive = true;
    }

    jclass JNICALL hookedFindClass(JNIEnv *env, const char *name) {
        jclass cls = g_orig.FindClass(env, name);
        if (cls) return cls;
        if (env->ExceptionCheck()) env->ExceptionClear();
        std::string mapped = mapClassName(env, name);
        if (mapped.empty() || mapped == name) {
            return g_orig.FindClass(env, name);
        }
        cls = g_orig.FindClass(env, mapped.c_str());
        if (!cls) {
            logLine("FindClass fallback failed: %s -> %s", name, mapped.c_str());
        } else {
            markLegacyActive("class", name);
        }
        return cls;
    }

    jmethodID resolveAndLookupMethod(JNIEnv *env, jclass cls, const char *name, const char *sig, jboolean isStatic) {
        jobjectArray res = resolveMember(env, cls, name, sig, JNI_TRUE);
        if (!res) return nullptr;
        jstring n = (jstring) env->GetObjectArrayElement(res, 0);
        jstring d = (jstring) env->GetObjectArrayElement(res, 1);
        std::string mappedName = readString(env, n);
        std::string mappedSig = readString(env, d);
        env->DeleteLocalRef(n);
        env->DeleteLocalRef(d);
        env->DeleteLocalRef(res);
        if (mappedName.empty()) return nullptr;
        jmethodID id = isStatic ? g_orig.GetStaticMethodID(env, cls, mappedName.c_str(), mappedSig.c_str())
                                : g_orig.GetMethodID(env, cls, mappedName.c_str(), mappedSig.c_str());
        if (id) markLegacyActive("method", name);
        return id;
    }

    jfieldID resolveAndLookupField(JNIEnv *env, jclass cls, const char *name, const char *sig, jboolean isStatic) {
        jobjectArray res = resolveMember(env, cls, name, sig, JNI_FALSE);
        if (!res) return nullptr;
        jstring n = (jstring) env->GetObjectArrayElement(res, 0);
        jstring d = (jstring) env->GetObjectArrayElement(res, 1);
        std::string mappedName = readString(env, n);
        std::string mappedSig = readString(env, d);
        env->DeleteLocalRef(n);
        env->DeleteLocalRef(d);
        env->DeleteLocalRef(res);
        if (mappedName.empty()) return nullptr;
        jfieldID id = isStatic ? g_orig.GetStaticFieldID(env, cls, mappedName.c_str(), mappedSig.c_str())
                               : g_orig.GetFieldID(env, cls, mappedName.c_str(), mappedSig.c_str());
        if (id) markLegacyActive("field", name);
        return id;
    }

    jmethodID JNICALL hookedGetMethodID(JNIEnv *env, jclass cls, const char *name, const char *sig) {
        jmethodID id = g_orig.GetMethodID(env, cls, name, sig);
        if (id) return id;
        if (env->ExceptionCheck()) env->ExceptionClear();
        id = resolveAndLookupMethod(env, cls, name, sig, JNI_FALSE);
        if (id) return id;
        return g_orig.GetMethodID(env, cls, name, sig);
    }

    jmethodID JNICALL hookedGetStaticMethodID(JNIEnv *env, jclass cls, const char *name, const char *sig) {
        jmethodID id = g_orig.GetStaticMethodID(env, cls, name, sig);
        if (id) return id;
        if (env->ExceptionCheck()) env->ExceptionClear();
        id = resolveAndLookupMethod(env, cls, name, sig, JNI_TRUE);
        if (id) return id;
        return g_orig.GetStaticMethodID(env, cls, name, sig);
    }

    jfieldID JNICALL hookedGetFieldID(JNIEnv *env, jclass cls, const char *name, const char *sig) {
        jfieldID id = g_orig.GetFieldID(env, cls, name, sig);
        if (id) return id;
        if (env->ExceptionCheck()) env->ExceptionClear();
        id = resolveAndLookupField(env, cls, name, sig, JNI_FALSE);
        if (id) return id;
        return g_orig.GetFieldID(env, cls, name, sig);
    }

    jfieldID JNICALL hookedGetStaticFieldID(JNIEnv *env, jclass cls, const char *name, const char *sig) {
        jfieldID id = g_orig.GetStaticFieldID(env, cls, name, sig);
        if (id) return id;
        if (env->ExceptionCheck()) env->ExceptionClear();
        id = resolveAndLookupField(env, cls, name, sig, JNI_TRUE);
        if (id) return id;
        return g_orig.GetStaticFieldID(env, cls, name, sig);
    }

    bool installJniFallback(JNIEnv *env) {
        if (g_jniPatched) return true;
        const JNINativeInterface_ *live = *reinterpret_cast<const JNINativeInterface_ *const *>(env);
        if (!live) return false;
        g_orig = *live;
        DWORD old = 0;
        if (!VirtualProtect((void *) live, sizeof(JNINativeInterface_), PAGE_READWRITE, &old)) {
            logLine("VirtualProtect JNI table failed: %lu", GetLastError());
            return false;
        }
        JNINativeInterface_ *writable = const_cast<JNINativeInterface_ *>(live);
        writable->FindClass = hookedFindClass;
        writable->DefineClass = hookedDefineClass;
        writable->GetMethodID = hookedGetMethodID;
        writable->GetStaticMethodID = hookedGetStaticMethodID;
        writable->GetFieldID = hookedGetFieldID;
        writable->GetStaticFieldID = hookedGetStaticFieldID;
        VirtualProtect((void *) live, sizeof(JNINativeInterface_), old, &old);
        g_jniPatched = true;
        logLine("JNI lookup fallback installed");
        return true;
    }

    // ---- JVMTI class-file translation ----

    void JNICALL classFileHookPre(jvmtiEnv *jvmti, JNIEnv *env, jclass redefined, jobject loader, const char *name,
                                  jobject pd, jint len, const unsigned char *data, jint *newLen, unsigned char **newData) {
        if (!redefined || !name) return;
        if (!g_legacyActive) {
            // Overlay code that resolves classes and members by runtime names works on the runtime bytes directly;
            // luka's own mixin redirects are put back for it (the overlay cannot know about those helpers).
            jbyteArray fixed = mPreFix ? translateCall(env, mPreFix, name, data, len, 0) : nullptr;
            if (!fixed) {
                t_translated.push_back(0);
                return;
            }
            jsize outLen = env->GetArrayLength(fixed);
            unsigned char *mem = nullptr;
            if (jvmti->Allocate(outLen, &mem) != JVMTI_ERROR_NONE || !mem) {
                env->DeleteLocalRef(fixed);
                t_translated.push_back(0);
                return;
            }
            env->GetByteArrayRegion(fixed, 0, outLen, (jbyte *) mem);
            env->DeleteLocalRef(fixed);
            *newData = mem;
            *newLen = outLen;
            t_translated.push_back(0);
            return;
        }
        int variant = currentVariant(env);
        jbyteArray out = translateCall(env, mToLegacy, name, data, len, variant);
        if (!out) {
            t_translated.push_back(0);
            return;
        }
        jsize outLen = env->GetArrayLength(out);
        unsigned char *mem = nullptr;
        if (jvmti->Allocate(outLen, &mem) != JVMTI_ERROR_NONE || !mem) {
            env->DeleteLocalRef(out);
            t_translated.push_back(0);
            return;
        }
        env->GetByteArrayRegion(out, 0, outLen, (jbyte *) mem);
        env->DeleteLocalRef(out);
        *newData = mem;
        *newLen = outLen;
        t_translated.push_back(variant + 1);
        logLine("pre[%ld] %s in=%d -> legacy variant=%d out=%d", (long)++g_seq, name, (int) len, variant, (int) outLen);
    }

    void JNICALL classFileHookPost(jvmtiEnv *jvmti, JNIEnv *env, jclass redefined, jobject loader, const char *name,
                                   jobject pd, jint len, const unsigned char *data, jint *newLen, unsigned char **newData) {
        if (!redefined || !name) return;
        if (t_translated.empty()) return;
        int state = t_translated.back();
        t_translated.pop_back();
        if (state == 0) return;
        int variant = state - 1;
        jbyteArray out = translateCall(env, mToRuntime, name, data, len, variant);
        if (!out) return;
        jsize outLen = env->GetArrayLength(out);
        unsigned char *mem = nullptr;
        if (jvmti->Allocate(outLen, &mem) != JVMTI_ERROR_NONE || !mem) {
            env->DeleteLocalRef(out);
            return;
        }
        env->GetByteArrayRegion(out, 0, outLen, (jbyte *) mem);
        env->DeleteLocalRef(out);
        *newData = mem;
        *newLen = outLen;
        logLine("post[%ld] %s in=%d <- runtime out=%d", (long)++g_seq, name, (int) len, (int) outLen);
    }

    bool initJvmtiEnv(jvmtiEnv *jvmti) {
        jvmtiCapabilities caps{};
        caps.can_retransform_classes = 1;
        if (jvmti->AddCapabilities(&caps) != JVMTI_ERROR_NONE) {
            logLine("AddCapabilities failed");
            return false;
        }
        jvmtiEventCallbacks cb{};
        cb.ClassFileLoadHook = jvmti == g_preEnv ? classFileHookPre : classFileHookPost;
        if (jvmti->SetEventCallbacks(&cb, sizeof cb) != JVMTI_ERROR_NONE) {
            logLine("SetEventCallbacks failed");
            return false;
        }
        if (jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr) != JVMTI_ERROR_NONE) {
            logLine("SetEventNotificationMode failed");
            return false;
        }
        return true;
    }

    void disarmEnv(jvmtiEnv *jvmti) {
        if (!jvmti) return;
        jvmti->SetEventNotificationMode(JVMTI_DISABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
        jvmtiEventCallbacks empty{};
        jvmti->SetEventCallbacks(&empty, sizeof empty);
    }

    void createPostEnv(JavaVM *vm, jint version) {
        if (g_inGetEnv) return;
        g_inGetEnv = true;
        if (g_postEnv) {
            disarmEnv(g_postEnv);
            g_postEnv = nullptr;
        }
        jvmtiEnv *jvmti = nullptr;
        jint err = g_origVmGetEnv(vm, (void **) &jvmti, version);
        if (err == JNI_OK && jvmti) {
            g_postEnv = jvmti;
            if (initJvmtiEnv(jvmti)) {
                logLine("post JVMTI env created");
            } else {
                g_postEnv = nullptr;
            }
        } else {
            logLine("post JVMTI env GetEnv failed: %d", (int) err);
        }
        g_inGetEnv = false;
    }

    jint JNICALL hookedVmGetEnv(JavaVM *vm, void **penv, jint version) {
        jint result = g_origVmGetEnv(vm, penv, version);
        if (result == JNI_OK && penv && *penv && version >= 0x30010000 && version <= 0x3002FFFF) {
            if (!g_inGetEnv) createPostEnv(vm, version);
        }
        return result;
    }

    void installPostEnvHook(JavaVM *vm) {
        if (g_origVmGetEnv) return;
        const JNIInvokeInterface_ *table = vm->functions;
        if (!table) return;
        DWORD old = 0;
        if (!VirtualProtect((void *) table, sizeof(JNIInvokeInterface_), PAGE_READWRITE, &old)) {
            logLine("VirtualProtect JavaVM table failed: %lu", GetLastError());
            return;
        }
        JNIInvokeInterface_ *writable = const_cast<JNIInvokeInterface_ *>(table);
        g_origVmGetEnv = table->GetEnv;
        writable->GetEnv = hookedVmGetEnv;
        VirtualProtect((void *) table, sizeof(JNIInvokeInterface_), old, &old);
        logLine("JavaVM GetEnv hook installed");
    }

    // If the real opengl32 was already loaded before our proxy, GetModuleHandle("opengl32") keeps returning it.
    // Point that module's wglGetProcAddress export at the proxy's own so overlays resolve the host's entry points.
    // The export table stores a 32-bit RVA, so when the proxy sits below the system module (or more than 4 GB above
    // it) a small absolute-jump stub is allocated inside the system module's reachable window and the RVA points there.
    bool pointSystemWglAtProxy(HMODULE systemGl) {
        if (!systemGl || systemGl == g_proxyModule || !g_proxyWgl) return false;
        auto *base = reinterpret_cast<unsigned char *>(systemGl);
        auto *dos = reinterpret_cast<IMAGE_DOS_HEADER *>(base);
        if (dos->e_magic != IMAGE_DOS_SIGNATURE) return false;
        auto *nt = reinterpret_cast<IMAGE_NT_HEADERS *>(base + dos->e_lfanew);
        if (nt->Signature != IMAGE_NT_SIGNATURE) return false;
        IMAGE_DATA_DIRECTORY dir = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT];
        if (!dir.VirtualAddress || !dir.Size) return false;
        auto *exports = reinterpret_cast<IMAGE_EXPORT_DIRECTORY *>(base + dir.VirtualAddress);
        auto *names = reinterpret_cast<DWORD *>(base + exports->AddressOfNames);
        auto *functions = reinterpret_cast<DWORD *>(base + exports->AddressOfFunctions);
        auto *ordinals = reinterpret_cast<WORD *>(base + exports->AddressOfNameOrdinals);
        auto distance = [base](void *target) -> intptr_t {
            uintptr_t a = reinterpret_cast<uintptr_t>(base);
            uintptr_t t = reinterpret_cast<uintptr_t>(target);
            return t > a && t - a <= 0xFFFFFFFFull ? static_cast<intptr_t>(t - a) : -1;
        };
        DWORD delta = static_cast<DWORD>(distance(g_proxyWgl));
        if (delta == static_cast<DWORD>(-1)) {
            if (!g_wglStub) {
                for (uintptr_t offset = 0x100000; offset < 0xC0000000ull; offset += 0x100000) {
                    void *candidate = base + offset;
                    void *memory = VirtualAlloc(candidate, 4096, MEM_RESERVE | MEM_COMMIT, PAGE_EXECUTE_READWRITE);
                    if (memory) {
                        unsigned char *stub = reinterpret_cast<unsigned char *>(memory);
                        // mov rax, imm64; jmp rax
                        stub[0] = 0x48; stub[1] = 0xB8;
                        uintptr_t target = reinterpret_cast<uintptr_t>(g_proxyWgl);
                        std::memcpy(stub + 2, &target, sizeof target);
                        stub[10] = 0xFF; stub[11] = 0xE0;
                        FlushInstructionCache(GetCurrentProcess(), stub, 12);
                        g_wglStub = memory;
                        break;
                    }
                }
            }
            delta = static_cast<DWORD>(distance(g_wglStub));
            if (delta == static_cast<DWORD>(-1)) return false;
        }
        for (DWORD i = 0; i < exports->NumberOfNames; i++) {
            const char *name = reinterpret_cast<const char *>(base + names[i]);
            if (std::strcmp(name, "wglGetProcAddress") != 0) continue;
            DWORD index = ordinals[i];
            DWORD old = 0;
            if (VirtualProtect(&functions[index], sizeof(DWORD), PAGE_READWRITE, &old)) {
                functions[index] = delta;
                VirtualProtect(&functions[index], sizeof(DWORD), old, &old);
                logLine("system opengl32 wglGetProcAddress redirected to proxy");
                return true;
            }
            return false;
        }
        return false;
    }

    // The game can load the real opengl32.dll any time after our proxy (a mod's own GL loader does dlopen it), so
    // watch module loads and patch that module's wglGetProcAddress export the moment it appears.
    typedef VOID (NTAPI *LdrDllNotification)(ULONG, const void *, void *);
    typedef LONG (NTAPI *LdrRegisterDllNotification)(ULONG, LdrDllNotification, void *, void **);
    struct DllUnicodeString {
        USHORT Length;
        USHORT MaximumLength;
        const wchar_t *Buffer;
    };
    struct DllNotifyData {
        ULONG Flags;
        const DllUnicodeString *FullDllName;
        const DllUnicodeString *BaseDllName;
        PVOID DllBase;
        ULONG SizeOfImage;
    };
    VOID NTAPI onDllNotification(ULONG reason, const void *data, void *) {
        if (reason != 1 || !data || !g_proxyWgl) return;
        const auto *loaded = reinterpret_cast<const DllNotifyData *>(data);
        const DllUnicodeString *name = loaded->BaseDllName;
        if (!name || !name->Buffer || name->Length != 12 * sizeof(wchar_t)) return;
        static const wchar_t target[] = L"opengl32.dll";
        for (int i = 0; i < 12; i++) {
            wchar_t a = name->Buffer[i], b = target[i];
            if (a >= L'A' && a <= L'Z') a += 32;
            if (b >= L'A' && b <= L'Z') b += 32;
            if (a != b) return;
        }
        pointSystemWglAtProxy(reinterpret_cast<HMODULE>(loaded->DllBase));
    }
    void watchSystemGl() {
        HMODULE ntdll = GetModuleHandleW(L"ntdll.dll");
        if (!ntdll || g_dllNotifyCookie) return;
        auto reg = reinterpret_cast<LdrRegisterDllNotification>(
                GetProcAddress(ntdll, "LdrRegisterDllNotification"));
        if (reg) reg(0, &onDllNotification, nullptr, &g_dllNotifyCookie);
    }

    void loadGlProxy(JavaVM *vm) {
        if (g_proxyTried || !g_glBridge || !g_proxyPath[0]) return;
        g_proxyTried = true;
        JNIEnv *env = nullptr;
        jint result = g_origVmGetEnv ? g_origVmGetEnv(vm, (void **) &env, JNI_VERSION_1_8) : JNI_EDETACHED;
        if (result != JNI_OK || !env) {
            if (vm->AttachCurrentThreadAsDaemon((void **) &env, nullptr) != JNI_OK || !env) {
                logLine("opengl32 proxy attach failed: %d", (int) result);
                return;
            }
        }
        HMODULE existing = GetModuleHandleW(L"opengl32.dll");
        HMODULE proxy = LoadLibraryW(g_proxyPath);
        if (proxy) {
            auto attach = (void (*)(JavaVM *, JNIEnv *, jclass)) GetProcAddress(proxy, "astatineGlAttach");
            if (attach) attach(vm, env, g_glBridge);
            g_proxyModule = proxy;
            g_proxyWgl = GetProcAddress(proxy, "wglGetProcAddress");
            if (existing && existing != proxy) pointSystemWglAtProxy(existing);
            watchSystemGl();
            logLine("opengl32 proxy loaded %p", proxy);
        } else {
            logLine("opengl32 proxy LoadLibrary failed: %lu (%ls)", GetLastError(), g_proxyPath);
        }
    }

    bool installPreEnv(JavaVM *vm) {
        jvmtiEnv *jvmti = nullptr;
        jint err = vm->GetEnv((void **) &jvmti, JVMTI_VERSION_1_2);
        if (err != JNI_OK || !jvmti) {
            logLine("pre JVMTI GetEnv failed: %d", (int) err);
            return false;
        }
        g_preEnv = jvmti;
        if (!initJvmtiEnv(jvmti)) return false;
        logLine("pre JVMTI env created");
        return true;
    }

} // namespace

extern "C" JNIEXPORT void JNICALL Java_yt_ren_astatine_compat_host_NativeCompat_install(JNIEnv *env, jclass) {
    if (g_preEnv) return;
    if (env->GetJavaVM(&g_vm) != JNI_OK || !g_vm) {
        logLine("GetJavaVM failed");
        return;
    }
    jclass local = env->FindClass("yt/ren/astatine/compat/host/NativeCompat");
    if (!local) {
        clearJavaException(env);
        logLine("NativeCompat class not found");
        return;
    }
    g_nativeClass = (jclass) env->NewGlobalRef(local);
    env->DeleteLocalRef(local);
    mResolveClass = env->GetStaticMethodID(g_nativeClass, "resolveClass", "(Ljava/lang/String;)Ljava/lang/String;");
    mResolveMember = env->GetStaticMethodID(g_nativeClass, "resolveMember", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Z)[Ljava/lang/String;");
    mToLegacy = env->GetStaticMethodID(g_nativeClass, "toLegacy", "(Ljava/lang/String;[BI)[B");
    mToRuntime = env->GetStaticMethodID(g_nativeClass, "toRuntime", "(Ljava/lang/String;[BI)[B");
    mPreFix = env->GetStaticMethodID(g_nativeClass, "preFix", "(Ljava/lang/String;[BI)[B");
    mVariant = env->GetStaticMethodID(g_nativeClass, "variant", "()I");
    mUnwrapLoader = env->GetStaticMethodID(g_nativeClass, "unwrapLoader", "(Ljava/lang/Object;)Ljava/lang/Object;");
    if (env->ExceptionCheck() || !mResolveClass || !mResolveMember || !mToLegacy || !mToRuntime || !mVariant || !mUnwrapLoader) {
        clearJavaException(env);
        logLine("NativeCompat method lookup failed");
        return;
    }
    jclass glBridge = env->FindClass("yt/ren/astatine/compat/host/GlBridge");
    if (glBridge) {
        g_glBridge = (jclass) env->NewGlobalRef(glBridge);
        HMODULE self = nullptr;
        GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                           (LPCWSTR) &Java_yt_ren_astatine_compat_host_NativeCompat_install, &self);
        if (self && GetModuleFileNameW(self, g_proxyPath, 1024)) {
            wchar_t *slash = wcsrchr(g_proxyPath, L'\\');
            if (slash) { wcscpy_s(slash + 1, (sizeof(g_proxyPath) / sizeof(g_proxyPath[0])) - (slash + 1 - g_proxyPath), L"opengl32.dll"); }
        }
        env->DeleteLocalRef(glBridge);
    } else {
        clearJavaException(env);
        logLine("GlBridge class not found");
    }
    installPreEnv(g_vm);
    installJniFallback(env);
    installPostEnvHook(g_vm);
    logLine("host native install done");
}

extern "C" void astatineLoadProxyFromRenderer() {
    if (g_vm) loadGlProxy(g_vm);
}
