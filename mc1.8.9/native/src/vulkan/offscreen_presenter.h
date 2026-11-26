#pragma once

#include "core/common.h"
#include "core/vk.h"
#include "vulkan/presenter.h"

#include <memory>
#include <vector>

namespace at {
    class Device;
    class GpuImage;
    class MemoryAllocator;

    /**
     * luka: the "window" of a headless game (-Dluka.headless=true, replay renders with no window at all). There is no
     * surface and no swapchain: frames land in images of its own, which nobody shows. Everything that reads the window
     * (glReadPixels on framebuffer 0, direct drawing) works on them as on swapchain images. Presenting does nothing.
     */
    class OffscreenPresenter final : public Presenter {
    public:
        OffscreenPresenter(const Device &device, MemoryAllocator &allocator);

        ~OffscreenPresenter() override;

        bool create(u32 requestedWidth, u32 requestedHeight, bool vsync) override;

        int acquire(VkSemaphore available) override;

        void sync(SubmitSync &sync, VkCommandBuffer commands, u32 index, bool first, bool presenting) override;

        bool present(u32 index) override;

        bool setVsync(bool) override { return true; }

    private:
        const Device &device;
        MemoryAllocator &allocator;
        std::vector<std::unique_ptr<GpuImage>> owned;
        u32 next = 0;
    };

    /** The system Vulkan loader's vkGetInstanceProcAddr, for a headless game (no SDL window to ask); null when missing. */
    PFN_vkGetInstanceProcAddr loadVulkanLoader();
} // namespace at
