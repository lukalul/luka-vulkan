#pragma once

#include "core/common.h"
#include "core/vk.h"

#include <atomic>
#include <condition_variable>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace at {
    class Device;

    /*
     * luka: a Vulkan pipeline cache kept in a file. The file used to be written only when the game was closed normally,
     * so after a crash or a killed game everything was compiled again. Now a low-priority thread also writes it some
     * seconds after new pipelines were made, to a temporary file that is then renamed over the old one. What the driver
     * gets back is checked first: a file made by another graphics card or driver version is left out.
     */
    class PipelineCache {
    public:
        PipelineCache(const Device &device, std::string file);

        /** Stops the writer and writes what is not in the file yet. */
        ~PipelineCache();

        PipelineCache(const PipelineCache &) = delete;

        PipelineCache &operator=(const PipelineCache &) = delete;

        /**
         * vkCreateGraphicsPipelines / vkCreateComputePipelines with this cache; any thread. On Windows an access
         * violation inside the driver's shader compiler does not end the game: the pipeline is made again without the
         * cache and without optimization, and when that dies too the result is VK_ERROR_UNKNOWN. A driver that died once
         * may never answer again (it can have died with its lock held), so from then on it is asked on a thread of its
         * own and only waited for RETRY_MS; after that no pipeline is made any more, VK_ERROR_UNKNOWN at once.
         */
        VkResult create(VkGraphicsPipelineCreateInfo info, VkPipeline *pipeline);

        VkResult create(VkComputePipelineCreateInfo info, VkPipeline *pipeline);

        /** The driver died in a shader and did not answer the next time: what is not made yet is never made. */
        [[nodiscard]] bool isStuck() const { return stuck.load(std::memory_order_acquire); }

        /** Ends the writer thread; nothing is written by itself after this. */
        void stop();

        /** Writes the file now if the cache holds something else than the file. */
        void save();

        /** Written to in the same go as the cache (the list of pipelines to prepare at the next start). Set once, early. */
        std::function<void()> alongside;

        /** Replaces a file in one step: whoever reads it finds the old one or the whole new one. */
        static bool replaceFile(const std::string &file, const std::vector<char> &bytes);

        static std::vector<char> readFile(const std::string &file);

    private:
        // pipelines come in bursts (joining a world, a new shader pack); one write for the whole burst
        static constexpr u32 SAVE_DELAY_MS = 10'000;
        static constexpr u32 RETRY_MS = 2'000;
        // a file that has collected more than this from old packs and settings is started over
        static constexpr std::size_t LARGEST_FILE = 128u << 20;

        [[nodiscard]] bool usable(const std::vector<char> &bytes) const;

        void made(u64 nanos, const VkPipelineCreationFeedback &feedback);

        template<typename Info, typename Call>
        VkResult guarded(Info &info, VkPipeline *pipeline, Call call);

        template<typename Info, typename Call>
        VkResult again(const Info &info, VkPipeline *pipeline, Call call);

        void faulted();

        void work();

        const Device &device;
        std::string file;
        VkPipelineCache cache = VK_NULL_HANDLE;
        u32 delay = SAVE_DELAY_MS;

        std::mutex writing;
        u64 savedHash = 0;

        std::mutex lock;
        std::condition_variable wake;
        bool changed = false;
        bool stopping = false;
        std::thread writer;

        // set for good once the driver died in a call with the cache: it may have left the cache half changed or locked
        std::atomic<bool> broken{false};
        std::atomic<bool> stuck{false};

        std::atomic<u32> madeCount{0};
        std::atomic<u32> foundCount{0};
        std::atomic<u64> madeNanos{0};
        std::atomic<u64> slowestNanos{0};
    };
} // namespace at
