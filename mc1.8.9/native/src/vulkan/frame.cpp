#include "core/prof.h"
#include "vulkan/frame.h"

#include "core/error.h"
#include "core/flags.h"
#include <cstdio>
#include <map>
#include "core/log.h"
#include "vulkan/device.h"

#include <atomic>
#include <cstdlib>
#include <string>

#if defined(_M_X64) || defined(__x86_64__) || defined(_M_IX86) || defined(__i386__)
#include <immintrin.h>
#define AT_SPIN_PAUSE() _mm_pause()
#else
#define AT_SPIN_PAUSE() ((void) 0)
#endif

namespace at {
    namespace {
        std::atomic<bool> gpuWaitFailed{false};
    } // namespace

    u64 gpuWaitLimitNanos() {
        static const u64 limit = [] {
            const char *value = std::getenv("ASTATINE_FENCE_TIMEOUT_MS");
            long long ms = value && *value ? std::atoll(value) : 30000;
            return ms <= 0 ? 0ull : static_cast<u64>(ms) * 1000000ull;
        }();
        return limit;
    }

    SlowStep::SlowStep(const char *what) : what(what), started(prof::now()) {}

    SlowStep::~SlowStep() {
        constexpr u64 SLOW = 50000000ull;
        u64 took = prof::now() - started;
        if (took < SLOW) return;
        static std::atomic<int> printed{0};
        if (printed.fetch_add(1) < 60) log::warn("Slow frame: %s took %llu ms", what, static_cast<unsigned long long>(took / 1000000ull));
    }

    void waitFence(const Device &device, VkFence fence, const char *what) {
        // The fast path: one ordinary wait, as before. Only a wait that takes over a second goes on below.
        constexpr u64 SLICE = 1000000000ull;
        VkResult result = vkWaitForFences(device.handle, 1, &fence, VK_TRUE, SLICE);
        if (result == VK_SUCCESS) return;
        if (result != VK_TIMEOUT) check(result, "vkWaitForFences");
        const u64 limit = gpuWaitFailed.load(std::memory_order_relaxed) ? SLICE : gpuWaitLimitNanos();
        const u64 started = prof::now() - SLICE;
        u64 reported = 0;
        while (true) {
            u64 waited = prof::now() - started;
            if (limit && waited >= limit) {
                gpuWaitFailed.store(true, std::memory_order_relaxed);
                std::string message = log::format("The GPU did not finish %s within %llu ms (fence never signalled: the device "
                                                  "is hung or a submission waits for a semaphore that is never signalled)",
                                                  what, static_cast<unsigned long long>(waited / 1000000ull));
                log::error("%s", message.c_str());
                fail(message);
            }
            if (waited / 5000000000ull > reported) {
                reported = waited / 5000000000ull;
                log::warn("Still waiting for the GPU to finish %s after %llu ms", what,
                          static_cast<unsigned long long>(waited / 1000000ull));
            }
            result = vkWaitForFences(device.handle, 1, &fence, VK_TRUE, SLICE);
            if (result == VK_SUCCESS) {
                log::warn("The GPU finished %s after %llu ms", what,
                          static_cast<unsigned long long>((prof::now() - started) / 1000000ull));
                return;
            }
            if (result != VK_TIMEOUT) check(result, "vkWaitForFences");
        }
    }

    FrameResources::FrameResources(const Device &device) : device(device) {
        VkCommandPoolCreateInfo poolInfo{.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        poolInfo.flags = VK_COMMAND_POOL_CREATE_TRANSIENT_BIT;
        poolInfo.queueFamilyIndex = device.queueFamily;
        check(vkCreateCommandPool(device.handle, &poolInfo, nullptr, &pool), "vkCreateCommandPool");

        VkCommandBufferAllocateInfo bufferInfo{.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        bufferInfo.commandPool = pool;
        bufferInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        bufferInfo.commandBufferCount = 4;
        VkCommandBuffer buffers[4];
        check(vkAllocateCommandBuffers(device.handle, &bufferInfo, buffers), "vkAllocateCommandBuffers");
        setup = buffers[0];
        main = buffers[1];
        tailSetup = buffers[2];
        tailMain = buffers[3];

        VkFenceCreateInfo fenceInfo{.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        fenceInfo.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        check(vkCreateFence(device.handle, &fenceInfo, nullptr, &fence), "vkCreateFence");

        VkSemaphoreCreateInfo semaphoreInfo{.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        check(vkCreateSemaphore(device.handle, &semaphoreInfo, nullptr, &imageAvailable), "vkCreateSemaphore");

        if (device.transferQueue) {
            VkCommandPoolCreateInfo transferPoolInfo{.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
            transferPoolInfo.flags = VK_COMMAND_POOL_CREATE_TRANSIENT_BIT;
            transferPoolInfo.queueFamilyIndex = device.transferFamily;
            check(vkCreateCommandPool(device.handle, &transferPoolInfo, nullptr, &transferPool), "vkCreateCommandPool");
            VkCommandBufferAllocateInfo transferInfo{.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
            transferInfo.commandPool = transferPool;
            transferInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
            transferInfo.commandBufferCount = 1;
            check(vkAllocateCommandBuffers(device.handle, &transferInfo, &transfer), "vkAllocateCommandBuffers");
            VkSemaphoreCreateInfo doneInfo{.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            check(vkCreateSemaphore(device.handle, &doneInfo, nullptr, &transferDone), "vkCreateSemaphore");
        }

        if (device.timestampMask) {
            VkQueryPoolCreateInfo queryInfo{.sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};
            queryInfo.queryType = VK_QUERY_TYPE_TIMESTAMP;
            queryInfo.queryCount = 2;
            check(vkCreateQueryPool(device.handle, &queryInfo, nullptr, &timestamps), "vkCreateQueryPool");
            if (prof::enabled) {
                queryInfo.queryCount = ZONE_CAPACITY;
                check(vkCreateQueryPool(device.handle, &queryInfo, nullptr, &zones), "vkCreateQueryPool");
            }
        }
    }

    FrameResources::~FrameResources() {
        runReleases();
        if (timestamps) vkDestroyQueryPool(device.handle, timestamps, nullptr);
        if (zones) vkDestroyQueryPool(device.handle, zones, nullptr);
        if (transferDone) vkDestroySemaphore(device.handle, transferDone, nullptr);
        if (transferPool) vkDestroyCommandPool(device.handle, transferPool, nullptr);
        vkDestroySemaphore(device.handle, imageAvailable, nullptr);
        vkDestroyFence(device.handle, fence, nullptr);
        vkDestroyCommandPool(device.handle, pool, nullptr);
    }

    void FrameResources::await() {
        // A blocking wait costs a thread wake-up even when the frame is only microseconds from done, and at a few
        // thousand frames per second that is most waits. So look at the fence for a short while first.
        // (Looking at the fence for a while before blocking was tried and gained nothing: the wait is the GPU not
        // being done with the frame two back, not a slow wake-up.)
        waitFence(device, fence, "a frame");
        if (prof::enabled && submitNanos) {
            prof::total[prof::SUBMIT_TO_DONE] += prof::now() - submitNanos;
            prof::calls[prof::SUBMIT_TO_DONE]++;
            submitNanos = 0;
        }
        if (timed) {
            timed = false;
            u64 values[2];
            if (vkGetQueryPoolResults(device.handle, timestamps, 0, 2, sizeof(values), values, sizeof(u64),
                                      VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) {
                u64 ticks = (values[1] - values[0]) & device.timestampMask;
                static u64 previousEnd = 0;
                if (prof::enabled && previousEnd && values[0] > previousEnd) {
                    prof::total[prof::GPU_GAP] += static_cast<u64>(static_cast<double>(values[0] - previousEnd) * device.timestampPeriod);
                    prof::calls[prof::GPU_GAP]++;
                }
                previousEnd = values[1];
                u64 nanos = static_cast<u64>(static_cast<double>(ticks) * device.timestampPeriod);
                device.gpuNanos += nanos;
                if (prof::enabled) {
                    prof::total[prof::GPU] += nanos;
                    prof::calls[prof::GPU]++;
                }
            }
        }
        if (zoned) {
            zoned = false;
            u64 values[ZONE_CAPACITY];
            if (zoneCount > 1 && vkGetQueryPoolResults(device.handle, zones, 0, zoneCount, sizeof(u64) * zoneCount, values,
                                                       sizeof(u64), VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) {
                if (!zoneNames.empty()) {
                    struct Sum { double first = 0; int second = 0; double at = 0; };
                    static std::map<std::string, Sum> sums;
                    static int frames = 0;
                    zoneNames.resize(zoneCount);
                    for (u32 i = 1; i < zoneCount; i++) {
                        auto &sum = sums[zoneNames[i]];
                        sum.first += static_cast<double>((values[i] - values[i - 1]) & device.timestampMask) * device.timestampPeriod / 1000.0;
                        sum.second++;
                        sum.at += i;
                    }
                    frames++;
                    if (flags::get(flags::TRACE_DRAWS) <= 0 && frames >= 10) {
                        for (const auto &[name, sum]: sums) {
                            std::fprintf(stderr, "[trace] %7.2f us %6.1f x  place %3.0f  %s\n", sum.first / frames, static_cast<double>(sum.second) / frames, sum.at / sum.second, name.c_str());
                        }
                        std::fflush(stderr);
                        sums.clear();
                        frames = 0;
                    }
                }
                zoneNames.clear();
                for (u32 i = 1; i < zoneCount; i++) {
                    u64 ticks = (values[i] - values[i - 1]) & device.timestampMask;
                    int bucket = prof::ZONE + zoneKinds[i];
                    prof::total[bucket] += static_cast<u64>(static_cast<double>(ticks) * device.timestampPeriod);
                    prof::calls[bucket]++;
                }
            }
        }
        runReleases();
    }

    void FrameResources::reset() const {
        check(vkResetFences(device.handle, 1, &fence), "vkResetFences");
        check(vkResetCommandPool(device.handle, pool, 0), "vkResetCommandPool");
        if (transferPool) check(vkResetCommandPool(device.handle, transferPool, 0), "vkResetCommandPool");
    }

    void FrameResources::runReleases() {
        std::vector<std::function<void()> > pending;
        pending.swap(releases);
        for (auto &release: pending) release();
    }

    FrameStream::FrameStream(const Device &device, MemoryAllocator &allocator, u64 frameSize, u32 frames,
                             VkBufferUsageFlags usage, u64 slack, bool onCard)
        : frameSize(frameSize) {
        buffer = std::make_unique<GpuBuffer>(device, allocator, frameSize * frames + slack, usage,
                                             VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT |
                                             (onCard && device.cachedStreams() < 2 ? VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT : 0),
                                             device.streamMemory(), false, onCard);
        base = buffer->mapped();
    }
} // namespace at
