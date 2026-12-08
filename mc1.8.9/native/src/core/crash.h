#pragma once

/*
 * Crash diagnostics for the native renderer.
 *
 * A small ring of "last operations" (static strings and four numbers each) is kept for every thread that does renderer
 * work. When the process is about to die (an uncaught C++ exception reaching std::terminate, abort(), an unhandled
 * Windows exception, or a fatal first-chance exception in a module that is not part of the Java runtime) the file
 * luka-vulkan-crash.txt is written into the working directory: what happened, where (module and offset), the GPU and
 * driver, the last startup step and the recent operations, newest first. Startup steps are also printed to stderr
 * and flushed, so the console shows how far startup got even when nothing else is written.
 */
namespace at::crash {
    // Installs the handlers once per process (later calls do nothing).
    void install();

    // Names the calling thread in the crash file and installs the per-thread terminate handler.
    void threadStart(const char *name);

    // Records an operation; what must be a string literal (only the pointer is kept).
    void note(const char *what, long long a = 0, long long b = 0, long long c = 0, long long d = 0);

    // The opcode the render thread is executing (0 when idle).
    void opcode(unsigned code);

    // Startup steps: printed to stderr ("[luka-vulkan] <name>: ...") and kept for the crash file.
    void stepBegin(const char *name);
    void stepEnd(const char *name, bool ok, const char *detail = nullptr);

    // Prints one line to stderr with the [luka-vulkan] prefix and flushes.
    void print(const char *text);

    void setDevice(const char *name, unsigned vendor, unsigned deviceId, unsigned driverVersion, unsigned apiVersion,
                   const char *driverInfo);

    // Writes the crash file now with the given reason (the caller decides whether the process ends).
    void fatal(const char *reason);

    // Called at a clean shutdown: removes a file that only held an exception which was handled afterwards.
    void cleanExit();

    // Prints "<name>: ok" or "<name>: failed (...)" when it goes out of scope.
    class Step {
    public:
        explicit Step(const char *name) : name(name) { stepBegin(name); }

        ~Step() {
            if (!finished) stepEnd(name, false, "exception");
        }

        void done(const char *detail = nullptr) {
            finished = true;
            stepEnd(name, true, detail);
        }

        Step(const Step &) = delete;
        Step &operator=(const Step &) = delete;

    private:
        const char *name;
        bool finished = false;
    };
} // namespace at::crash
