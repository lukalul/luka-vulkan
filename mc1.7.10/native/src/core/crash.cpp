#include "core/crash.h"

#include <algorithm>
#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <exception>
#include <csignal>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#else
#include <fcntl.h>
#include <pthread.h>
#include <unistd.h>
#include <time.h>
#endif

namespace at::crash {
    namespace {
        constexpr const char *FILE_NAME = "luka-vulkan-crash.txt";
        constexpr unsigned RING = 64;

        struct Entry {
            const char *what;
            long long a, b, c, d;
            const char *thread;
            unsigned long threadId;
            unsigned long long ticks;
        };

        Entry ring[RING];
        std::atomic<unsigned> ringNext{0};
        std::atomic<unsigned> renderOpcode{0};
        std::atomic<bool> installed{false};
        std::atomic<bool> writing{false};
        // 0: nothing written, 1: only a first-chance exception written, 2: a fatal report written
        std::atomic<int> written{0};
        std::atomic<int> firstChanceWrites{0};
        thread_local const char *threadName = nullptr;
        thread_local bool inHandler = false;

        char deviceName[256] = "(not selected yet)";
        char driverText[160] = "?";
        unsigned deviceVendor = 0, deviceIdValue = 0, driverRaw = 0, apiRaw = 0;
        char lastStep[128] = "(none)";
        const char *lastStepState = "";
        char report[48 * 1024];
        std::size_t reportLength = 0;

        unsigned long currentThreadId() {
#ifdef _WIN32
            return GetCurrentThreadId();
#else
            return static_cast<unsigned long>(pthread_self());
#endif
        }

        unsigned long long ticksNow() {
#ifdef _WIN32
            return GetTickCount64();
#else
            timespec now{};
            clock_gettime(CLOCK_MONOTONIC, &now);
            return static_cast<unsigned long long>(now.tv_sec) * 1000ull + static_cast<unsigned long long>(now.tv_nsec / 1000000);
#endif
        }

        void append(const char *pattern, ...) {
            if (reportLength >= sizeof(report) - 1) return;
            va_list args;
            va_start(args, pattern);
            int count = std::vsnprintf(report + reportLength, sizeof(report) - reportLength, pattern, args);
            va_end(args);
            if (count > 0) reportLength = std::min(reportLength + static_cast<std::size_t>(count), sizeof(report) - 1);
        }

        void copyText(char *out, std::size_t size, const char *text) {
            if (!text) text = "";
            std::size_t length = std::strlen(text);
            if (length >= size) length = size - 1;
            std::memcpy(out, text, length);
            out[length] = 0;
        }

        void flushReport(bool alsoStderr) {
#ifdef _WIN32
            HANDLE file = CreateFileA(FILE_NAME, GENERIC_WRITE, FILE_SHARE_READ, nullptr, CREATE_ALWAYS,
                                      FILE_ATTRIBUTE_NORMAL, nullptr);
            if (file != INVALID_HANDLE_VALUE) {
                DWORD done = 0;
                WriteFile(file, report, static_cast<DWORD>(reportLength), &done, nullptr);
                FlushFileBuffers(file);
                CloseHandle(file);
            }
#else
            int file = ::open(FILE_NAME, O_WRONLY | O_CREAT | O_TRUNC, 0644);
            if (file >= 0) {
                ssize_t ignored = ::write(file, report, reportLength);
                (void) ignored;
                ::close(file);
            }
#endif
            if (alsoStderr) {
                std::fwrite(report, 1, reportLength, stderr);
                std::fflush(stderr);
            }
        }

#ifdef _WIN32
        wchar_t javaHome[MAX_PATH] = L"";
        std::size_t javaHomeLength = 0;
        LPTOP_LEVEL_EXCEPTION_FILTER previousFilter = nullptr;

        HMODULE moduleOf(const void *address) {
            HMODULE module = nullptr;
            if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                                    static_cast<LPCWSTR>(address), &module))
                return nullptr;
            return module;
        }

        void modulePath(HMODULE module, char *out, std::size_t size) {
            wchar_t wide[MAX_PATH];
            DWORD length = GetModuleFileNameW(module, wide, MAX_PATH);
            if (length == 0 || length >= MAX_PATH) {
                copyText(out, size, "?");
                return;
            }
            wide[length] = 0;
            if (WideCharToMultiByte(CP_UTF8, 0, wide, -1, out, static_cast<int>(size), nullptr, nullptr) <= 0)
                copyText(out, size, "?");
        }

        const char *baseName(const char *path) {
            const char *base = path;
            for (const char *at = path; *at; at++) {
                if (*at == '\\' || *at == '/') base = at + 1;
            }
            return base;
        }

        bool javaModule(HMODULE module) {
            if (!module || javaHomeLength == 0) return false;
            wchar_t wide[MAX_PATH];
            DWORD length = GetModuleFileNameW(module, wide, MAX_PATH);
            if (length == 0 || length >= MAX_PATH) return false;
            return length >= javaHomeLength && _wcsnicmp(wide, javaHome, javaHomeLength) == 0;
        }

        void findJavaHome() {
            HMODULE jvm = GetModuleHandleW(L"jvm.dll");
            if (!jvm) return;
            DWORD length = GetModuleFileNameW(jvm, javaHome, MAX_PATH);
            if (length == 0 || length >= MAX_PATH) {
                javaHome[0] = 0;
                return;
            }
            // <java>\bin\server\jvm.dll: everything under <java>\bin belongs to the Java runtime
            int cut = 0;
            for (DWORD i = length; i > 0 && cut < 2; i--) {
                if (javaHome[i - 1] == L'\\' || javaHome[i - 1] == L'/') {
                    javaHome[i] = 0;
                    length = i;
                    cut++;
                }
            }
            javaHomeLength = cut == 2 ? length : 0;
        }

        void describeAddress(const char *label, const void *address) {
            char path[MAX_PATH * 3];
            HMODULE module = moduleOf(address);
            if (!module) {
                append("%s0x%p (no module%s)\n", label, address,
                       reinterpret_cast<std::uintptr_t>(address) < 0x10000 ? ", a call through a null pointer" : "");
                return;
            }
            modulePath(module, path, sizeof(path));
            append("%s%s+0x%llx (%s)\n", label, baseName(path),
                   static_cast<unsigned long long>(reinterpret_cast<const char *>(address) -
                                                   reinterpret_cast<const char *>(module)), path);
        }

        void describeFrame(int index, const void *address) {
            char path[MAX_PATH * 3];
            HMODULE module = moduleOf(address);
            if (!module) {
                append("  #%-2d 0x%p\n", index, address);
                return;
            }
            modulePath(module, path, sizeof(path));
            append("  #%-2d %s+0x%llx\n", index, baseName(path),
                   static_cast<unsigned long long>(reinterpret_cast<const char *>(address) -
                                                   reinterpret_cast<const char *>(module)));
        }

        const char *codeName(DWORD code) {
            switch (code) {
                case EXCEPTION_ACCESS_VIOLATION: return "access violation";
                case EXCEPTION_ILLEGAL_INSTRUCTION: return "illegal instruction";
                case EXCEPTION_PRIV_INSTRUCTION: return "privileged instruction";
                case EXCEPTION_STACK_OVERFLOW: return "stack overflow";
                case EXCEPTION_INT_DIVIDE_BY_ZERO: return "integer divide by zero";
                case EXCEPTION_IN_PAGE_ERROR: return "in-page error";
                case 0xC0000374: return "heap corruption";
                case 0xC0000409: return "stack buffer overrun / fail-fast";
                case 0xC0000420: return "assertion failure";
                case 0xE06D7363: return "C++ exception";
                default: return "exception";
            }
        }

        bool fatalCode(DWORD code) {
            switch (code) {
                case EXCEPTION_ACCESS_VIOLATION:
                case EXCEPTION_ILLEGAL_INSTRUCTION:
                case EXCEPTION_PRIV_INSTRUCTION:
                case EXCEPTION_STACK_OVERFLOW:
                case EXCEPTION_INT_DIVIDE_BY_ZERO:
                case EXCEPTION_IN_PAGE_ERROR:
                case 0xC0000374:
                case 0xC0000409:
                case 0xC0000420:
                    return true;
                default:
                    return false;
            }
        }

        // Walks the faulting thread's stack from its saved registers (x64 unwind data).
        int walkContext(const CONTEXT *start, void **frames, int max) {
#if defined(_M_X64)
            CONTEXT context = *start;
            int count = 0;
            __try {
                while (count < max && context.Rip) {
                    frames[count++] = reinterpret_cast<void *>(context.Rip);
                    DWORD64 imageBase = 0;
                    PRUNTIME_FUNCTION function = RtlLookupFunctionEntry(context.Rip, &imageBase, nullptr);
                    if (!function) {
                        if (count > 1 && !moduleOf(reinterpret_cast<void *>(context.Rip))) break;
                        context.Rip = *reinterpret_cast<DWORD64 *>(context.Rsp);
                        context.Rsp += 8;
                    } else {
                        void *handlerData = nullptr;
                        DWORD64 establisher = 0;
                        RtlVirtualUnwind(UNW_FLAG_NHANDLER, imageBase, context.Rip, function, &context, &handlerData,
                                         &establisher, nullptr);
                    }
                }
            } __except (EXCEPTION_EXECUTE_HANDLER) {
            }
            return count;
#else
            (void) start;
            (void) frames;
            (void) max;
            return 0;
#endif
        }

        void appendThreadDescription() {
            using GetDescription = HRESULT(WINAPI *)(HANDLE, PWSTR *);
            static auto get = reinterpret_cast<GetDescription>(
                reinterpret_cast<void *>(GetProcAddress(GetModuleHandleW(L"kernel32.dll"), "GetThreadDescription")));
            if (!get) return;
            PWSTR description = nullptr;
            if (FAILED(get(GetCurrentThread(), &description)) || !description) return;
            char text[256];
            if (description[0] && WideCharToMultiByte(CP_UTF8, 0, description, -1, text, sizeof(text), nullptr, nullptr) > 0)
                append(" \"%s\"", text);
            LocalFree(description);
        }
#endif

        void appendHeader(const char *kind) {
            reportLength = 0;
            char time[64] = "?";
            std::time_t now = std::time(nullptr);
            std::tm local{};
#ifdef _WIN32
            localtime_s(&local, &now);
#else
            localtime_r(&now, &local);
#endif
            std::strftime(time, sizeof(time), "%Y-%m-%d %H:%M:%S", &local);
            append("---- luka Vulkan renderer: native crash ----\n");
            append("Kind: %s\n", kind);
            append("Time: %s\n", time);
        }

        void appendCommon() {
            append("Thread: %s (id %lu)", threadName ? threadName : "not a renderer thread", currentThreadId());
#ifdef _WIN32
            appendThreadDescription();
#endif
            append("\n");
            unsigned code = renderOpcode.load(std::memory_order_relaxed);
            if (code) append("Render thread opcode: %u\n", code);
            append("Last startup step: %s%s\n", lastStep, lastStepState);
            append("GPU: %s (vendor 0x%04x, device 0x%04x)\n", deviceName, deviceVendor, deviceIdValue);
            append("Driver: %s (raw 0x%08x)\n", driverText, driverRaw);
            append("Vulkan API: %u.%u.%u\n", (apiRaw >> 22) & 0x7Fu, (apiRaw >> 12) & 0x3FFu, apiRaw & 0xFFFu);
#ifdef _WIN32
            HMODULE self = moduleOf(reinterpret_cast<const void *>(&appendCommon));
            if (self) {
                char path[MAX_PATH * 3];
                modulePath(self, path, sizeof(path));
                append("Renderer library: %s at 0x%p\n", path, static_cast<void *>(self));
            }
#endif
        }

        void appendRecent() {
            append("Recent operations (newest first, ms before the crash):\n");
            unsigned end = ringNext.load(std::memory_order_acquire);
            unsigned long long now = ticksNow();
            unsigned count = end < RING ? end : RING;
            for (unsigned i = 0; i < count; i++) {
                const Entry &entry = ring[(end - 1 - i) % RING];
                if (!entry.what) continue;
                append("  %6lld  %-12s %-34s %lld %lld %lld %lld\n",
                       static_cast<long long>(now - entry.ticks), entry.thread ? entry.thread : "?", entry.what,
                       entry.a, entry.b, entry.c, entry.d);
            }
        }

        bool lockWriter() {
            bool expected = false;
            for (int spins = 0; spins < 2000; spins++) {
                if (writing.compare_exchange_weak(expected, true, std::memory_order_acquire)) return true;
                expected = false;
#ifdef _WIN32
                Sleep(1);
#else
                usleep(1000);
#endif
            }
            return false;
        }

        void unlockWriter() {
            writing.store(false, std::memory_order_release);
        }

        // A fatal report is written once; later fatal reports (abort() after terminate, say) keep the first.
        bool claimFatal() {
            int state = written.load(std::memory_order_acquire);
            while (state != 2) {
                if (written.compare_exchange_weak(state, 2, std::memory_order_acq_rel)) return true;
            }
            return false;
        }

        void writeFatal(const char *kind, const char *reason) {
            if (!claimFatal()) return;
            bool locked = lockWriter();
            appendHeader(kind);
            append("Reason: %s\n", reason ? reason : "?");
            appendCommon();
#ifdef _WIN32
            void *frames[32];
            USHORT count = RtlCaptureStackBackTrace(1, 32, frames, nullptr);
            append("Stack:\n");
            for (USHORT i = 0; i < count; i++) describeFrame(i, frames[i]);
#endif
            appendRecent();
            flushReport(true);
            if (locked) unlockWriter();
        }

        void onTerminate() {
            char reason[640] = "std::terminate called";
            if (std::exception_ptr active = std::current_exception()) {
                try {
                    std::rethrow_exception(active);
                } catch (const std::exception &error) {
                    std::snprintf(reason, sizeof(reason), "uncaught C++ exception: %s", error.what());
                } catch (...) {
                    std::snprintf(reason, sizeof(reason), "uncaught C++ exception of an unknown type");
                }
            }
            writeFatal("std::terminate (an error escaped where it cannot be handled)", reason);
            std::abort();
        }

        [[maybe_unused]] void onAbort(int) {
            writeFatal("abort()", "abort() was called inside the renderer library (or a library linked into it)");
            std::signal(SIGABRT, SIG_DFL);
        }

#ifdef _WIN32
        void writeException(const char *kind, EXCEPTION_POINTERS *info, bool fatal) {
            const EXCEPTION_RECORD *record = info->ExceptionRecord;
            bool locked = lockWriter();
            appendHeader(kind);
            append("Exception: 0x%08lX (%s)", record->ExceptionCode, codeName(record->ExceptionCode));
            if ((record->ExceptionCode == EXCEPTION_ACCESS_VIOLATION || record->ExceptionCode == EXCEPTION_IN_PAGE_ERROR) &&
                record->NumberParameters >= 2) {
                ULONG_PTR operation = record->ExceptionInformation[0];
                append(", %s address 0x%p", operation == 0 ? "reading" : operation == 8 ? "executing" : "writing",
                       reinterpret_cast<void *>(record->ExceptionInformation[1]));
            }
            if (record->ExceptionCode == 0xC0000409 && record->NumberParameters >= 1)
                append(", fail-fast code %llu", static_cast<unsigned long long>(record->ExceptionInformation[0]));
            append("\n");
            describeAddress("Where: ", record->ExceptionAddress);
            appendCommon();
            if (record->ExceptionCode != EXCEPTION_STACK_OVERFLOW && info->ContextRecord) {
                void *frames[24];
                int count = walkContext(info->ContextRecord, frames, 24);
                append("Stack:\n");
                for (int i = 0; i < count; i++) describeFrame(i, frames[i]);
            }
            if (!fatal) append("(Written at the moment the exception happened; if the game kept running, it was handled.)\n");
            appendRecent();
            flushReport(fatal);
            if (locked) unlockWriter();
        }

        bool reportable(EXCEPTION_POINTERS *info) {
            const void *address = info->ExceptionRecord->ExceptionAddress;
            if (reinterpret_cast<std::uintptr_t>(address) < 0x10000) return true; // a call through a null pointer
            HMODULE module = moduleOf(address);
            return module && !javaModule(module);
        }

        LONG CALLBACK vectoredHandler(EXCEPTION_POINTERS *info) {
            if (inHandler || !fatalCode(info->ExceptionRecord->ExceptionCode)) return EXCEPTION_CONTINUE_SEARCH;
            if (written.load(std::memory_order_acquire) == 2) return EXCEPTION_CONTINUE_SEARCH;
            if (!reportable(info)) return EXCEPTION_CONTINUE_SEARCH;
            if (firstChanceWrites.fetch_add(1, std::memory_order_relaxed) >= 8) return EXCEPTION_CONTINUE_SEARCH;
            inHandler = true;
            int expected = 0;
            written.compare_exchange_strong(expected, 1, std::memory_order_acq_rel);
            if (written.load(std::memory_order_acquire) == 1) writeException("exception (first chance)", info, false);
            inHandler = false;
            return EXCEPTION_CONTINUE_SEARCH;
        }

        LONG WINAPI unhandledFilter(EXCEPTION_POINTERS *info) {
            if (!inHandler && reportable(info) && claimFatal()) {
                inHandler = true;
                writeException("unhandled exception", info, true);
                inHandler = false;
            }
            return previousFilter ? previousFilter(info) : EXCEPTION_CONTINUE_SEARCH;
        }
#endif
    } // namespace

    void install() {
        bool expected = false;
        if (!installed.compare_exchange_strong(expected, true)) return;
        std::set_terminate(onTerminate);
#ifdef _WIN32
        // the library has its own C runtime on Windows, so this sees only abort() calls made inside it; on Linux
        // abort() is shared with the Java runtime, which calls it after its own crash report
        std::signal(SIGABRT, onAbort);
        findJavaHome();
        AddVectoredExceptionHandler(0, vectoredHandler);
        previousFilter = SetUnhandledExceptionFilter(unhandledFilter);
#endif
    }

    void threadStart(const char *name) {
        threadName = name;
        std::set_terminate(onTerminate);
#ifdef _WIN32
        using SetDescription = HRESULT(WINAPI *)(HANDLE, PCWSTR);
        static auto set = reinterpret_cast<SetDescription>(
            reinterpret_cast<void *>(GetProcAddress(GetModuleHandleW(L"kernel32.dll"), "SetThreadDescription")));
        if (set && name) {
            wchar_t wide[64];
            if (MultiByteToWideChar(CP_UTF8, 0, name, -1, wide, 64) > 0) set(GetCurrentThread(), wide);
        }
#endif
    }

    void note(const char *what, long long a, long long b, long long c, long long d) {
        unsigned index = ringNext.fetch_add(1, std::memory_order_acq_rel) % RING;
        Entry &entry = ring[index];
        entry.what = nullptr;
        entry.a = a;
        entry.b = b;
        entry.c = c;
        entry.d = d;
        entry.thread = threadName ? threadName : "client";
        entry.threadId = currentThreadId();
        entry.ticks = ticksNow();
        entry.what = what;
    }

    void opcode(unsigned code) {
        renderOpcode.store(code, std::memory_order_relaxed);
    }

    void print(const char *text) {
        std::fflush(stdout);
        std::fprintf(stderr, "[luka-vulkan] %s\n", text);
        std::fflush(stderr);
    }

    void stepBegin(const char *name) {
        copyText(lastStep, sizeof(lastStep), name);
        lastStepState = " (started, did not finish)";
        note("startup step", 0, 0, 0, 0);
        char line[192];
        std::snprintf(line, sizeof(line), "%s...", name);
        print(line);
    }

    void stepEnd(const char *name, bool ok, const char *detail) {
        copyText(lastStep, sizeof(lastStep), name);
        lastStepState = ok ? " (ok)" : " (failed)";
        char line[512];
        std::snprintf(line, sizeof(line), "%s: %s%s%s%s", name, ok ? "ok" : "failed", detail ? " (" : "",
                      detail ? detail : "", detail ? ")" : "");
        print(line);
    }

    void setDevice(const char *name, unsigned vendor, unsigned deviceId, unsigned driverVersion, unsigned apiVersion,
                   const char *driverInfo) {
        copyText(deviceName, sizeof(deviceName), name);
        deviceVendor = vendor;
        deviceIdValue = deviceId;
        driverRaw = driverVersion;
        apiRaw = apiVersion;
        char decoded[64];
        if (vendor == 0x10DE) {
            std::snprintf(decoded, sizeof(decoded), "%u.%u.%u.%u", (driverVersion >> 22) & 0x3FFu,
                          (driverVersion >> 14) & 0xFFu, (driverVersion >> 6) & 0xFFu, driverVersion & 0x3Fu);
        } else if (vendor == 0x8086) {
#ifdef _WIN32
            std::snprintf(decoded, sizeof(decoded), "%u.%u", driverVersion >> 14, driverVersion & 0x3FFFu);
#else
            std::snprintf(decoded, sizeof(decoded), "%u.%u.%u", (driverVersion >> 22) & 0x7Fu,
                          (driverVersion >> 12) & 0x3FFu, driverVersion & 0xFFFu);
#endif
        } else {
            std::snprintf(decoded, sizeof(decoded), "%u.%u.%u", (driverVersion >> 22) & 0x7Fu,
                          (driverVersion >> 12) & 0x3FFu, driverVersion & 0xFFFu);
        }
        if (driverInfo && *driverInfo) {
            std::snprintf(driverText, sizeof(driverText), "%s, %s", decoded, driverInfo);
        } else {
            copyText(driverText, sizeof(driverText), decoded);
        }
        char line[512];
        std::snprintf(line, sizeof(line), "GPU: %s (vendor 0x%04x, device 0x%04x), driver %s, Vulkan %u.%u.%u",
                      deviceName, vendor, deviceId, driverText, (apiVersion >> 22) & 0x7Fu, (apiVersion >> 12) & 0x3FFu,
                      apiVersion & 0xFFFu);
        print(line);
    }

    void fatal(const char *reason) {
        writeFatal("renderer error", reason);
    }

    void cleanExit() {
        int expected = 1;
        if (written.compare_exchange_strong(expected, 0, std::memory_order_acq_rel)) std::remove(FILE_NAME);
    }
} // namespace at::crash
