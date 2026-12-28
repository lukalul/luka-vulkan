#pragma once

#include "core/common.h"
#include "core/vk.h"

#include <atomic>
#include <vector>

namespace at {
    struct SubmitSync {
        VkSemaphore waits[4]{};
        u64 waitValues[4]{};
        VkPipelineStageFlags waitStages[4]{};
        u32 waitCount = 0;
        VkSemaphore signals[2]{};
        u64 signalValues[2]{};
        u32 signalCount = 0;
        bool timeline = false;

        void wait(VkSemaphore semaphore, VkPipelineStageFlags stage, u64 value = 0) {
            waits[waitCount] = semaphore;
            waitStages[waitCount] = stage;
            waitValues[waitCount] = value;
            waitCount++;
        }

        void signal(VkSemaphore semaphore, u64 value = 0) {
            signals[signalCount] = semaphore;
            signalValues[signalCount] = value;
            signalCount++;
        }
    };

    class Presenter {
    public:
        virtual ~Presenter() = default;

        virtual bool create(u32 requestedWidth, u32 requestedHeight, bool vsync) = 0;

        virtual int acquire(VkSemaphore available) = 0;

        // luka (2026-12-05): like acquire, but when mayDefer is set and the window has no image free yet, returns
        // NOT_READY at once instead of making the frame wait (the caller then does not show that frame). Presenters
        // that cannot tell just acquire. notReady says whether the image was not free yet (deferred or waited for).
        static constexpr int NOT_READY = -2;

        virtual int acquireOrDefer(VkSemaphore available, bool mayDefer, bool &notReady) {
            notReady = false;
            return acquire(available);
        }

        // luka: set per frame by the renderer. The fence of the frame before: signalled = the GPU has nothing left to do
        VkFence previousFrame = VK_NULL_HANDLE;
        // the screen was seen holding images back (Renderer::SCREEN_HELD_NANOS): defer whenever the GPU is idle too
        bool screenHolds = false;
        // how long this frame waited for a window image while the GPU was idle, so for the screen alone
        u64 screenWait = 0;

        virtual void sync(SubmitSync &sync, VkCommandBuffer commands, u32 index, bool first, bool presenting) = 0;

        virtual bool present(u32 index) = 0;

        virtual bool setVsync(bool enabled) = 0;

        VkFormat format = VK_FORMAT_B8G8R8A8_UNORM;
        VkImageLayout layout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        std::atomic<bool> blitTarget{false};
        // Whether the window's images can be copied from (a reader of a frame drawn straight into the window needs it)
        std::atomic<bool> readSource{false};
        u32 width = 0;
        u32 height = 0;
        std::vector<VkImage> images;
        std::vector<VkImageView> views;
    };
} // namespace at
