#include "vulkan/swapchain.h"

#include <cstdlib>
#include <thread>

#include "core/error.h"
#include "core/flags.h"
#include "core/log.h"
#include "core/prof.h"
#include "vulkan/device.h"
#include "vulkan/frame.h"

#ifdef _WIN32
extern "C" void astatineLoadProxyFromRenderer();
#endif

namespace at {
    Swapchain::Swapchain(const Device &device, VkSurfaceKHR surface) : device(device), surface(surface) {
        format = chooseFormat();
        layout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        VkFenceCreateInfo fenceInfo{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(device.handle, &fenceInfo, nullptr, &acquireFence), "vkCreateFence");
    }

    Swapchain::~Swapchain() {
        releaseHeld();
        if (acquireFence) vkDestroyFence(device.handle, acquireFence, nullptr);
        destroyViews();
        if (handle) vkDestroySwapchainKHR(device.handle, handle, nullptr);
    }

    bool Swapchain::create(u32 requestedWidth, u32 requestedHeight, bool vsync) {
        releaseHeld(); // an image kept from the old swapchain is not used any more
        VkSurfaceCapabilitiesKHR capabilities;
        check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(device.physical, surface, &capabilities),
              "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
        VkExtent2D current = capabilities.currentExtent;
        u32 extentWidth = current.width == 0xFFFFFFFFu
                              ? clamp(requestedWidth, capabilities.minImageExtent.width,
                                      capabilities.maxImageExtent.width)
                              : current.width;
        u32 extentHeight = current.height == 0xFFFFFFFFu
                               ? clamp(requestedHeight, capabilities.minImageExtent.height,
                                       capabilities.maxImageExtent.height)
                               : current.height;
        if (extentWidth == 0 || extentHeight == 0) return false;

        // luka (2026-12-02): ASTATINE_SWAP_IMAGES=N asks for the driver's minimum + N window images (default 1)
        static const u32 extraImages = [] {
            const char *value = std::getenv("ASTATINE_SWAP_IMAGES");
            long n = value ? std::strtol(value, nullptr, 10) : 1;
            return static_cast<u32>(n < 0 ? 0 : n > 6 ? 6 : n);
        }();
        u32 imageCount = capabilities.minImageCount + extraImages;
        if (capabilities.maxImageCount > 0 && imageCount > capabilities.maxImageCount)
            imageCount = capabilities.maxImageCount;
        VkCompositeAlphaFlagBitsKHR compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
        if (!(capabilities.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)) {
            u32 supported = capabilities.supportedCompositeAlpha;
            compositeAlpha = static_cast<VkCompositeAlphaFlagBitsKHR>(supported & (~supported + 1));
        }

        VkSwapchainKHR old = handle;
        VkSwapchainCreateInfoKHR info{.sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
        info.surface = surface;
        info.minImageCount = imageCount;
        info.imageFormat = format;
        info.imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
        info.imageExtent = {.width = extentWidth, .height = extentHeight};
        info.imageArrayLayers = 1;
        info.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | (
                              capabilities.supportedUsageFlags & (VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                                                                  VK_IMAGE_USAGE_TRANSFER_DST_BIT));
        blitTarget = (capabilities.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT) != 0;
        readSource = (capabilities.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_SRC_BIT) != 0;
        info.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
        info.preTransform = capabilities.currentTransform;
        info.compositeAlpha = compositeAlpha;
        info.presentMode = choosePresentMode(vsync);
        fifo = info.presentMode == VK_PRESENT_MODE_FIFO_KHR;
        // luka: VkSurfaceFullScreenExclusiveInfoEXT with DISALLOWED (declared here: the Win32 Vulkan header is not used)
        struct FullScreenExclusiveInfo {
            VkStructureType sType;
            const void *pNext;
            int32_t fullScreenExclusive;
        } exclusiveInfo{static_cast<VkStructureType>(1000255000), nullptr, 2};
        if (device.fullScreenExclusiveOff) info.pNext = &exclusiveInfo;
        info.clipped = VK_TRUE;
        info.oldSwapchain = old;
        VkSwapchainKHR created;
        check(vkCreateSwapchainKHR(device.handle, &info, nullptr, &created), "vkCreateSwapchainKHR");
#ifdef _WIN32
        // The GL proxy is loaded after the first window swapchain exists: loading opengl32.dll before the
        // driver has created one makes vkCreateSwapchainKHR fail with VK_ERROR_INITIALIZATION_FAILED.
        astatineLoadProxyFromRenderer();
#endif
        destroyViews();
        if (old) vkDestroySwapchainKHR(device.handle, old, nullptr);
        handle = created;
        width = extentWidth;
        height = extentHeight;

        uint32_t count = 0;
        check(vkGetSwapchainImagesKHR(device.handle, handle, &count, nullptr), "vkGetSwapchainImagesKHR");
        images.resize(count);
        log::info("Window: %u images, present mode %s", count,
                  info.presentMode == VK_PRESENT_MODE_IMMEDIATE_KHR ? "immediate"
                  : info.presentMode == VK_PRESENT_MODE_MAILBOX_KHR ? "mailbox"
                  : fifo ? "fifo" : "other");
        check(vkGetSwapchainImagesKHR(device.handle, handle, &count, images.data()), "vkGetSwapchainImagesKHR");
        views.resize(count);
        renderFinished.resize(count);
        for (VkSemaphore &semaphore: renderFinished) {
            VkSemaphoreCreateInfo semaphoreInfo{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            check(vkCreateSemaphore(device.handle, &semaphoreInfo, nullptr, &semaphore), "vkCreateSemaphore");
        }
        for (u32 i = 0; i < count; i++) {
            VkImageViewCreateInfo viewInfo{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
            viewInfo.image = images[i];
            viewInfo.viewType = VK_IMAGE_VIEW_TYPE_2D;
            viewInfo.format = format;
            viewInfo.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            check(vkCreateImageView(device.handle, &viewInfo, nullptr, &views[i]), "vkCreateImageView");
        }
        return true;
    }

    int Swapchain::acquire(VkSemaphore semaphore) {
        if (held >= 0) { // kept by acquireOrDefer before the old path was switched back on: use it up first
            bool notReady = false;
            return acquireOrDefer(semaphore, false, notReady);
        }
        available = semaphore;
        uint32_t index = 0;
        // luka: bounded like the fence waits (waitFence): a window image that never comes back is logged and handled
        // like an out-of-date swapchain (recreated, the frame is not shown), instead of a game hung without a word
        const u64 limit = gpuWaitLimitNanos();
        VkResult result = vkAcquireNextImageKHR(device.handle, handle, limit ? limit : ~0ull, semaphore, VK_NULL_HANDLE, &index);
        if (result == VK_TIMEOUT || result == VK_NOT_READY) {
            log::error("No window image became free within %llu ms (vkAcquireNextImageKHR); recreating the swapchain",
                       static_cast<unsigned long long>(limit / 1000000ull));
            return -1;
        }
        if (result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR) return static_cast<int>(index);
        if (result == VK_ERROR_OUT_OF_DATE_KHR) return -1;
        throw VulkanError(result, "vkAcquireNextImageKHR");
    }

    bool Swapchain::gpuIdle() const {
        return previousFrame && vkGetFenceStatus(device.handle, previousFrame) == VK_SUCCESS;
    }

    // luka test switch SCREEN_US
    bool Swapchain::screenReady() const {
        const u64 every = static_cast<u64>(flags::get(flags::SCREEN_US)) * 1000ull;
        return !every || prof::now() - shownAt >= every;
    }

    /*
     * luka: ~4-7k FPS on Windows, ~10x that on Linux. On Windows (NVIDIA, a window, IMMEDIATE)
     * the screen gives a window image back ~190 us after it was shown, and every frame's copy into the window waited
     * for that on the GPU: the frame rate could not pass ~5,000 whatever was drawn (rig, sky view: 4,200 FPS, GPU
     * "busy" 220 us of which 190 was that wait; showing every 8th frame: 11,500). Linux's compositors hand images
     * back at once. So the image is now asked for with a fence, and while frames are fast (the caller's mayDefer) a
     * frame whose image is not free yet is drawn but not shown: the image is kept for the next frame, which is newer.
     * What reaches the screen is always the newest finished frame, as with MAILBOX; nothing waits longer than before.
     * VSync (FIFO) keeps the old path, where waiting for the image is the pacing. ASTATINE_PRESENT_DEFER=0 (live flag
     * PRESENT_DEFER, SurfaceTarget::acquire) = the old path.
     */
    int Swapchain::acquireOrDefer(VkSemaphore semaphore, bool mayDefer, bool &notReady) {
        notReady = false;
        screenWait = 0;
        if (fifo && held < 0) return acquire(semaphore);
        // Some screens (flip-model windows without tearing, drivers set to do the same) take a new image only at their
        // refresh, so images come back at a multiple of it: 800 a second at 400 Hz. Waiting for them made that the
        // frame rate, and because such a frame is no longer "fast", mayDefer never came on again. So a wait that goes on while
        // the GPU has nothing to do is counted (screenWait), and once it is known (screenHolds) such frames go unshown.
        const u64 limit = gpuWaitLimitNanos();
        u64 started = 0, idleSince = 0;
        const auto defer = [&] { return mayDefer || (screenHolds && gpuIdle()); };
        const auto waiting = [&] {
            const u64 now = prof::now();
            if (!started) started = now;
            if (!idleSince && gpuIdle()) idleSince = now;
            return now - started;
        };
        while (held < 0) {
            uint32_t index = 0;
            const u64 slice = started ? 100'000ull : 0ull;
            VkResult result = vkAcquireNextImageKHR(device.handle, handle, slice, VK_NULL_HANDLE, acquireFence, &index);
            if (result == VK_TIMEOUT || result == VK_NOT_READY) {
                notReady = true;
                if (defer()) return NOT_READY;
                const u64 waited = waiting();
                if (limit && waited >= limit) {
                    log::error("No window image became free within %llu ms (vkAcquireNextImageKHR); recreating the swapchain",
                               static_cast<unsigned long long>(limit / 1000000ull));
                    return -1;
                }
                continue;
            }
            if (result == VK_ERROR_OUT_OF_DATE_KHR) return -1;
            if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) throw VulkanError(result, "vkAcquireNextImageKHR");
            held = static_cast<int>(index);
        }
        VkResult status = vkGetFenceStatus(device.handle, acquireFence);
        if (status != VK_SUCCESS && status != VK_NOT_READY) check(status, "vkGetFenceStatus");
        if (status == VK_NOT_READY || !screenReady()) {
            notReady = true;
            if (defer()) return NOT_READY;
            waiting();
            if (!idleSince && previousFrame) {
                // whichever comes first: the GPU done with the frame before, or the image
                VkFence either[2] = {acquireFence, previousFrame};
                vkWaitForFences(device.handle, 2, either, VK_FALSE, 1'000'000'000ull);
                waiting();
            }
            // the GPU is done now and the image is still not here: the screen has it
            if (screenHolds && idleSince && (vkGetFenceStatus(device.handle, acquireFence) == VK_NOT_READY || !screenReady())) return NOT_READY;
            waitFence(device, acquireFence, "a window image");
            while (!screenReady()) {
                waiting();
                if (screenHolds && idleSince) return NOT_READY;
                std::this_thread::yield();
            }
        }
        if (idleSince) screenWait = prof::now() - idleSince;
        check(vkResetFences(device.handle, 1, &acquireFence), "vkResetFences");
        available = VK_NULL_HANDLE; // the image is free already: the frame has nothing to wait for
        int index = held;
        held = -1;
        return index;
    }

    void Swapchain::releaseHeld() {
        if (held < 0) return;
        held = -1;
        // A kept image from a swapchain being replaced (resize, minimise): its fence should come soon. If a driver
        // never signals it, the fence is left alone (a fence with a signal still due must not be reset or destroyed)
        // and a new one is made, instead of the game stopping at the hang check.
        if (vkWaitForFences(device.handle, 1, &acquireFence, VK_TRUE, 500'000'000ull) == VK_SUCCESS) {
            vkResetFences(device.handle, 1, &acquireFence);
            return;
        }
        log::warn("A kept window image was not given back within 500 ms; using a new fence");
        VkFenceCreateInfo fenceInfo{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(device.handle, &fenceInfo, nullptr, &acquireFence), "vkCreateFence");
    }

    void Swapchain::sync(SubmitSync &sync, VkCommandBuffer, u32 index, bool first, bool presenting) {
        if (first && available)
            sync.wait(available, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT);
        if (presenting) sync.signal(renderFinished[index]);
    }

    bool Swapchain::present(u32 index) {
        VkSemaphore semaphore = renderFinished[index];
        VkPresentInfoKHR info{.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        info.waitSemaphoreCount = 1;
        info.pWaitSemaphores = &semaphore;
        info.swapchainCount = 1;
        info.pSwapchains = &handle;
        info.pImageIndices = &index;
        VkResult result;
        {
            SlowStep slow("showing the frame in the window");
            result = vkQueuePresentKHR(device.queue, &info);
        }
        if (flags::get(flags::SCREEN_US)) shownAt = prof::now();
        if (result == VK_SUCCESS) return true;
        if (result == VK_SUBOPTIMAL_KHR || result == VK_ERROR_OUT_OF_DATE_KHR) return false;
        throw VulkanError(result, "vkQueuePresentKHR");
    }

    void Swapchain::destroyViews() {
        for (VkImageView view: views) vkDestroyImageView(device.handle, view, nullptr);
        views.clear();
        for (VkSemaphore semaphore: renderFinished) vkDestroySemaphore(device.handle, semaphore, nullptr);
        renderFinished.clear();
    }

    VkFormat Swapchain::chooseFormat() const {
        uint32_t count = 0;
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical, surface, &count, nullptr),
              "vkGetPhysicalDeviceSurfaceFormatsKHR");
        std::vector<VkSurfaceFormatKHR> formats(count);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical, surface, &count, formats.data()),
              "vkGetPhysicalDeviceSurfaceFormatsKHR");
        if (count == 1 && formats[0].format == VK_FORMAT_UNDEFINED) return VK_FORMAT_B8G8R8A8_UNORM;
        for (VkFormat preferred: {
                 VK_FORMAT_B8G8R8A8_UNORM, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_A8B8G8R8_UNORM_PACK32
             }) {
            for (const auto &candidate: formats) {
                if (candidate.format == preferred && candidate.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                    return
                            preferred;
            }
        }
        return formats[0].format;
    }

    VkPresentModeKHR Swapchain::choosePresentMode(bool vsync) const {
        if (vsync) return VK_PRESENT_MODE_FIFO_KHR;
        // luka test switch: ASTATINE_FORCE_FIFO=1 waits for the display with VSync off, like a screen-captured window
        if (const char *forced = std::getenv("ASTATINE_FORCE_FIFO"); forced && forced[0] == '1') return VK_PRESENT_MODE_FIFO_KHR;
        uint32_t count = 0;
        vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical, surface, &count, nullptr);
        std::vector<VkPresentModeKHR> modes(count);
        vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical, surface, &count, modes.data());
        for (VkPresentModeKHR preferred: {std::getenv("ASTATINE_FORCE_MAILBOX") ? VK_PRESENT_MODE_MAILBOX_KHR : VK_PRESENT_MODE_IMMEDIATE_KHR,
                                           VK_PRESENT_MODE_MAILBOX_KHR}) {
            for (VkPresentModeKHR mode: modes) {
                if (mode == preferred) return preferred;
            }
        }
        return VK_PRESENT_MODE_FIFO_KHR;
    }
} // namespace at
