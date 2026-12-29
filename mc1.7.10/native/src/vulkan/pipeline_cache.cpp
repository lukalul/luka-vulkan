#include "vulkan/pipeline_cache.h"

#include "core/crash.h"
#include "core/error.h"
#include "core/log.h"
#include "core/prof.h"
#include "core/threads.h"
#include "vulkan/device.h"

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <mutex>

#ifdef _WIN32
#include <io.h>
#include <process.h>
#include <windows.h>
#else
#include <unistd.h>
#endif

namespace at {
    namespace {
        u64 hashOf(const std::vector<char> &bytes) {
            u64 hash = 0xcbf29ce484222325ull ^ bytes.size();
            for (char byte: bytes) hash = (hash ^ static_cast<u8>(byte)) * 0x100000001b3ull;
            return hash;
        }

        // A game that was killed while it wrote leaves its temporary file. One written to within the hour may belong to
        // another running game.
        void removeLeftovers(const std::filesystem::path &file) {
            std::error_code error;
            const std::string prefix = file.filename().string() + ".";
            const auto old = std::filesystem::file_time_type::clock::now() - std::chrono::hours(1);
            for (std::filesystem::directory_iterator at(file.parent_path(), error), end; !error && at != end; at.increment(error)) {
                const std::string name = at->path().filename().string();
                if (name.rfind(prefix, 0) != 0 || at->path().extension() != ".tmp") continue;
                std::error_code ignored;
                if (at->last_write_time(ignored) < old && !ignored) std::filesystem::remove(at->path(), ignored);
            }
        }
    } // namespace

    std::vector<char> PipelineCache::readFile(const std::string &file) {
        std::ifstream stream(file, std::ios::binary | std::ios::ate);
        if (!stream) return {};
        std::streamsize size = stream.tellg();
        if (size <= 0) return {};
        std::vector<char> bytes(static_cast<std::size_t>(size));
        stream.seekg(0);
        stream.read(bytes.data(), size);
        return stream ? bytes : std::vector<char>{};
    }

    bool PipelineCache::replaceFile(const std::string &file, const std::vector<char> &bytes) {
        std::error_code error;
        std::filesystem::path target(file);
        std::filesystem::create_directories(target.parent_path(), error);
        std::filesystem::path temporary(target);
#ifdef _WIN32
        temporary += "." + std::to_string(_getpid()) + ".tmp";
        std::FILE *stream = _wfopen(temporary.c_str(), L"wb");
#else
        temporary += "." + std::to_string(getpid()) + ".tmp";
        std::FILE *stream = std::fopen(temporary.c_str(), "wb");
#endif
        if (!stream) return false;
        bool written = std::fwrite(bytes.data(), 1, bytes.size(), stream) == bytes.size() && std::fflush(stream) == 0;
        // on the disk before the rename, or a power cut could leave the new name with nothing in it
#ifdef _WIN32
        written = written && _commit(_fileno(stream)) == 0;
#else
        written = written && fsync(fileno(stream)) == 0;
#endif
        written = std::fclose(stream) == 0 && written;
        if (written) {
            std::filesystem::rename(temporary, target, error);
            if (!error) return true;
        }
        std::filesystem::remove(temporary, error);
        return false;
    }

    // Rig switch: ASTATINE_TEST_PIPELINE_FAULT=<n> makes the n-th pipeline of the run die in the "driver"; =<n>! also when
    // it is made again.
    static bool testFault(bool again) {
        static const char *wanted = std::getenv("ASTATINE_TEST_PIPELINE_FAULT");
        if (!wanted || !*wanted) return false;
        static std::atomic<int> calls{0};
        static thread_local bool chosen = false;
        if (again) return chosen && std::strchr(wanted, '!');
        chosen = calls.fetch_add(1) + 1 == std::atoi(wanted);
        return chosen;
    }

    // No C++ objects in here: MSVC does not allow them next to __try.
    template<typename Info, typename Call>
    static VkResult callDriver(VkDevice device, VkPipelineCache cache, const Info *info, VkPipeline *pipeline, Call call,
                               bool fault, bool *died) {
#ifdef _WIN32
        __try {
            if (fault) *reinterpret_cast<volatile int *>(8) = 1;
            return call(device, cache, 1, info, nullptr, pipeline);
        } __except (GetExceptionCode() == EXCEPTION_ACCESS_VIOLATION || GetExceptionCode() == EXCEPTION_ILLEGAL_INSTRUCTION
                        ? EXCEPTION_EXECUTE_HANDLER : EXCEPTION_CONTINUE_SEARCH) {
            *died = true;
            return VK_ERROR_UNKNOWN;
        }
#else
        (void) fault;
        (void) died;
        return call(device, cache, 1, info, nullptr, pipeline);
#endif
    }

    template<typename Info, typename Call>
    VkResult PipelineCache::guarded(Info &info, VkPipeline *pipeline, Call call) {
        bool died = false;
        *pipeline = VK_NULL_HANDLE;
        const bool careful = broken.load(std::memory_order_acquire);
        if (careful) info.flags |= VK_PIPELINE_CREATE_DISABLE_OPTIMIZATION_BIT;
        VkResult result = callDriver(device.handle, careful ? VK_NULL_HANDLE : cache, &info, pipeline, call, testFault(false), &died);
        if (!died) return result;
        *pipeline = VK_NULL_HANDLE;
        if (careful) return VK_ERROR_UNKNOWN;
        faulted();
        died = false;
        info.flags |= VK_PIPELINE_CREATE_DISABLE_OPTIMIZATION_BIT;
        result = callDriver(device.handle, VK_NULL_HANDLE, &info, pipeline, call, testFault(true), &died);
        if (died) *pipeline = VK_NULL_HANDLE;
        crash::note(died ? "pipeline died twice" : "pipeline made again", static_cast<long long>(result));
        return result;
    }

    // The cache is not touched again, and its file is started over at the next start.
    void PipelineCache::faulted() {
        if (broken.exchange(true, std::memory_order_acq_rel)) return;
        log::warn("The graphics driver crashed while it compiled a shader; compiling the rest without its cache and optimization");
        std::error_code ignored;
        std::filesystem::remove(file, ignored);
    }

    PipelineCache::PipelineCache(const Device &device, std::string path) : device(device), file(std::move(path)) {
        // rig switch: write sooner
        if (const char *wanted = std::getenv("ASTATINE_CACHE_SAVE_MS"); wanted && *wanted)
            delay = static_cast<u32>(std::max(0, std::atoi(wanted)));
        try {
            removeLeftovers(file);
        } catch (const std::exception &) {
            // only tidying up
        }
        std::vector<char> saved = readFile(file);
        if (!saved.empty() && !usable(saved)) saved.clear();
        VkPipelineCacheCreateInfo info{.sType = VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO};
        info.initialDataSize = saved.size();
        info.pInitialData = saved.empty() ? nullptr : saved.data();
        VkResult result = vkCreatePipelineCache(device.handle, &info, nullptr, &cache);
        if (result != VK_SUCCESS && !saved.empty()) {
            log::warn("Ignoring the saved pipeline cache, it was rejected with %d", static_cast<int>(result));
            saved.clear();
            info.initialDataSize = 0;
            info.pInitialData = nullptr;
            result = vkCreatePipelineCache(device.handle, &info, nullptr, &cache);
        }
        check(result, "vkCreatePipelineCache");
        if (!saved.empty()) {
            savedHash = hashOf(saved);
            log::info("Pipeline cache: %zu KB from %s", saved.size() >> 10, std::filesystem::path(file).filename().string().c_str());
        }
    }

    PipelineCache::~PipelineCache() {
        stop();
        try {
            save();
        } catch (const std::exception &error) {
            log::warn("Unable to save the pipeline cache: %s", error.what());
        }
        if (!broken) vkDestroyPipelineCache(device.handle, cache, nullptr);
    }

    // The driver has to check the header as well, but not every driver survives a file it did not write itself.
    bool PipelineCache::usable(const std::vector<char> &bytes) const {
        VkPipelineCacheHeaderVersionOne header{};
        VkPhysicalDeviceProperties properties;
        vkGetPhysicalDeviceProperties(device.physical, &properties);
        const char *reason = nullptr;
        if (bytes.size() < sizeof(header)) {
            reason = "it is cut off";
        } else {
            std::memcpy(&header, bytes.data(), sizeof(header));
            if (header.headerSize < sizeof(header) || header.headerSize > bytes.size() ||
                header.headerVersion != VK_PIPELINE_CACHE_HEADER_VERSION_ONE) reason = "it is damaged";
            else if (header.vendorID != properties.vendorID || header.deviceID != properties.deviceID)
                reason = "it was made by another graphics card";
            else if (std::memcmp(header.pipelineCacheUUID, properties.pipelineCacheUUID, VK_UUID_SIZE) != 0)
                reason = "it was made by another driver version";
            else if (bytes.size() > LARGEST_FILE) reason = "it has grown too large";
        }
        if (reason) log::info("Starting a new pipeline cache instead of %s: %s", std::filesystem::path(file).filename().string().c_str(), reason);
        return reason == nullptr;
    }

    template<typename Info, typename Create>
    static VkResult timed(const Device &device, Info &info, VkPipelineCreationFeedback &feedback, u64 &nanos, Create make) {
        VkPipelineCreationFeedbackCreateInfo wanted{.sType = VK_STRUCTURE_TYPE_PIPELINE_CREATION_FEEDBACK_CREATE_INFO};
        wanted.pNext = info.pNext;
        wanted.pPipelineCreationFeedback = &feedback;
        if (device.creationFeedback) info.pNext = &wanted;
        u64 started = prof::now();
        VkResult result = make();
        nanos = prof::now() - started;
        return result;
    }

    // One driver compile at a time: the prewarm workers and the render thread otherwise enter nvgpucomp64 at once and
    // the NVIDIA compiler faults (access violation at nvgpucomp64+0x3f00134) on this driver.
    static std::mutex g_createLock;

    VkResult PipelineCache::create(VkGraphicsPipelineCreateInfo info, VkPipeline *pipeline) {
        std::lock_guard createGuard(g_createLock);
        VkPipelineCreationFeedback feedback{};
        u64 nanos = 0;
        VkResult result = timed(device, info, feedback, nanos, [&] {
            return guarded(info, pipeline, vkCreateGraphicsPipelines);
        });
        if (result == VK_SUCCESS) made(nanos, feedback);
        return result;
    }

    VkResult PipelineCache::create(VkComputePipelineCreateInfo info, VkPipeline *pipeline) {
        std::lock_guard createGuard(g_createLock);
        VkPipelineCreationFeedback feedback{};
        u64 nanos = 0;
        VkResult result = timed(device, info, feedback, nanos, [&] {
            return guarded(info, pipeline, vkCreateComputePipelines);
        });
        if (result == VK_SUCCESS) made(nanos, feedback);
        return result;
    }

    void PipelineCache::made(u64 nanos, const VkPipelineCreationFeedback &feedback) {
        madeCount.fetch_add(1, std::memory_order_relaxed);
        madeNanos.fetch_add(nanos, std::memory_order_relaxed);
        if (nanos > slowestNanos.load(std::memory_order_relaxed)) slowestNanos.store(nanos, std::memory_order_relaxed);
        if ((feedback.flags & VK_PIPELINE_CREATION_FEEDBACK_VALID_BIT) &&
            (feedback.flags & VK_PIPELINE_CREATION_FEEDBACK_APPLICATION_PIPELINE_CACHE_HIT_BIT))
            foundCount.fetch_add(1, std::memory_order_relaxed);
        std::lock_guard guard(lock);
        if (stopping || changed) return;
        changed = true;
        if (!writer.joinable()) {
            writer = std::thread([this] { work(); });
            lowerPriority(writer);
        }
        wake.notify_all();
    }

    void PipelineCache::work() {
        crash::threadStart("luka-pipeline-save");
        std::unique_lock guard(lock);
        while (true) {
            wake.wait(guard, [this] { return stopping || changed; });
            if (stopping || wake.wait_for(guard, std::chrono::milliseconds(delay), [this] { return stopping; })) return;
            changed = false;
            guard.unlock();
            try {
                save();
            } catch (const std::exception &error) {
                log::warn("Unable to save the pipeline cache: %s", error.what());
            }
            guard.lock();
        }
    }

    void PipelineCache::stop() {
        {
            std::lock_guard guard(lock);
            stopping = true;
        }
        wake.notify_all();
        if (writer.joinable()) writer.join();
    }

    void PipelineCache::save() {
        std::lock_guard guard(writing);
        if (alongside) alongside();
        if (broken) return;
        u64 started = prof::now();
        std::vector<char> bytes;
        VkResult result = VK_INCOMPLETE;
        // a pipeline made between the two calls makes the second one come up short
        for (int attempt = 0; attempt < 4 && result == VK_INCOMPLETE; attempt++) {
            std::size_t size = 0;
            check(vkGetPipelineCacheData(device.handle, cache, &size, nullptr), "vkGetPipelineCacheData");
            bytes.resize(size);
            result = vkGetPipelineCacheData(device.handle, cache, &size, bytes.data());
            bytes.resize(size);
        }
        check(result, "vkGetPipelineCacheData");
        const u32 count = madeCount.load(std::memory_order_relaxed);
        const auto name = std::filesystem::path(file).filename().string();
        const auto milliseconds = [](u64 nanos) { return static_cast<double>(nanos) / 1.0e6; };
        if (u64 hash = hashOf(bytes); hash != savedHash && bytes.size() >= sizeof(VkPipelineCacheHeaderVersionOne)) {
            if (!replaceFile(file, bytes)) {
                log::warn("Unable to write the pipeline cache %s", file.c_str());
                return;
            }
            savedHash = hash;
            log::info("Pipeline cache: %s written, %zu KB in %.1f ms", name.c_str(), bytes.size() >> 10, milliseconds(prof::now() - started));
        }
        if (device.creationFeedback) {
            log::info("Pipeline cache: %s: %u pipelines made since the start in %.1f ms (slowest %.1f), %u of them from the cache", name.c_str(),
                      count, milliseconds(madeNanos.load(std::memory_order_relaxed)),
                      milliseconds(slowestNanos.load(std::memory_order_relaxed)), foundCount.load(std::memory_order_relaxed));
        }
    }
} // namespace at
