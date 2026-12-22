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

#ifdef _WIN32
        // The black box: the same recent operations, kept in a small file mapped into memory. Pages written there
        // belong to the system's file cache, so they reach the disk even when the process is ended at once (a
        // driver's fail-fast, the process being killed), where none of the handlers above get to run. The next start
        // reads it and, if that game never closed normally and wrote no report of its own, writes the crash file.
        constexpr const char *BOX_NAME = "luka-vulkan-blackbox.bin";
        constexpr unsigned BOX_MAGIC = 0x58424B4Cu; // "LKBX"
        constexpr unsigned BOX_VERSION = 2;
        constexpr unsigned BOX_OPS = 16;
        // state: 1 running, 2 closed normally, 3 the run wrote a fatal report itself
        constexpr long BOX_RUNNING = 1, BOX_CLOSED = 2, BOX_REPORTED = 3;

        struct BoxSlot {
            char what[40];
            char thread[24];
            long long a, b, c, d;
            unsigned long long ticks;
            unsigned long threadId;
            unsigned pad;
        };

        struct Box {
            unsigned magic, version;
            volatile long state;
            unsigned long pid;
            unsigned long long startTime; // FILETIME, UTC
            volatile unsigned long long lastTime;
            unsigned long long startTicks;
            volatile unsigned long long lastTicks;
            volatile unsigned opcode;
            volatile long next;
            volatile unsigned long long presents;
            volatile unsigned long long presentTicks;
            volatile unsigned opsNext;
            volatile unsigned firstChance;
            unsigned ops[BOX_OPS];
            char lastStep[128];
            char lastStepState[32];
            char device[256];
            char driver[160];
            unsigned vendor, deviceId;
            BoxSlot slots[RING];
        };

        Box *box = nullptr;

        unsigned long long fileTimeNow() {
            FILETIME time;
            GetSystemTimeAsFileTime(&time);
            return (static_cast<unsigned long long>(time.dwHighDateTime) << 32) | time.dwLowDateTime;
        }

        void boxState(long state) {
            if (box) InterlockedExchange(&box->state, state);
        }
#endif

        unsigned long currentThreadId() {
#ifdef _WIN32
            return GetCurrentThreadId();
#elif defined(__APPLE__)
            return static_cast<unsigned long>(reinterpret_cast<uintptr_t>(pthread_self())); // pthread_t is a pointer there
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
#ifdef _WIN32
            boxState(BOX_REPORTED);
#endif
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
            if (box) {
                if (fatal) boxState(BOX_REPORTED);
                else box->firstChance = 1;
            }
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

        void localTime(unsigned long long fileTime, char *out, std::size_t size) {
            FILETIME utc{static_cast<DWORD>(fileTime & 0xFFFFFFFFull), static_cast<DWORD>(fileTime >> 32)};
            FILETIME local;
            SYSTEMTIME parts;
            if (!fileTime || !FileTimeToLocalFileTime(&utc, &local) || !FileTimeToSystemTime(&local, &parts)) {
                copyText(out, size, "?");
                return;
            }
            std::snprintf(out, size, "%04u-%02u-%02u %02u:%02u:%02u", parts.wYear, parts.wMonth, parts.wDay, parts.wHour,
                          parts.wMinute, parts.wSecond);
        }

        // The game that wrote the box is still running (a second game in the same folder): leave its box alone.
        bool stillRunning(const Box &old) {
            HANDLE process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, old.pid);
            if (!process) return false;
            DWORD code = 0;
            FILETIME created, exited, kernel, user;
            bool alive = GetExitCodeProcess(process, &code) && code == STILL_ACTIVE &&
                         GetProcessTimes(process, &created, &exited, &kernel, &user) &&
                         ((static_cast<unsigned long long>(created.dwHighDateTime) << 32) | created.dwLowDateTime) <= old.startTime;
            CloseHandle(process);
            return alive;
        }

        // Writes what the box of a game that ended without closing normally holds. The file gets that game's last
        // time, so a check for "written since this start" does not take it for the new game's crash.
        void reportPrevious(const Box &old) {
            reportLength = 0;
            char started[32], last[32];
            localTime(old.startTime, started, sizeof(started));
            localTime(old.lastTime, last, sizeof(last));
            append("---- luka Vulkan renderer: the last game did not close normally ----\n");
            append("Kind: no clean close and no crash report of its own (the graphics driver ending the game at once, "
                   "for example a fail-fast 0xC0000409; the game being killed; or the PC turning off)\n");
            append("Started: %s, last sign of life: %s (%llu s later), process %lu\n", started, last,
                   static_cast<unsigned long long>((old.lastTicks - old.startTicks) / 1000ull), old.pid);
            append("Frames presented: %llu, the last %llu ms before the last sign of life\n",
                   static_cast<unsigned long long>(old.presents),
                   static_cast<unsigned long long>(old.presents ? old.lastTicks - old.presentTicks : 0));
            append("Render thread opcode at the end: %u%s\n", old.opcode, old.opcode ? "" : " (idle)");
            append("Render opcodes before it (newest first):");
            unsigned opsEnd = old.opsNext;
            unsigned opsCount = opsEnd < BOX_OPS ? opsEnd : BOX_OPS;
            for (unsigned i = 0; i < opsCount; i++) append(" %u", old.ops[(opsEnd - 1 - i) % BOX_OPS]);
            append("\n");
            Box copy = old;
            copy.lastStep[sizeof(copy.lastStep) - 1] = 0;
            copy.lastStepState[sizeof(copy.lastStepState) - 1] = 0;
            copy.device[sizeof(copy.device) - 1] = 0;
            copy.driver[sizeof(copy.driver) - 1] = 0;
            append("Last startup step: %s%s\n", copy.lastStep, copy.lastStepState);
            append("GPU: %s (vendor 0x%04x, device 0x%04x)\n", copy.device, copy.vendor, copy.deviceId);
            append("Driver: %s\n", copy.driver);
            append("Recent operations (newest first, ms before the last sign of life):\n");
            unsigned end = static_cast<unsigned>(old.next);
            unsigned count = end < RING ? end : RING;
            for (unsigned i = 0; i < count; i++) {
                BoxSlot slot = old.slots[(end - 1 - i) % RING];
                slot.what[sizeof(slot.what) - 1] = 0;
                slot.thread[sizeof(slot.thread) - 1] = 0;
                if (!slot.what[0]) continue;
                append("  %6lld  %-12s %-34s %lld %lld %lld %lld\n", static_cast<long long>(old.lastTicks - slot.ticks),
                       slot.thread, slot.what, slot.a, slot.b, slot.c, slot.d);
            }
            // a first-chance report from that game is kept: this goes below it
            bool keep = old.firstChance != 0;
            HANDLE file = CreateFileA(FILE_NAME, keep ? FILE_APPEND_DATA | FILE_WRITE_ATTRIBUTES : GENERIC_WRITE,
                                      FILE_SHARE_READ, nullptr, keep ? OPEN_ALWAYS : CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL,
                                      nullptr);
            if (file == INVALID_HANDLE_VALUE) return;
            DWORD done = 0;
            if (keep) WriteFile(file, "\n", 1, &done, nullptr);
            WriteFile(file, report, static_cast<DWORD>(reportLength), &done, nullptr);
            if (old.lastTime) {
                FILETIME when{static_cast<DWORD>(old.lastTime & 0xFFFFFFFFull), static_cast<DWORD>(old.lastTime >> 32)};
                SetFileTime(file, nullptr, nullptr, &when);
            }
            CloseHandle(file);
            print("the last game with this renderer did not close normally; luka-vulkan-crash.txt has its last steps");
        }

        void boxClose() {
            if (box && box->state == BOX_RUNNING) boxState(BOX_CLOSED);
        }

        void boxOpen() {
            HANDLE file = CreateFileA(BOX_NAME, GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr,
                                      OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
            if (file == INVALID_HANDLE_VALUE) return;
            HANDLE mapping = CreateFileMappingA(file, nullptr, PAGE_READWRITE, 0, static_cast<DWORD>(sizeof(Box)), nullptr);
            void *view = mapping ? MapViewOfFile(mapping, FILE_MAP_READ | FILE_MAP_WRITE, 0, 0, sizeof(Box)) : nullptr;
            if (mapping) CloseHandle(mapping);
            CloseHandle(file);
            if (!view) return;
            auto *opened = static_cast<Box *>(view);
            if (opened->magic == BOX_MAGIC && opened->version == BOX_VERSION && opened->state == BOX_RUNNING) {
                if (stillRunning(*opened)) {
                    UnmapViewOfFile(view);
                    return;
                }
                reportPrevious(*opened);
            }
            std::memset(opened, 0, sizeof(Box));
            opened->magic = BOX_MAGIC;
            opened->version = BOX_VERSION;
            opened->pid = GetCurrentProcessId();
            opened->startTime = opened->lastTime = fileTimeNow();
            opened->startTicks = opened->lastTicks = ticksNow();
            copyText(opened->lastStep, sizeof(opened->lastStep), "(none)");
            copyText(opened->device, sizeof(opened->device), "(not selected yet)");
            InterlockedExchange(&opened->state, BOX_RUNNING);
            box = opened;
            // runs at a normal process exit (also System.exit), not when the process is ended at once
            std::atexit(boxClose);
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
        boxOpen();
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
#ifdef _WIN32
        if (Box *blackBox = box) {
            blackBox->lastTicks = entry.ticks;
            blackBox->lastTime = fileTimeNow();
            // one present a frame would push every rarer step out of the box: count them instead
            if (std::strcmp(what, "present") == 0) {
                blackBox->presents = blackBox->presents + 1;
                blackBox->presentTicks = entry.ticks;
                return;
            }
            unsigned at = static_cast<unsigned>(InterlockedIncrement(&blackBox->next) - 1) % RING;
            BoxSlot &slot = blackBox->slots[at];
            slot.what[0] = 0;
            slot.a = a;
            slot.b = b;
            slot.c = c;
            slot.d = d;
            slot.ticks = entry.ticks;
            slot.threadId = entry.threadId;
            copyText(slot.thread, sizeof(slot.thread), entry.thread);
            copyText(slot.what, sizeof(slot.what), what);
        }
#endif
    }

    void opcode(unsigned code) {
        renderOpcode.store(code, std::memory_order_relaxed);
#ifdef _WIN32
        if (Box *blackBox = box) {
            blackBox->opcode = code;
            if (code) {
                unsigned at = blackBox->opsNext;
                blackBox->ops[at % BOX_OPS] = code;
                blackBox->opsNext = at + 1;
            }
        }
#endif
    }

    void print(const char *text) {
        std::fflush(stdout);
        std::fprintf(stderr, "[luka-vulkan] %s\n", text);
        std::fflush(stderr);
    }

    void stepBegin(const char *name) {
        copyText(lastStep, sizeof(lastStep), name);
        lastStepState = " (started, did not finish)";
#ifdef _WIN32
        if (Box *blackBox = box) {
            copyText(blackBox->lastStep, sizeof(blackBox->lastStep), name);
            copyText(blackBox->lastStepState, sizeof(blackBox->lastStepState), lastStepState);
        }
#endif
        note("startup step", 0, 0, 0, 0);
        char line[192];
        std::snprintf(line, sizeof(line), "%s...", name);
        print(line);
    }

    void stepEnd(const char *name, bool ok, const char *detail) {
        copyText(lastStep, sizeof(lastStep), name);
        lastStepState = ok ? " (ok)" : " (failed)";
#ifdef _WIN32
        if (Box *blackBox = box) {
            copyText(blackBox->lastStep, sizeof(blackBox->lastStep), name);
            copyText(blackBox->lastStepState, sizeof(blackBox->lastStepState), lastStepState);
        }
#endif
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
#ifdef _WIN32
        if (Box *blackBox = box) {
            copyText(blackBox->device, sizeof(blackBox->device), deviceName);
            copyText(blackBox->driver, sizeof(blackBox->driver), driverText);
            blackBox->vendor = vendor;
            blackBox->deviceId = deviceId;
        }
#endif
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
#ifdef _WIN32
        boxClose();
#endif
    }
} // namespace at::crash
