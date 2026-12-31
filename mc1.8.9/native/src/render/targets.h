#pragma once

#include <cstdlib>
#include "core/common.h"
#include "core/vk.h"
#include "render/texture.h"
#include "vulkan/memory.h"
#include "vulkan/presenter.h"

#include <memory>
#include <vector>

namespace at {
    class Device;
    class RenderPassType;

    class DrawTarget {
    public:
        explicit DrawTarget(RenderPassType &pass) : pass(pass) {
        }

        virtual ~DrawTarget() = default;

        [[nodiscard]] virtual u32 width() const = 0;

        [[nodiscard]] virtual u32 height() const = 0;

        virtual VkFramebuffer framebuffer() = 0;

        [[nodiscard]] virtual VkAttachmentLoadOp loadOp() const = 0;

        [[nodiscard]] virtual VkAttachmentLoadOp depthLoadOp() const { return loadOp(); }

        virtual void passStarted() {
        }

        virtual VkRenderPass renderPass(VkAttachmentLoadOp colorLoad, VkAttachmentLoadOp depthLoad);

        [[nodiscard]] virtual u32 depthAttachmentIndex() const { return 1; }

        [[nodiscard]] virtual bool ignoresColorClear() const { return false; }

        [[nodiscard]] virtual bool hasDepth() const;

        RenderPassType &pass;
    };

    class Framebuffer final : public DrawTarget {
    public:
        Framebuffer(const Device &device, MemoryAllocator &allocator, RenderPassType &pass, u32 width, u32 height);

        ~Framebuffer() override;

        [[nodiscard]] u32 width() const override { return widthValue; }
        [[nodiscard]] u32 height() const override { return heightValue; }
        VkFramebuffer framebuffer() override { return handle; }
        [[nodiscard]] VkAttachmentLoadOp loadOp() const override { return VK_ATTACHMENT_LOAD_OP_LOAD; }

        std::unique_ptr<GpuImage> color;
        std::unique_ptr<GpuImage> depth;
        Texture texture;

    private:
        const Device &device;
        u32 widthValue;
        u32 heightValue;
        VkFramebuffer handle = VK_NULL_HANDLE;
    };

    using WindowSizeFunction = bool (*)(void *window, int *width, int *height);

    class SurfaceTarget final : public DrawTarget {
    public:
        SurfaceTarget(const Device &device, MemoryAllocator &allocator, void *window, WindowSizeFunction windowSize,
                      RenderPassType &pass,
                      Presenter &presenter);

        ~SurfaceTarget() override;

        [[nodiscard]] u32 width() const override;

        [[nodiscard]] u32 height() const override;

        VkFramebuffer framebuffer() override;

        [[nodiscard]] VkAttachmentLoadOp loadOp() const override {
            return startedThisFrame || written ? VK_ATTACHMENT_LOAD_OP_LOAD : VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        }

        [[nodiscard]] VkAttachmentLoadOp depthLoadOp() const override {
            return startedThisFrame ? VK_ATTACHMENT_LOAD_OP_LOAD : VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        }

        bool acquireImage() { return imageIndex >= 0 || acquire(); }

        [[nodiscard]] bool blitTarget() const { return presenter.blitTarget; }
        [[nodiscard]] bool readSource() const { return presenter.readSource; }

        void markWritten() { written = true; }

        void passStarted() override { startedThisFrame = true; }

        [[nodiscard]] VkImage image() const;

        [[nodiscard]] VkImageLayout layout() const { return presenter.layout; }

        void sync(SubmitSync &sync, VkCommandBuffer commands, bool presenting);

        bool present();

        void endFrame();

        void setVsync(bool enabled) {
            if (vsync != enabled && presenter.setVsync(enabled)) valid = false;
            vsync = enabled;
        }

        [[nodiscard]] bool vsyncEnabled() const { return vsync; }

        int imageIndex = -1;
        // luka: called just before the window image is first asked for in a frame (Renderer::splitSubmit)
        void (*beforeAcquire)(void *) = nullptr;
        void *beforeAcquireOwner = nullptr;
        bool waited = false;
        VkSemaphore acquireSemaphore = VK_NULL_HANDLE;
        // luka: whether a frame whose window image is not free yet may go unshown (set per frame by the renderer)
        bool mayDefer = false;
        // luka: the fence of the frame before, and whether the screen holds images back (Presenter::screenHolds)
        VkFence previousFrame = VK_NULL_HANDLE;
        bool screenHolds = false;
        // the longest wait for the screen alone since the renderer last looked (it clears it)
        u64 screenWait = 0;
        // frames whose window image was not free yet when asked for (the renderer reads and clears it)
        u32 notReadyFrames = 0;
        // luka: the last frame was shown less than PRESENT_GAP_US ago: this one is drawn but not shown (set per frame)
        bool paceHold = false;
        [[nodiscard]] bool deferredThisFrame() const { return deferred; }

    private:
        bool acquire();

        bool recreate();

        [[nodiscard]] bool sizeMatches() const;

        void destroyResources();

        const Device &device;
        MemoryAllocator &allocator;
        void *window;
        WindowSizeFunction windowSize;
        Presenter &presenter;
        std::vector<VkFramebuffer> framebuffers;
        std::unique_ptr<GpuImage> depth;
        bool valid = false;
        bool startedThisFrame = false;
        bool deferred = false;
        bool written = false;
        // Off until the game says otherwise. On Windows with NVIDIA a window whose first swapchain was FIFO keeps showing
        // its frames the slow way for good (about 200 us a frame instead of about 100), also after a new IMMEDIATE
        // swapchain. FIFO later on does no harm. ASTATINE_START_VSYNC=1 = the old start, to compare.
        bool vsync = [] {
            const char *value = std::getenv("ASTATINE_START_VSYNC");
            return value && value[0] == '1';
        }();
        u32 frameCounter = 0; // luka diagnostic

    };
} // namespace at
