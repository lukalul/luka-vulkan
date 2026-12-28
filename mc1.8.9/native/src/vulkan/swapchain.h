#pragma once

#include "core/common.h"
#include "core/vk.h"
#include "vulkan/presenter.h"

#include <vector>

namespace at {
    class Device;

    class Swapchain final : public Presenter {
    public:
        Swapchain(const Device &device, VkSurfaceKHR surface);

        ~Swapchain() override;

        bool create(u32 requestedWidth, u32 requestedHeight, bool vsync) override;

        int acquire(VkSemaphore available) override;

        int acquireOrDefer(VkSemaphore available, bool mayDefer, bool &notReady) override;

        void sync(SubmitSync &sync, VkCommandBuffer commands, u32 index, bool first, bool presenting) override;

        bool present(u32 index) override;

        bool setVsync(bool) override { return true; }

        VkSwapchainKHR handle = VK_NULL_HANDLE;

    private:
        [[nodiscard]] VkFormat chooseFormat() const;

        [[nodiscard]] VkPresentModeKHR choosePresentMode(bool vsync) const;

        void destroyViews();

        void releaseHeld();

        const Device &device;
        VkSurfaceKHR surface;
        VkSemaphore available = VK_NULL_HANDLE;
        std::vector<VkSemaphore> renderFinished;
        // luka: window image acquired with a fence (acquireOrDefer) and not used yet; -1 = none
        VkFence acquireFence = VK_NULL_HANDLE;
        int held = -1;
        bool fifo = true;
        u64 shownAt = 0; // for screenReady

        [[nodiscard]] bool gpuIdle() const;

        [[nodiscard]] bool screenReady() const;
    };
} // namespace at
