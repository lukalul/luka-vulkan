#include "vulkan/offscreen_presenter.h"

#include "core/log.h"
#include "render/renderer.h"
#include "vulkan/device.h"
#include "vulkan/memory.h"

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#else
#include <dlfcn.h>
#endif

namespace at {
    // More images than frames in flight: an image is drawn again only after the frame that last used it has finished.
    static u32 imageCount() { return Renderer::FRAMES + 1; }

    OffscreenPresenter::OffscreenPresenter(const Device &device, MemoryAllocator &allocator)
        : device(device), allocator(allocator) {
        format = VK_FORMAT_B8G8R8A8_UNORM;
        layout = VK_IMAGE_LAYOUT_GENERAL;
        blitTarget = true;
        readSource = true;
    }

    OffscreenPresenter::~OffscreenPresenter() = default;

    bool OffscreenPresenter::create(u32 requestedWidth, u32 requestedHeight, bool) {
        if (requestedWidth == 0 || requestedHeight == 0) return false;
        images.clear();
        views.clear();
        owned.clear();
        for (u32 i = 0; i < imageCount(); i++) {
            auto image = std::make_unique<GpuImage>(device, allocator, requestedWidth, requestedHeight, 1, format,
                                                    VK_IMAGE_ASPECT_COLOR_BIT,
                                                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                                                    VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
            images.push_back(image->handle);
            views.push_back(image->view);
            owned.push_back(std::move(image));
        }
        width = requestedWidth;
        height = requestedHeight;
        next = 0;
        log::info("Headless: drawing into %u offscreen images of %ux%u (no window, no swapchain)", imageCount(), width,
                  height);
        return true;
    }

    int OffscreenPresenter::acquire(VkSemaphore) {
        if (images.empty()) return -1;
        int index = static_cast<int>(next);
        next = (next + 1) % static_cast<u32>(images.size());
        return index;
    }

    void OffscreenPresenter::sync(SubmitSync &, VkCommandBuffer, u32, bool, bool) {
        // nothing to wait for (no acquire) and nothing to signal (no present)
    }

    bool OffscreenPresenter::present(u32) {
        return true;
    }

    PFN_vkGetInstanceProcAddr loadVulkanLoader() {
#ifdef _WIN32
        HMODULE library = LoadLibraryA("vulkan-1.dll");
        if (!library) return nullptr;
        return reinterpret_cast<PFN_vkGetInstanceProcAddr>(GetProcAddress(library, "vkGetInstanceProcAddr"));
#else
        void *library = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
        if (!library) library = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        if (!library) return nullptr;
        return reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(library, "vkGetInstanceProcAddr"));
#endif
    }
} // namespace at
