#include "core/flags.h"
#include "render/renderer.h"

#include "core/crash.h"
#include "core/error.h"
#include "core/log.h"
#include "core/prof.h"
#include "render/geometry.h"
#include "render/pipeline_key.h"
#include "render/pipelines.h"
#include "render/targets.h"
#include "render/texture.h"
#include "backend/backend.h"
#include "terrain/terrain.h"
#include "vulkan/descriptors.h"
#include "vulkan/device.h"
#include "vulkan/frame.h"
#include "vulkan/instance.h"
#include "vulkan/memory.h"
#include "vulkan/render_pass.h"
#include "vulkan/dxgi_presenter.h"
#include "vulkan/offscreen_presenter.h"
#include "vulkan/swapchain.h"

#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <optional>

namespace at {
    Renderer *Renderer::instance = nullptr;
    static std::unique_ptr<Instance> vulkanInstance;
    static VkSurfaceKHR windowSurface = VK_NULL_HANDLE;
    static WindowSystem windowSystem;

    const Instance &Renderer::vulkan() {
        return *at::vulkanInstance;
    }

    Context::Context() = default;

    Context::~Context() = default;

    void Renderer::initialize(const WindowSystem &system, bool validation, std::string cacheFile) {
        if (instance) fail("Renderer is already initialized");
        crash::install();
        try {
            initializeSteps(system, validation, std::move(cacheFile));
        } catch (const std::exception &error) {
            std::string line = std::string("Renderer startup failed: ") + error.what();
            crash::print(line.c_str());
            throw;
        }
    }

    // Each step prints its result to stderr (flushed), so a start that dies inside a driver still shows how far it got.
    void Renderer::initializeSteps(const WindowSystem &system, bool validation, std::string cacheFile) {
        windowSystem = system;
        // luka: headless (no surface functions given): no window to draw into, frames go to offscreen images
        bool headless = !system.createSurface;
        PFN_vkGetInstanceProcAddr getInstanceProcAddr = headless ? loadVulkanLoader() : system.getInstanceProcAddr();
        if (!getInstanceProcAddr) fail(headless ? "No Vulkan loader (vulkan-1 / libvulkan.so.1)" : "SDL has no Vulkan loader");
        std::vector<std::string> extensions;
        if (!headless) {
            u32 count = 0;
            const char *const*names = system.getInstanceExtensions(&count);
            if (!names) fail("SDL has no Vulkan support");
            extensions.assign(names, names + count);
        }
        {
            crash::Step step("Vulkan instance");
            vulkanInstance = std::make_unique<Instance>(getInstanceProcAddr, extensions, validation);
            step.done();
        }
        if (headless) {
            log::info("Headless: no window surface");
        } else {
            crash::Step step("window surface");
            if (!system.createSurface(system.window, vulkanInstance->handle, nullptr, &windowSurface))
                fail("Unable to create a Vulkan surface");
            step.done();
        }
        try {
            new Renderer(windowSurface, system, std::move(cacheFile));
        } catch (...) {
            // the half-made renderer is gone; nothing may reach it through instance
            instance = nullptr;
            throw;
        }
        crash::Step step("render thread");
        instance->startThread();
        step.done();
    }

    void Renderer::shutdown() {
        if (instance) {
            instance->stopThread();
            delete instance;
            instance = nullptr;
            crash::cleanExit();
        }
        if (vulkanInstance) {
            if (windowSurface) windowSystem.destroySurface(vulkanInstance->handle, windowSurface, nullptr);
            windowSurface = VK_NULL_HANDLE;
            vulkanInstance.reset();
        }
    }

    static std::unique_ptr<Presenter> createPresenter(const Device &device, VkSurfaceKHR surface,
                                                      const WindowSystem &system, MemoryAllocator &allocator) {
        if (surface == VK_NULL_HANDLE) return std::make_unique<OffscreenPresenter>(device, allocator); // luka: headless
#ifdef _WIN32
        // The plain Vulkan swapchain is the default. ASTATINE_PRESENTER=dxgi presents through a DXGI flip swapchain
        // instead, which is what Windows needs to give a borderless window its own overlay plane. That path used to
        // copy every frame and cost a fixed ~0.8 ms (a cap of ~1,250 FPS on an RTX 3070). It now draws straight into
        // the back buffers and presents on its own thread; what is left is the DXGI Present call itself (~0.27 ms on
        // that thread), a cap of ~2,900 FPS against ~5,000 for the plain swapchain on the same scene.
        const char *presenterChoice = std::getenv("ASTATINE_PRESENTER");
        bool useDxgi = presenterChoice && std::strcmp(presenterChoice, "dxgi") == 0;
        if (useDxgi && device.interop && system.nativeWindow) {
            int width = 0, height = 0;
            system.windowSize(system.window, &width, &height);
            try {
                auto presenter = std::make_unique<DxgiPresenter>(device, system.nativeWindow,
                                                                 static_cast<u32>(std::max(width, 1)),
                                                                 static_cast<u32>(std::max(height, 1)));
                log::info("Presenting through a DXGI swapchain");
                return presenter;
            } catch (const std::exception &error) {
                log::warn("DXGI presentation is unavailable, using the Vulkan swapchain: %s", error.what());
            }
        }
#endif
        return std::make_unique<Swapchain>(device, surface);
    }

    Renderer::Renderer(VkSurfaceKHR surfaceHandle, const WindowSystem &system, std::string cacheFile) {
        instance = this;
        contextValue = std::make_unique<Context>();
        Context &context = *contextValue;
        crash::Step deviceStep("Vulkan device");
        context.device = std::make_unique<Device>(*vulkanInstance, surfaceHandle);
        Device &device = *context.device;
        deviceStep.done(device.bindless ? "bindless textures" : "bound textures");
        crash::Step resourcesStep("shaders, samplers, texture table, geometry");
        context.allocator = std::make_unique<MemoryAllocator>(device);
        context.shaders = std::make_unique<ShaderLibrary>(device);
        context.pipelines = std::make_unique<Pipelines>(device, *context.shaders, std::move(cacheFile));
        context.samplers = std::make_unique<Samplers>(device);
        if (device.bindless) {
            context.textures = std::make_unique<BindlessTextureTable>(device, context.pipelines->textureSetLayout);
        } else {
            context.textures = std::make_unique<BoundTextureTable>(device, context.pipelines->textureSetLayout);
        }
        context.geometry = std::make_unique<GeometryArena>(device, *context.allocator);
        resourcesStep.done();

        crash::Step streamsStep("frame resources and streams");
        for (u32 i = 0; i < FRAMES; i++) frames.push_back(std::make_unique<FrameResources>(device));
        createTables(false); // before the big stream, which takes what is left of the fast memory
        stream = std::make_unique<FrameStream>(device, *context.allocator, STREAM_SIZE, FRAMES,
                                               VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT |
                                               VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
                                               |
                                               VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        streamsStep.done();
        crash::Step passesStep("render passes and presenter");
        offscreenDepthPass = std::make_unique<RenderPassType>(device, RenderPassType::Kind::Offscreen, 0,
                                                              VK_FORMAT_B8G8R8A8_UNORM,
                                                              device.depthFormat);
        offscreenColorPass = std::make_unique<RenderPassType>(device, RenderPassType::Kind::Offscreen, 1,
                                                              VK_FORMAT_B8G8R8A8_UNORM,
                                                              VK_FORMAT_UNDEFINED);
        // luka: float colour target for mods that accumulate frames (motion blur history, subframe)
        offscreenFloatPass = std::make_unique<RenderPassType>(device, RenderPassType::Kind::Offscreen, 3,
                                                              device.floatTargets
                                                                  ? VK_FORMAT_R16G16B16A16_SFLOAT
                                                                  : VK_FORMAT_B8G8R8A8_UNORM,
                                                              VK_FORMAT_UNDEFINED);
        presenter = createPresenter(device, surfaceHandle, system, *context.allocator);
        surfacePass = std::make_unique<RenderPassType>(device, RenderPassType::Kind::Surface, 2, presenter->format,
                                                       device.depthFormat, presenter->layout);
        surface = std::make_unique<SurfaceTarget>(device, *context.allocator, system.window, system.windowSize,
                                                  *surfacePass, *presenter);
        target = surface.get();
        requested = target;
        if (const char *split = std::getenv("ASTATINE_SPLIT")) splitAllowed = std::strcmp(split, "0") != 0;
        surface->beforeAcquire = [](void *owner) { static_cast<Renderer *>(owner)->splitSubmit(); };
        surface->beforeAcquireOwner = this;
        const char *directChoice = std::getenv("ASTATINE_DIRECT");
        directAllowed = !directChoice || std::strcmp(directChoice, "0") != 0;
        if (const char *keep = std::getenv("ASTATINE_DIRECT_KEEP_MS")) {
            directKeepNanos = static_cast<u64>(std::strtoull(keep, nullptr, 10)) * 1'000'000;
            directKeepDefault = directKeepNanos.load();
        } else if (device.vendorId == QUALCOMM) {
            // a chip that draws in tiles pays for the copy with the whole picture written out and read back
            directKeepNanos = 100'000'000;
            directKeepDefault = directKeepNanos.load();
        }
        passesStep.done();
        crash::Step prewarmStep("pipeline cache");
        RenderPassType *passes[3] = {offscreenDepthPass.get(), offscreenColorPass.get(), surfacePass.get()};
        context.pipelines->prewarm(layouts, passes);
        prewarmStep.done();
        crash::Step lastStep("startup resources and terrain");
        createFrameSet();
        writing.data = static_cast<u8 *>(std::calloc(1, CHUNK_SIZE));
        writing.capacity = CHUNK_SIZE;
        streamCellValue = static_cast<u64>(reinterpret_cast<std::uintptr_t>(writing.data));
        quadIndices = std::make_unique<GpuBuffer>(device, *context.allocator, u64(MAX_QUADS) * 6 * 4 * 2,
                                                  VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                                                  VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        uploadQuadIndices();
        fallback = std::make_unique<Texture>();
        allocateTexture(fallback.get(), 1, 1, 1);
        u32 white = 0xFFFFFFFFu;
        uploadTexture(fallback.get(), 0, 0, 0, 1, 1, reinterpret_cast<const u8 *>(&white), 1);
        terrain = std::make_unique<Terrain>(*this);
        lastStep.done();
    }

    Renderer::~Renderer() {
        Context &context = *contextValue;
        context.pipelines->stop();
        if (std::getenv("ASTATINE_TEST_OPEN_FRAME")) ensureRecording(); // rig switch: close in the middle of a frame
        context.device->waitIdle();
        if (recording) {
            // A frame was started and never sent (the game closes in the middle of one). Its fence was reset, and the waits
            // below would stand for 30 seconds and then end in a crash: an empty submission signals it.
            vkQueueSubmit(context.device->queue, 0, nullptr, frame->fence);
            recording = false;
        }
        try {
            context.pipelines->save();
        } catch (const std::exception &error) {
            log::warn("Unable to save the pipeline cache: %s", error.what());
        }
        for (auto &resources: frames) resources->await();
        backend::Backend::shutdown();
        for (auto &resources: frames) resources->await();
        terrain.reset();
        fallback.reset();
        std::vector<Framebuffer *> liveFramebuffers(framebuffers.begin(), framebuffers.end());
        for (Framebuffer *framebuffer: liveFramebuffers) delete framebuffer;
        framebuffers.clear();
        std::vector<Texture *> liveTextures;
        {
            std::lock_guard guard(texturesLock);
            liveTextures.assign(textures.begin(), textures.end());
        }
        for (Texture *texture: liveTextures) texture->detach();
        for (auto &resources: frames) resources->await();
        frames.clear();
        quadIndices.reset();
        stream.reset();
        records.reset();
        sections.reset();
        environments.reset();
        vkDestroyDescriptorPool(context.device->handle, framePool, nullptr);
        surface.reset();
        presenter.reset();
        offscreenDepthPass.reset();
        offscreenColorPass.reset();
        offscreenFloatPass.reset();
        surfacePass.reset();
        // luka: these hold GPU memory, and as members they would otherwise be freed after the allocator is gone
        for (Readback &slot: readbacks) slot.buffer.reset();
        context.geometry.reset();
        context.textures.reset();
        context.samplers.reset();
        context.pipelines.reset();
        context.shaders.reset();
        context.allocator.reset();
        context.device.reset();
        std::free(writing.data);
    }

    void Renderer::defer(std::function<void()> release) {
        FrameResources *owner = recording ? frame : frames[(frameIndex + FRAMES - 1) % FRAMES].get();
        owner->defer(std::move(release));
    }

    void Renderer::track(Texture *texture) {
        ensureRecording();
        if (texture->pendingSerial == serial) return;
        texture->pendingSerial = serial;
        pendingTextures.push_back(texture);
    }

    // luka: a picture made, drawn and let go within one frame (the loading screens' own framebuffer) has no image left when
    // finishSetup comes to it, but the frame still draws into it and reads it: without this it stays in the layout it was
    // made with, and what such a read gives is up to the driver.
    void Renderer::settle(Texture *texture) {
        if (!recording || !texture->image || texture->pendingSerial != serial ||
            texture->layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) return;
        imageBarrier(setup, texture->image->handle, VK_IMAGE_ASPECT_COLOR_BIT, texture->image->levels, texture->layout,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        texture->layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    }

    void Renderer::trackDepth(GpuImage *image) {
        ensureRecording();
        pendingDepth.push_back(image);
    }

    // The game clears the window at the start of every frame, then draws the whole frame into its own picture and
    // copies that over the window. Starting a pass only to clear the window cost a full-screen colour and depth
    // clear per frame for nothing, so a clear that nothing was drawn after is held back until the window is bound
    // again, and dropped when the copy replaces the window anyway.
    void Renderer::holdSurfaceClear() {
        if (target != surface.get() || passActive || externalPass || pendingClear == 0 || !surface->blitTarget()) return;
        heldClear |= pendingClear;
        std::memcpy(heldClearColor, clearColorValue, sizeof(heldClearColor));
        heldClearDepth = clearDepthValue;
        pendingClear = 0;
    }

    void Renderer::restoreSurfaceClear() {
        if (target != surface.get() || heldClear == 0) return;
        pendingClear |= heldClear;
        std::memcpy(clearColorValue, heldClearColor, sizeof(heldClearColor));
        clearDepthValue = heldClearDepth;
        heldClear = 0;
    }

    void Renderer::bindTarget(DrawTarget *next) {
        requested = next;
        // luka: render scale: the world goes into the scaled picture whenever the game binds its main one
        if (scaleSource && next == scaleSource) {
            switchTarget(scaleTarget);
            return;
        }
        switchTarget(next == direct ? surface.get() : next);
    }

    // luka: render scale (luka V2). The game's world pass (GameRenderer.renderWorld) is drawn into scaleTarget, a
    // picture of percent of the main picture's size, and renderScaleEnd stretches it over the main picture before
    // the HUD. Only the main picture is swapped: every other framebuffer the world pass binds (entity outlines, the
    // motion blur hand layer) keeps its size, and viewports and scissors are scaled only while drawing into
    // scaleTarget (currentViewport, currentScissor), so the game and the mods keep using window-sized numbers. While
    // the main picture is drawn straight into the window (updateDirect), the stretch goes straight into the window,
    // so a scaled frame costs one copy and a frame at 100 % (no begin at all) is exactly what it was.
    void Renderer::renderScaleBegin(Framebuffer *picture, u32 percent, bool nearest) {
        renderScaleEnd();
        bool off = !picture || !picture->color || percent == 100 || percent == 0 || externalPass ||
                   replayRendering.load(std::memory_order_relaxed);
        u32 limit = std::max<u32>(contextValue->device->maxImageDimension, 1);
        u32 width = off ? 0 : clamp<u32>((picture->width() * percent + 50) / 100, 1, limit);
        u32 height = off ? 0 : clamp<u32>((picture->height() * percent + 50) / 100, 1, limit);
        if (off || (width == picture->width() && height == picture->height())) {
            if (scaleTarget) releaseFramebuffer(scaleTarget);
            scaleTarget = nullptr;
            return;
        }
        // the world goes where the game bound before it: not the main picture (framebuffers switched off) = no scale
        if (requested != picture) return;
        if (!scaleTarget || scaleTarget->width() != width || scaleTarget->height() != height) scaleResize(width, height);
        if (!scaleTarget) return;
        scaleSource = picture;
        scaleNearest = nearest && percent < 100;
        switchTarget(scaleTarget);
    }

    // Without video memory for the new size the old scaled picture stays in use, or the world is drawn at full size when
    // there is none. The new size is asked for again every two seconds.
    void Renderer::scaleResize(u32 width, u32 height) {
        auto now = std::chrono::steady_clock::now();
        if (now < scaleRetryAt) return;
        try {
            if (flags::get(flags::FAIL_SCALE) > 0) {
                flags::values[flags::FAIL_SCALE].fetch_sub(1);
                throw VulkanError(VK_ERROR_OUT_OF_DEVICE_MEMORY, "vkAllocateMemory (rig test)");
            }
            Framebuffer *made = createFramebuffer(width, height, true);
            if (scaleTarget) releaseFramebuffer(scaleTarget);
            scaleTarget = made;
        } catch (const VulkanError &error) {
            if (!outOfMemory(error)) throw;
            scaleRetryAt = now + std::chrono::seconds(2);
            static bool reported = false;
            if (!reported) {
                reported = true;
                log::warn("No memory for a %ux%u render scale picture, staying at %ux%u (shown once): %s", width, height,
                          scaleTarget ? scaleTarget->width() : requested->width(),
                          scaleTarget ? scaleTarget->height() : requested->height(), error.what());
            }
        }
    }

    void Renderer::renderScaleEnd() {
        Framebuffer *picture = scaleSource;
        if (!picture) return;
        scaleSource = nullptr;
        ensureRecording();
        endPass(); // the world's last draws, and a clear still waiting for the scaled picture
        bool window = picture == direct;
        VkImage destination = VK_NULL_HANDLE;
        VkImageLayout layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        if (window) {
            if (surface->acquireImage()) {
                destination = surface->image();
                layout = surface->layout();
            }
            // a clear of the window held back from before the world would wipe the picture once the window is bound
            heldClear &= ~CLEAR_COLOR;
        } else if (picture->color) {
            destination = picture->color->handle;
        }
        if (destination && scaleTarget && scaleTarget->color) {
            VkImage image = scaleTarget->color->handle;
            auto sourceWidth = static_cast<i32>(scaleTarget->width()), sourceHeight = static_cast<i32>(scaleTarget->height());
            auto width = static_cast<i32>(window ? surface->width() : picture->width());
            auto height = static_cast<i32>(window ? surface->height() : picture->height());
            imageBarrier(main, image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                         VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            replaceBarrier(main, destination);
            VkImageBlit region{};
            region.srcSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
            region.srcOffsets[0] = {.x = 0, .y = 0, .z = 0};
            region.srcOffsets[1] = {.x = sourceWidth, .y = sourceHeight, .z = 1};
            region.dstSubresource = region.srcSubresource;
            // OpenGL counts rows from the bottom; the window's image is stored top down, framebuffers bottom up
            region.dstOffsets[0] = {.x = 0, .y = window ? height : 0, .z = 0};
            region.dstOffsets[1] = {.x = width, .y = window ? 0 : height, .z = 1};
            vkCmdBlitImage(main, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, destination,
                           VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region,
                           scaleNearest ? VK_FILTER_NEAREST : VK_FILTER_LINEAR);
            imageBarrier(main, image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                         VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            imageBarrier(main, destination, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                         layout);
            if (window) surface->markWritten();
        }
        if (target == scaleTarget) switchTarget(requested == direct ? surface.get() : requested);
    }

    // The game draws every frame into its own picture and then copies that over the whole window. At a few
    // thousand frames a second that copy is a sixth of the GPU's frame, so while the picture is the size of the
    // window and nobody reads it, the game's drawing goes straight into the window and the copy is dropped.
    // Decided once per frame, here, from what the frame that just ended did.
    bool Renderer::presentGapActive() const {
        const u64 gap = static_cast<u64>(flags::get(flags::PRESENT_GAP_US)) * 1000ull;
        return gap && flags::get(flags::PRESENT_DEFER) && frameNanos && frameNanos < gap &&
               frameNanos < PRESENT_DEFER_NANOS && !surface->vsyncEnabled() &&
               !replayRendering.load(std::memory_order_relaxed);
    }

    void Renderer::updateDirect(bool shown) {
        endTaken();
        Framebuffer *next = directNext;
        directNext = nullptr;
        // More than one full-window copy in a frame means the pictures are layered: keep copying then
        if (frameBlits != 1) next = nullptr;
        frameBlits = 0;
        // luka: the screen is not giving window images back as fast as frames come: copy instead of drawing straight
        // into the window for a while, so frames can go unshown (SurfaceTarget::mayDefer) without losing their world
        // the same for a screen that takes images only at its refresh, whatever the frame time (Swapchain::acquireOrDefer)
        if (screenHold) screenHold--;
        if (!flags::get(flags::PRESENT_DEFER) || !flags::get(flags::SCREEN_HOLD) || surface->vsyncEnabled()) screenHold = 0;
        else if (surface->screenWait > SCREEN_HELD_NANOS) screenWaits++;
        else if (shown) screenWaits = 0;
        if (screenWaits >= SCREEN_WAITS) {
            screenWaits = 0;
            if (!screenHoldLogged) {
                screenHoldLogged = true;
                log::info("The screen holds window images back (%.0f us with the GPU idle): frames in between are drawn, not shown",
                          static_cast<double>(surface->screenWait) / 1000.0);
            }
            screenHold = SCREEN_HOLD_FRAMES;
        }
        surface->screenWait = 0;
        if (screenHold) directHold = std::max(directHold, 240u);
        if (surface->notReadyFrames) {
            surface->notReadyFrames = 0;
            if (frameNanos && frameNanos < PRESENT_DEFER_NANOS && flags::get(flags::PRESENT_DEFER))
                directHold = std::max(directHold, 240u);
        }
        // luka: frames that go unshown by the present gap need their world in their own picture, as above
        if (presentGapActive()) directHold = std::max(directHold, 240u);
        if (directHold) {
            directHold--;
            next = nullptr;
        }
        if (!flags::get(flags::DIRECT) || externalPass || directBlocked.load(std::memory_order_relaxed) ||
            replayRendering.load(std::memory_order_relaxed)) next = nullptr;
        if (next && (next->width() != surface->width() || next->height() != surface->height())) next = nullptr;
        // A picture that is still bound as a texture can be sampled without being bound again
        for (int unit = 0; next && unit < RenderState::UNITS; unit++) {
            if (state.boundTexture(unit) == &next->texture) next = nullptr;
        }
        // An effect reads the finished world and draws over all of it: the next frame's world goes into the picture
        // and the rest into the window (takePicture)
        splitPicture = takenThisFrame ? next : nullptr;
        if (takenThisFrame) next = nullptr;
        takenThisFrame = false;
        if (next == direct) return;
        direct = next;
        DrawTarget *wanted = requested == direct ? surface.get() : requested;
        if (wanted != target) {
            target = wanted;
            state.dirty |= RenderState::VIEWPORT | RenderState::ENVIRONMENT;
        }
    }

    // Something is about to read the picture that is being drawn straight into the window. Copy what the window
    // holds so far into it, and go back to copying for a while: readers tend to come every frame.
    void Renderer::directResolve() {
        directHold = 240;
        directCopyBack();
    }

    // An effect wants what is drawn so far as a texture (the one bound to the active unit) and will then draw over the
    // whole target. When this frame was started for it (splitPicture), nothing is copied: the picture itself stands in
    // for the texture until the end of the frame and everything from here on goes straight into the window. An effect
    // that reads it only while it draws into another target (elsewhere) needs no copy in any other frame either, as long
    // as there is a picture. Otherwise it is a plain copy.
    void Renderer::takePicture(u32 width, u32 height, bool elsewhere) {
        Texture *texture = state.activeBoundTexture();
        if (!texture) return;
        Framebuffer *split = splitPicture;
        splitPicture = nullptr;
        takenThisFrame = true;
        GpuImage *image = texture->image;
        auto *picture = target == surface.get() || takenAs || scaleSource || externalPass || requested != target
                            ? nullptr
                            : static_cast<Framebuffer *>(target);
        if (!picture || !picture->color || !image || texture->renderTarget || image->format != picture->color->format ||
            width != picture->width() || height != picture->height() || texture->width() != width ||
            texture->height() != height) picture = nullptr;
        bool window = picture && picture == split && !direct && width == surface->width() && height == surface->height();
        if (!picture || (!window && !elsewhere)) {
            copyFromTarget(texture, 0, 0, 0, 0, 0, width, height);
            return;
        }
        crash::note("take picture", width, height, window);
        ensureRecording();
        endPass();
        takenAs = texture;
        takenFrom = picture;
        for (int unit = 0; unit < RenderState::UNITS; unit++) state.replaceTexture(unit, texture, &picture->texture);
        if (!window) return;
        direct = picture;
        switchTarget(surface.get());
        state.dirty |= RenderState::VIEWPORT | RenderState::ENVIRONMENT;
    }

    // The effect's texture is itself again
    void Renderer::endTaken() {
        if (!takenAs) return;
        for (int unit = 0; unit < RenderState::UNITS; unit++) state.replaceTexture(unit, &takenFrom->texture, takenAs);
        takenAs = nullptr;
        takenFrom = nullptr;
    }

    // Copies what the window holds so far into the picture that is drawn straight into it. Only possible while
    // the frame is being drawn: between frames the window's image belongs to the screen.
    void Renderer::directCopyBack() {
        if (!direct || !direct->color) return;
        ensureRecording();
        endPass();
        if (surface->imageIndex < 0) return;
        // a mid-frame resize: the picture still has the old size and the copy would run past its edge. Skip it; the
        // next frame's updateDirect drops direct drawing for a picture that does not match the window.
        if (direct->width() != surface->width() || direct->height() != surface->height()) return;
        VkImage source = surface->image();
        VkImage image = direct->color->handle;
        auto width = static_cast<i32>(surface->width()), height = static_cast<i32>(surface->height());
        imageBarrier(main, source, VK_IMAGE_ASPECT_COLOR_BIT, 1, surface->layout(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        imageBarrier(main, image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                     VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        VkImageBlit region{};
        region.srcSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.srcOffsets[0] = {.x = 0, .y = height, .z = 0};
        region.srcOffsets[1] = {.x = width, .y = 0, .z = 1};
        region.dstSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.dstOffsets[0] = {.x = 0, .y = 0, .z = 0};
        region.dstOffsets[1] = {.x = width, .y = height, .z = 1};
        vkCmdBlitImage(main, source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1,
                       &region, VK_FILTER_NEAREST);
        imageBarrier(main, source, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, surface->layout());
        imageBarrier(main, image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        directKeptAt = prof::now();
    }

    void Renderer::switchTarget(DrawTarget *next) {
        if (next == target) return;
        ensureRecording();
        holdSurfaceClear();
        endPass();
        if (next->pass.flipY() != target->pass.flipY()) state.dirty |= RenderState::ENVIRONMENT;
        target = next;
        restoreSurfaceClear();
        state.dirty |= RenderState::VIEWPORT;
    }

    void Renderer::bindSurface() {
        bindTarget(surface.get());
    }

    Framebuffer *Renderer::createFramebuffer(u32 width, u32 height, bool depth, bool floating) {
        Context &context = *contextValue;
        crash::note("create framebuffer", width, height, depth, floating);
        u32 largest = context.device->maxImageDimension;
        Framebuffer *framebuffer;
        try {
            if (width == 0 || height == 0 || (largest && (width > largest || height > largest)))
                fail("A " + std::to_string(width) + "x" + std::to_string(height) + " framebuffer is not possible (largest " +
                     std::to_string(largest) + ")");
            framebuffer = new Framebuffer(*context.device, *context.allocator,
                                          floating ? *offscreenFloatPass : depth ? *offscreenDepthPass : *offscreenColorPass,
                                          width, height);
        } catch (const Error &) {
            // counted like a skipped picture, so mods that watch skippedPictures shrink or stop their effect
            skippedPictures.fetch_add(1);
            throw;
        }
        framebuffers.insert(framebuffer);
        return framebuffer;
    }

    void Renderer::releaseFramebuffer(Framebuffer *framebuffer) {
        crash::note("release framebuffer", framebuffer->width(), framebuffer->height());
        if (scaleSource == framebuffer) {
            scaleSource = nullptr;
            if (target == scaleTarget) bindTarget(surface.get());
        }
        if (takenFrom == framebuffer) endTaken();
        if (direct == framebuffer) direct = nullptr;
        if (directNext == framebuffer) directNext = nullptr;
        if (splitPicture == framebuffer) splitPicture = nullptr;
        if (requested == framebuffer) requested = target;
        if (target == framebuffer) {
            endPass();
            pendingClear = 0;
            bindTarget(surface.get());
        }
        // luka: a slot may still hold this picture; the next draw that reads the slot would touch freed memory
        state.forget(&framebuffer->texture);
        poseForget(&framebuffer->texture);
        framebuffer->texture.detach();
        framebuffers.erase(framebuffer);
        defer([framebuffer] { delete framebuffer; });
    }

    void Renderer::setVsync(bool enabled) const {
        surface->setVsync(enabled);
    }

    void Renderer::clear(i32 mask) {
        ensureRecording();
        flushBatch();
        if (externalPass) return;
        u32 colorMask = state.colorMaskValue;
        u32 attachments = 0;
        bool masked = false;
        if ((mask & gl::COLOR_BUFFER_BIT) && colorMask != 0 && !target->ignoresColorClear()) {
            if (colorMask == 0xF) attachments |= CLEAR_COLOR;
            else masked = true;
        }
        if ((mask & gl::DEPTH_BUFFER_BIT) && state.depthMaskValue && target->hasDepth())
            attachments |= CLEAR_DEPTH;
        if (attachments != 0) {
            std::memcpy(clearColorValue, state.clearColorValue, sizeof(clearColorValue));
            clearDepthValue = state.clearDepthValue;
            // vkCmdClearAttachments is an internal draw on MoltenVK that clobbers the bindings we cache, so restart the pass
            if (passActive && !contextValue->device->inPassClears) endPass();
            if (passActive) clearAttachments(attachments);
            else pendingClear |= attachments;
        }
        if (masked) {
            // luka: the masked path needs the current clear colour too, not whatever the last unmasked clear left
            std::memcpy(clearColorValue, state.clearColorValue, sizeof(clearColorValue));
            clearMasked();
        }
    }

    bool Renderer::drawBatched(const VertexLayout &layout, const u8 *source) {
        u32 vertices = plan.vertexCount;
        if (vertices == 0 || vertices > REGION_MAX_VERTICES) return false;
        ensureRecording();
        reserve(0);
        ImmediateRegion *region = nullptr;
        u32 grown = REGION_MIN_VERTICES;
        for (ImmediateRegion &candidate: regions) {
            if (candidate.layout != layout.id || candidate.serial != serial) continue;
            if (candidate.capacity - candidate.used >= vertices) {
                region = &candidate;
                break;
            }
            grown = std::max(grown, std::min(candidate.capacity * 2, REGION_MAX_VERTICES));
        }
        if (!region) {
            u32 capacity = std::max(grown, vertices);
            u64 positionBytes = layout.positionBytes(capacity);
            u64 attributeBytes = layout.attributeBytes(capacity);
            reserve(positionBytes + attributeBytes + 64);
            u32 victim = 0;
            for (u32 slot = 0; slot < REGION_SLOTS; slot++) {
                if (regions[slot].serial != serial) {
                    victim = slot;
                    break;
                }
                if (regionUses[slot] < regionUses[victim]) victim = slot;
            }
            region = &regions[victim];
            if (!capturing && batchSource == region) flushBatch();
            u64 positions = positionBytes > 0 ? stream->allocate(positionBytes, 16) : 0;
            u64 attributes = attributeBytes > 0 ? stream->allocate(attributeBytes, 16) : 0;
            if (positions == FrameStream::FAILED || attributes == FrameStream::FAILED) {
                *region = ImmediateRegion{};
                return false;
            }
            *region = ImmediateRegion{layout.id, serial, positions, attributes, capacity, 0};
        }
        regionUses[region - regions] = ++regionClock;
        if (!beginPass()) return true;
        u32 first = region->used;
        u8 *positionAddress = layout.split
                                  ? stream->address(region->positions) + static_cast<u64>(first) * VertexLayout::POSITION_SIZE
                                  : nullptr;
        u8 *attributeAddress = region->attributes || !layout.split
                                   ? stream->address(region->attributes) + static_cast<u64>(first) * layout.attributeStride
                                   : nullptr;
        layout.write(source, positionAddress, attributeAddress, vertices, VertexLayout::NO_TANGENTS);
        region->used += vertices;

        bool flat = state.flatShading;
        if (capturing) {
            VkBuffer buffer = stream->handle();
            if (layout.split) {
                capture(layout, plan.topology, buffer, region->positions,
                        layout.attributeStride > 0 ? buffer : VK_NULL_HANDLE, region->attributes, first, vertices,
                        flat);
            } else {
                capture(layout, plan.topology, buffer, region->attributes, VK_NULL_HANDLE, 0, first, vertices, flat);
            }
            return true;
        }
        if (!bindState(layout, plan.topology)) return true;
        u32 drawRecord = record();
        if (batchSource != region || batchFlat != flat) {
            flushBatch();
            batchSource = region;
            batchFlat = flat;
        }
        VkBuffer buffer = stream->handle();
        if (layout.split) {
            setVertexBuffers(buffer, region->positions, layout.attributeStride > 0 ? buffer : VK_NULL_HANDLE,
                             region->attributes);
        } else {
            setVertexBuffers(buffer, region->attributes, VK_NULL_HANDLE, 0);
        }
        u32 quads = vertices / 4;
        for (u32 quad = 0; quad < quads;) {
            u32 run = std::min(MAX_QUADS, quads - quad);
            if (batchCount == BATCH_SIZE) flushBatch();
            batchIndexCounts[batchCount] = run * 6;
            batchVertexOffsets[batchCount] = first + quad * 4;
            batchRecords[batchCount] = drawRecord;
            batchCount++;
            quad += run;
        }
        return true;
    }

    void Renderer::draw(u32 layoutId, i32 mode, const u8 *source, u32 count) {
        const VertexLayout &layout = layouts[layoutId];
        if (!plan.plan(mode, count, state.flatShading, contextValue->device->triangleFans)) return;
        if (!externalPass && plan.indexing == PrimitivePlan::QUADS && drawBatched(layout, source)) return;
        u32 vertices = plan.vertexCount;
        u64 positionBytes = layout.positionBytes(vertices);
        u64 attributeBytes = layout.attributeBytes(vertices);
        u64 indexBytes = plan.indexing == PrimitivePlan::GENERATED ? u64(plan.indexCount) * 4 : 0;
        if (!prepare(positionBytes + attributeBytes + indexBytes + 64)) return;
        u64 positions = positionBytes > 0 ? stream->allocate(positionBytes, 16) : 0;
        u64 attributes = attributeBytes > 0 ? stream->allocate(attributeBytes, 16) : 0;
        layout.write(source, stream->address(positions), stream->address(attributes), vertices,
                     !externalPass ? VertexLayout::NO_TANGENTS : plan.mode == gl::QUADS ? 4 : plan.mode == gl::TRIANGLES ? 3 : 0);
        u64 indices = writeIndices(indexBytes);
        if (!bindState(layout, plan.topology)) return;
        u32 drawRecord = record();
        VkBuffer buffer = stream->handle();
        if (layout.split) {
            setVertexBuffers(buffer, positions, attributeBytes > 0 ? buffer : VK_NULL_HANDLE, attributes);
        } else {
            setVertexBuffers(buffer, attributes, VK_NULL_HANDLE, 0);
        }
        issue(drawRecord, 0, buffer, indices);
    }

    void Renderer::drawMesh(const Mesh *mesh, i32 mode) {
        bool flat = state.flatShading;
        if (!plan.plan(mode, mesh->count, flat, contextValue->device->triangleFans)) return;
        u64 indexBytes = plan.indexing == PrimitivePlan::GENERATED ? u64(plan.indexCount) * 4 : 0;
        if (plan.indexing != PrimitivePlan::QUADS) {
            if (!prepare(indexBytes)) return;
            u64 indices = writeIndices(indexBytes);
            if (!bindState(*mesh->layout, plan.topology)) return;
            u32 drawRecord = record();
            bindMesh(mesh->pool);
            issue(drawRecord, mesh->firstVertex, stream->handle(), indices);
            return;
        }
        ensureRecording();
        reserve(0);
        if (!beginPass()) return;
        if (poses.recording) {
            poseDraw(const_cast<Mesh *>(mesh), plan.topology, plan.vertexCount, flat);
            return;
        }
        if (capturing && !externalPass) {
            const GeometryPool *pool = mesh->pool;
            if (pool->positions) {
                capture(*mesh->layout, plan.topology, pool->positions->handle, 0,
                        pool->attributes ? pool->attributes->handle : VK_NULL_HANDLE, 0, mesh->firstVertex,
                        plan.vertexCount, flat);
            } else {
                capture(*mesh->layout, plan.topology, pool->attributes->handle, 0, VK_NULL_HANDLE, 0,
                        mesh->firstVertex, plan.vertexCount, flat);
            }
            return;
        }
        if (!bindState(*mesh->layout, plan.topology)) return;
        u32 drawRecord = record();
        if (batchSource != mesh->pool || batchFlat != flat) {
            flushBatch();
            batchSource = mesh->pool;
            batchFlat = flat;
        }
        bindMesh(mesh->pool);
        u32 quads = plan.vertexCount / 4;
        for (u32 quad = 0; quad < quads;) {
            u32 run = std::min(MAX_QUADS, quads - quad);
            if (batchCount == BATCH_SIZE) flushBatch();
            batchIndexCounts[batchCount] = run * 6;
            batchVertexOffsets[batchCount] = mesh->firstVertex + quad * 4;
            batchRecords[batchCount] = drawRecord;
            batchCount++;
            quad += run;
        }
    }

    Mesh *Renderer::uploadMesh(u32 layoutId, const u8 *source, u32 count) {
        const VertexLayout &layout = layouts[layoutId];
        Mesh *mesh = contextValue->geometry->allocate(layout, count);
        u64 positionBytes = layout.positionBytes(count);
        u64 attributeBytes = layout.attributeBytes(count);
        VkBuffer buffer;
        u64 offset;
        u8 *address = stage(positionBytes + attributeBytes, buffer, offset);
        layout.write(source, address, address + positionBytes, count, count % 4 == 0 ? 4 : 0);
        GeometryPool *pool = mesh->pool;
        if (pool->positions && positionBytes > 0) {
            VkBufferCopy region{.srcOffset = offset, .dstOffset = static_cast<u64>(mesh->firstVertex) * VertexLayout::POSITION_SIZE, .size = positionBytes};
            vkCmdCopyBuffer(setup, buffer, pool->positions->handle, 1, &region);
        }
        if (pool->attributes && attributeBytes > 0) {
            VkBufferCopy region{offset + positionBytes, u64(mesh->firstVertex) * pool->attributeStride, attributeBytes};
            vkCmdCopyBuffer(setup, buffer, pool->attributes->handle, 1, &region);
        }
        setupTransfers = true;
        return mesh;
    }

    void Renderer::releaseMesh(Mesh *mesh) {
        if (mesh->recorded) {
            mesh->released = true; // when the last recording lets go
            return;
        }
        GeometryArena *geometry = contextValue->geometry.get();
        defer([geometry, mesh] { GeometryArena::release(mesh); });
    }

    void Renderer::skipPicture(Texture *texture, u32 width, u32 height, const char *reason) {
        skippedPictures.fetch_add(1);
        static std::atomic<int> printed{0};
        if (printed.fetch_add(1) < 8) {
            std::fprintf(stderr, "[luka-vulkan] skipped a %ux%u picture: %s\n", width, height, reason);
            std::fflush(stderr);
        }
        texture->detach();
        state.texturesChanged();
    }

    void Renderer::allocateTexture(Texture *texture, u32 levels, u32 width, u32 height) {
        Context &context = *contextValue;
        GpuImage *image;
        crash::note("allocate texture", width, height, levels);
        try {
            u32 largest = context.device->maxImageDimension;
            if (largest && (width > largest || height > largest))
                throw Error("a picture larger than the GPU allows (" + std::to_string(largest) + ")");
            if (u64(width) * height >= 512u * 512u && flags::get(flags::FAIL_PICTURES) > 0) {
                flags::values[flags::FAIL_PICTURES].fetch_sub(1);
                throw VulkanError(VK_ERROR_OUT_OF_HOST_MEMORY, "vkCreateImage (rig test)");
            }
            image = new GpuImage(*context.device, *context.allocator, std::max(width, 1u), std::max(height, 1u),
                                 std::max(levels, 1u),
                                 VK_FORMAT_B8G8R8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT,
                                 VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT |
                                 VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        } catch (const VulkanError &error) {
            // luka (2026-12-06, an 8 GB Intel UHD laptop closed when Motion Blur was turned on: vkCreateImage
            // VkResult -1): a picture that cannot be made (out of memory, or refused by the driver) is left empty and
            // the game keeps running. Mods can see it through Native.skippedPictures() and shrink or give up their
            // effect. Only a lost device still ends the game.
            if (error.result == VK_ERROR_DEVICE_LOST) throw;
            skipPicture(texture, width, height, error.what());
            return;
        } catch (const Error &error) {
            skipPicture(texture, width, height, error.what());
            return;
        }
        texture->attach(image, false);
        state.texturesChanged();
    }

    void Renderer::uploadTexture(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source,
                                 u32) {
        if (!texture->image || width == 0 || height == 0) return;
        if (addToSheet(texture, level, x, y, width, height, source)) return;
        if (addToKept(texture, level, x, y, width, height, source)) return;
        if (flags::get(flags::WHOLE_SHEETS) && ++piecesRecorded > PIECES_PER_SUBMIT) {
            submitWhy = "flush:many-uploads";
            flush();
            piecesRecorded = 1;
        }
        u64 bytes = u64(width) * height * 4;
        VkBuffer buffer;
        u64 offset;
        u8 *address = stage(bytes, buffer, offset);
        std::memcpy(address, source, bytes);
        copyStaged(texture, level, x, y, width, height, buffer, offset);
    }

    bool Renderer::addToSheet(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source) {
        GpuImage *image = texture->image;
        if (level >= image->levels) return false;
        u32 levelWidth = std::max(image->width >> level, 1u), levelHeight = std::max(image->height >> level, 1u);
        if (sheet.texture != texture || sheet.image != image) {
            finishSheet(); // another picture is being filled now
            if (!flags::get(flags::WHOLE_SHEETS) || texture->renderTarget || image->levels > 17 ||
                u64(image->width) * image->height < SHEET_PIXELS || u64(width) * height * 4 > u64(levelWidth) * levelHeight ||
                texture->layout != VK_IMAGE_LAYOUT_UNDEFINED || (recording && texture->usedSerial == serial)) return false;
            u64 bytes = 0;
            Sheet next;
            for (u32 i = 0; i < image->levels; i++) {
                next.offsets[i] = bytes;
                next.top[i] = ~0u;
                bytes += u64(std::max(image->width >> i, 1u)) * std::max(image->height >> i, 1u) * 4;
            }
            if (bytes > SHEET_BYTES) return false;
            next.pixels.reset(static_cast<u8 *>(std::calloc(1, bytes)));
            if (!next.pixels) return false;
            next.texture = texture;
            next.image = image;
            next.bytes = bytes;
            sheet = std::move(next);
            sheetOpen.store(true);
        }
        if (x < 0 || y < 0 || u32(x) >= levelWidth || u32(y) >= levelHeight) return true; // as in copyStaged
        writeSheet(sheet, level, x, y, width, height, source);
        sheet.top[level] = std::min(sheet.top[level], u32(y));
        sheet.bottom[level] = std::max(sheet.bottom[level], u32(y) + std::min(height, levelHeight - u32(y)));
        sheet.pieces++;
        return true;
    }

    // The place must start inside the level; what reaches past its edge is cut off.
    void Renderer::writeSheet(Sheet &into, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source) {
        u32 levelWidth = std::max(into.image->width >> level, 1u), levelHeight = std::max(into.image->height >> level, 1u);
        u64 rowBytes = u64(width) * 4;
        u32 columns = std::min(width, levelWidth - u32(x)), rows = std::min(height, levelHeight - u32(y));
        u8 *pixels = into.pixels.get() + into.offsets[level];
        for (u32 row = 0; row < rows; row++) {
            std::memcpy(pixels + (u64(u32(y) + row) * levelWidth + u32(x)) * 4, source + row * rowBytes, u64(columns) * 4);
        }
    }

    bool Renderer::keepsSheets() const {
        int mode = flags::get(flags::WHOLE_SHEETS);
        return mode == 2 || (mode == 1 && contextValue->device->vendorId == QUALCOMM);
    }

    bool Renderer::addToKept(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source) {
        if (kept.empty()) return false;
        if (!keepsSheets()) { // switched off while running
            sendKept();
            kept.clear();
            return false;
        }
        auto found = std::find_if(kept.begin(), kept.end(), [texture](const Sheet &one) { return one.texture == texture; });
        if (found == kept.end()) return false;
        GpuImage *image = texture->image;
        if (found->image != image) {
            kept.erase(found);
            return false;
        }
        if (level >= image->levels) return false;
        u32 levelWidth = std::max(image->width >> level, 1u), levelHeight = std::max(image->height >> level, 1u);
        if (x < 0 || y < 0 || u32(x) >= levelWidth || u32(y) >= levelHeight) return true; // as in copyStaged
        writeSheet(*found, level, x, y, width, height, source);
        u32 across = (levelWidth + SHEET_CELL - 1) / SHEET_CELL, down = (levelHeight + SHEET_CELL - 1) / SHEET_CELL;
        std::vector<u8> &changed = found->changed[level];
        if (changed.empty()) changed.assign(u64(across) * down, 0);
        u32 right = std::min(u32(x) + width, levelWidth) - 1, bottom = std::min(u32(y) + height, levelHeight) - 1;
        for (u32 row = u32(y) / SHEET_CELL; row <= bottom / SHEET_CELL; row++) {
            for (u32 column = u32(x) / SHEET_CELL; column <= right / SHEET_CELL; column++) changed[u64(row) * across + column] = 1;
        }
        found->waiting = true;
        found->pieces++;
        sheetOpen.store(true);
        return true;
    }

    void Renderer::sendKept() {
        for (Sheet &one: kept) {
            if (!one.waiting) continue;
            one.waiting = false;
            u32 copies = 0;
            std::vector<SheetPart> parts;
            for (u32 level = 0; level < one.image->levels; level++) {
                std::vector<u8> &changed = one.changed[level];
                if (changed.empty()) continue;
                u32 levelWidth = std::max(one.image->width >> level, 1u), levelHeight = std::max(one.image->height >> level, 1u);
                u32 across = (levelWidth + SHEET_CELL - 1) / SHEET_CELL, down = (levelHeight + SHEET_CELL - 1) / SHEET_CELL;
                for (u32 row = 0; row < down; row++) {
                    for (u32 column = 0; column < across; column++) {
                        if (!changed[u64(row) * across + column]) continue;
                        u32 end = column;
                        while (end < across && changed[u64(row) * across + end]) changed[u64(row) * across + end++] = 0;
                        u32 x = column * SHEET_CELL, y = row * SHEET_CELL;
                        u32 width = std::min(end * SHEET_CELL, levelWidth) - x, rows = std::min(SHEET_CELL, levelHeight - y);
                        parts.push_back({level, x, y, width, rows});
                        copies++;
                        column = end;
                    }
                }
            }
            copyParts(one, parts);
            static u32 printed = 0;
            if (one.pieces > 256 && printed < 4) {
                printed++;
                crash::note("sent sheet changes", one.image->width, one.image->height, one.pieces, copies);
                std::fprintf(stderr, "[luka-vulkan] sheet %ux%u: %u changed pieces sent in %u copies\n", one.image->width,
                             one.image->height, one.pieces, copies);
                std::fflush(stderr);
            }
            one.pieces = 0;
        }
        if (!sheet.texture) sheetOpen.store(false);
    }

    void Renderer::finishSheet() {
        if (!sheet.texture) return;
        Sheet done = std::move(sheet);
        sheet = {};
        sheetOpen.store(false);
        GpuImage *image = done.image;
        if (done.texture->image != image) return;
        u32 copies = 0;
        const bool together = keepsSheets();
        std::vector<SheetPart> parts;
        for (u32 level = 0; level < image->levels; level++) {
            u32 width = std::max(image->width >> level, 1u);
            u64 rowBytes = u64(width) * 4;
            if (together) {
                if (done.top[level] < done.bottom[level]) {
                    parts.push_back({level, 0, done.top[level], width, done.bottom[level] - done.top[level]});
                    copies++;
                }
                continue;
            }
            u32 strip = static_cast<u32>(std::max<u64>(SHEET_STRIP / rowBytes, 1));
            for (u32 y = done.top[level]; y < done.bottom[level]; y += strip) {
                u32 rows = std::min(strip, done.bottom[level] - y);
                VkBuffer buffer;
                u64 offset;
                u8 *address = stage(rowBytes * rows, buffer, offset);
                std::memcpy(address, done.pixels.get() + done.offsets[level] + y * rowBytes, rowBytes * rows);
                copyStaged(done.texture, level, 0, static_cast<i32>(y), width, rows, buffer, offset);
                copies++;
            }
        }
        copyParts(done, parts);
        crash::note("sent a sheet", image->width, image->height, done.pieces, copies);
        static u32 printed = 0;
        if (printed++ < 8) {
            std::fprintf(stderr, "[luka-vulkan] sheet %ux%u: %u pieces sent in %u copies\n", image->width, image->height,
                         done.pieces, copies);
            std::fflush(stderr);
        }
        u64 held = done.bytes;
        for (const Sheet &one: kept) held += one.bytes;
        if (keepsSheets() && held <= SHEET_BYTES) {
            done.pieces = 0;
            kept.push_back(std::move(done));
        }
    }

    /*
     * All changed places of a sheet in one copy command. The Qualcomm driver takes memory for the whole picture with every
     * copy command: 26 of them into a 4096x4096 sheet in one submission ended with "out of host memory".
     */
    void Renderer::copyParts(const Sheet &from, const std::vector<SheetPart> &parts) {
        if (parts.empty()) return;
        Texture *texture = from.texture;
        GpuImage *image = from.image;
        u64 bytes = 0;
        for (const SheetPart &part: parts) bytes += u64(part.width) * part.height * 4;
        VkBuffer buffer;
        u64 offset;
        u8 *address = stage(bytes, buffer, offset);
        std::vector<VkBufferImageCopy> regions;
        regions.reserve(parts.size());
        for (const SheetPart &part: parts) {
            u32 levelWidth = std::max(image->width >> part.level, 1u);
            u64 rowBytes = u64(part.width) * 4;
            const u8 *pixels = from.pixels.get() + from.offsets[part.level];
            for (u32 line = 0; line < part.height; line++) {
                std::memcpy(address + line * rowBytes, pixels + (u64(part.y + line) * levelWidth + part.x) * 4, rowBytes);
            }
            VkBufferImageCopy region{};
            region.bufferOffset = offset;
            region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, part.level, 0, 1};
            region.imageOffset = {static_cast<i32>(part.x), static_cast<i32>(part.y), 0};
            region.imageExtent = {part.width, part.height, 1};
            regions.push_back(region);
            address += rowBytes * part.height;
            offset += rowBytes * part.height;
        }
        const bool inlineCopy = texture->usedSerial == serial;
        if (inlineCopy) endPass();
        VkCommandBuffer commands = inlineCopy ? main : setup;
        (inlineCopy ? mainCopies : setupCopies)++;
        if (VkImageLayout old = inlineCopy ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : texture->layout; old != VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
            imageBarrier(commands, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels, old, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        }
        vkCmdCopyBufferToImage(commands, buffer, image->handle, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                               static_cast<u32>(regions.size()), regions.data());
        if (inlineCopy) {
            imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                         VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        } else {
            texture->layout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
            track(texture);
        }
    }

    void Renderer::copyStaged(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, VkBuffer buffer,
                              u64 offset) {
        GpuImage *image = texture->image;
        if (!image || level >= image->levels) return;
        // luka: keep the copy inside the level (a copy past its edge is invalid; some drivers end the game)
        u32 levelWidth = std::max(image->width >> level, 1u), levelHeight = std::max(image->height >> level, 1u);
        if (x < 0 || y < 0 || u32(x) >= levelWidth || u32(y) >= levelHeight) return;
        u32 rowLength = width;
        width = std::min(width, levelWidth - u32(x));
        height = std::min(height, levelHeight - u32(y));
        bool inlineCopy = texture->usedSerial == serial;
        if (inlineCopy) endPass();
        VkCommandBuffer commands = inlineCopy ? main : setup;
        (inlineCopy ? mainCopies : setupCopies)++;
        if (VkImageLayout oldLayout = inlineCopy ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : texture->layout; oldLayout != VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
            imageBarrier(commands, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels, oldLayout,
                         VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        }
        VkBufferImageCopy region{};
        region.bufferOffset = offset;
        region.bufferRowLength = rowLength;
        region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, level, 0, 1};
        region.imageOffset = {x, y, 0};
        region.imageExtent = {width, height, 1};
        vkCmdCopyBufferToImage(commands, buffer, image->handle, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
        if (inlineCopy) {
            imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                         VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                         VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        } else {
            texture->layout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
            track(texture);
        }
    }

    void Renderer::copyFromTarget(Texture *texture, u32 level, i32 destinationX, i32 destinationY, i32 x, i32 y,
                                  u32 width, u32 height) {
        GpuImage *image = texture->image;
        if (!image || level >= image->levels) return;
        crash::note("copy from target", x, y, width, height);
        dropSheet(texture); // its copy in memory would miss this
        {
            // a copy is cut to the part that lies inside both images, as glCopyTexSubImage2D leaves the rest alone
            i32 sourceWidth = static_cast<i32>(target->width()), sourceHeight = static_cast<i32>(target->height());
            i32 levelWidth = static_cast<i32>(std::max(image->width >> level, 1u));
            i32 levelHeight = static_cast<i32>(std::max(image->height >> level, 1u));
            i64 left = std::max<i64>({0, x, i64(x) - destinationX});
            i64 bottom = std::max<i64>({0, y, i64(y) - destinationY});
            i64 right = std::min<i64>({i64(x) + width, sourceWidth, i64(x) - destinationX + levelWidth});
            i64 top = std::min<i64>({i64(y) + height, sourceHeight, i64(y) - destinationY + levelHeight});
            if (right <= left || top <= bottom) return;
            destinationX += static_cast<i32>(left - x);
            destinationY += static_cast<i32>(bottom - y);
            x = static_cast<i32>(left);
            y = static_cast<i32>(bottom);
            width = static_cast<u32>(right - left);
            height = static_cast<u32>(top - bottom);
        }
        ensureRecording();
        endPass();
        if (target == surface.get()) {
            copyFromSurface(image, level, destinationX, destinationY, x, y, width, height);
            texture->usedSerial = serial;
            return;
        }
        auto *source = static_cast<Framebuffer *>(target);
        imageBarrier(main, source->color->handle, VK_IMAGE_ASPECT_COLOR_BIT, 1,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                     VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                     VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        if (source->color->format != image->format) {
            // luka: a copy into a texture of another format (an RGBA8 scene into a 16-bit float history, say)
            // converts, as glCopyTexSubImage2D does; vkCmdCopyImage needs formats of the same size.
            VkImageBlit blit{};
            blit.srcSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
            blit.srcOffsets[0] = {.x = x, .y = y, .z = 0};
            blit.srcOffsets[1] = {.x = x + static_cast<i32>(width), .y = y + static_cast<i32>(height), .z = 1};
            blit.dstSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = level, .baseArrayLayer = 0, .layerCount = 1};
            blit.dstOffsets[0] = {.x = destinationX, .y = destinationY, .z = 0};
            blit.dstOffsets[1] = {.x = destinationX + static_cast<i32>(width), .y = destinationY + static_cast<i32>(height), .z = 1};
            vkCmdBlitImage(main, source->color->handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image->handle,
                           VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &blit, VK_FILTER_NEAREST);
        } else {
            VkImageCopy region{};
            region.srcSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
            region.srcOffset = {.x = x, .y = y, .z = 0};
            region.dstSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = level, .baseArrayLayer = 0, .layerCount = 1};
            region.dstOffset = {.x = destinationX, .y = destinationY, .z = 0};
            region.extent = {.width = width, .height = height, .depth = 1};
            vkCmdCopyImage(main, source->color->handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image->handle,
                           VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                           1, &region);
        }
        imageBarrier(main, source->color->handle, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        texture->usedSerial = serial;
    }

    void Renderer::copyFromSurface(const GpuImage *image, u32 level, i32 destinationX, i32 destinationY, i32 x, i32 y,
                                   u32 width, u32 height) const {
        if (surface->imageIndex < 0 || !surface->readSource()) return;
        VkImage source = surface->image();
        i32 top = static_cast<i32>(surface->height()) - y;
        imageBarrier(main, source, VK_IMAGE_ASPECT_COLOR_BIT, 1, surface->layout(),
                     VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                     VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        VkImageBlit region{};
        region.srcSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.srcOffsets[0] = {.x = x, .y = top, .z = 0};
        region.srcOffsets[1] = {.x = x + static_cast<i32>(width), .y = top - static_cast<i32>(height), .z = 1};
        region.dstSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = level, .baseArrayLayer = 0, .layerCount = 1};
        region.dstOffsets[0] = {.x = destinationX, .y = destinationY, .z = 0};
        region.dstOffsets[1] = {.x = destinationX + static_cast<i32>(width), .y = destinationY + static_cast<i32>(height), .z = 1};
        vkCmdBlitImage(main, source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image->handle,
                       VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region,
                       VK_FILTER_NEAREST);
        imageBarrier(main, source, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                     surface->layout());
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    void Renderer::read(const Texture *texture, u8 *destination) {
        GpuImage *image = texture->image;
        if (!image) return;
        if (direct && texture == &direct->texture) directResolve();
        Context &context = *contextValue;
        u64 bytes = static_cast<u64>(image->width) * image->height * 4;
        GpuBuffer readback(*context.device, *context.allocator, bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                           VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                           VK_MEMORY_PROPERTY_HOST_CACHED_BIT);
        ensureRecording();
        endPass();
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                     VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        VkBufferImageCopy region{};
        region.imageSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.imageExtent = {.width = image->width, .height = image->height, .depth = 1};
        vkCmdCopyImageToBuffer(main, image->handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.handle, 1, &region);
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        submitWhy = "flush:readback-sync"; flush();
        std::memcpy(destination, readback.mapped(), bytes);
    }

    u64 Renderer::readbackBegin(const Texture *texture, i32 x, i32 y, i32 width, i32 height) {
        u64 ticket = ++readbackTicket;
        command(op::READBACK, op::Readback{ticket, reinterpret_cast<u64>(texture), x, y, width, height});
        return ticket;
    }

    void Renderer::recordReadback(u64 ticket, const Texture *texture, i32 x, i32 y, i32 width, i32 height) {
        Readback &slot = readbacks[ticket % READBACK_SLOTS];
        slot.ticket = 0;
        if (direct && texture == &direct->texture) directResolve();
        GpuImage *image = texture->image;
        if (!image || image->format == VK_FORMAT_R16G16B16A16_SFLOAT) return;
        i32 left = clamp(x, 0, static_cast<i32>(image->width));
        i32 top = clamp(y, 0, static_cast<i32>(image->height));
        i32 right = clamp(x + width, left, static_cast<i32>(image->width));
        i32 bottom = clamp(y + height, top, static_cast<i32>(image->height));
        if (right == left || bottom == top) return;
        Context &context = *contextValue;
        u64 bytes = static_cast<u64>(right - left) * (bottom - top) * 4;
        if (!slot.buffer || slot.buffer->size < bytes) {
            std::shared_ptr<GpuBuffer> old = std::move(slot.buffer);
            if (old) defer([old] {});
            slot.buffer = std::make_shared<GpuBuffer>(*context.device, *context.allocator, bytes,
                                                      VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                                                      VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                                                      VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                                                      VK_MEMORY_PROPERTY_HOST_CACHED_BIT);
        }
        ensureRecording();
        flushBatch();
        endPass();
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                     VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        VkBufferImageCopy region{};
        region.imageSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.imageOffset = {left, top, 0};
        region.imageExtent = {.width = static_cast<u32>(right - left), .height = static_cast<u32>(bottom - top), .depth = 1};
        vkCmdCopyImageToBuffer(main, image->handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, slot.buffer->handle, 1, &region);
        imageBarrier(main, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels,
                     VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        VkMemoryBarrier toHost{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        toHost.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        toHost.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(main, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 1, &toHost, 0, nullptr, 0,
                             nullptr);
        slot.ticket = ticket;
        slot.submission = submissions;
        slot.frame = frameIndex;
        slot.width = width;
        slot.copiedWidth = static_cast<u32>(right - left);
        slot.copiedHeight = static_cast<u32>(bottom - top);
        slot.skipColumns = static_cast<u32>(left - x);
        slot.skipRows = static_cast<u32>(top - y);
    }

    // The source is BGRA. The three-component loops write one byte too many on purpose (it is overwritten by the next
    // pixel), which is why the last pixel of a row is handled apart.
    static void convertRow(i32 format, const u8 *in, u8 *out, u32 count) {
        constexpr i32 RGB = 0x1907, RGBA = 0x1908, BGR = 0x80E0, BGRA = 0x80E1;
        u32 value;
        switch (format) {
            case RGB:
                for (u32 i = 0; i + 1 < count; i++, in += 4, out += 3) {
                    std::memcpy(&value, in, 4);
                    value = (value >> 16 & 0xFF) | (value & 0xFF00) | (value & 0xFF) << 16;
                    std::memcpy(out, &value, 4);
                }
                out[0] = in[2];
                out[1] = in[1];
                out[2] = in[0];
                break;
            case BGR:
                for (u32 i = 0; i + 1 < count; i++, in += 4, out += 3) std::memcpy(out, in, 4);
                std::memcpy(out, in, 3);
                break;
            case RGBA:
                for (u32 i = 0; i < count; i++, in += 4, out += 4) {
                    std::memcpy(&value, in, 4);
                    value = (value & 0xFF00FF00) | (value & 0xFF) << 16 | (value >> 16 & 0xFF);
                    std::memcpy(out, &value, 4);
                }
                break;
            case BGRA:
                std::memcpy(out, in, static_cast<u64>(count) * 4);
                break;
            default:
                for (u32 i = 0; i < count; i++, in += 4) *out++ = in[2];
                break;
        }
    }

    bool Renderer::readbackFinish(u64 ticket, i32 format, i32 alignment, u8 *destination) {
        Readback &slot = readbacks[ticket % READBACK_SLOTS];
        if (slot.ticket != ticket) return false;
        if (slot.submission == submissions) {
            submitWhy = "flush:readback-finish"; flush();
        } else if (slot.frame != frameIndex) {
            waitFence(*contextValue->device, frames[slot.frame]->fence, "a frame being read back");
        }
        u32 components = format == 0x1907 || format == 0x80E0 ? 3 : format == 0x1908 || format == 0x80E1 ? 4 : 1;
        u64 rowBytes = static_cast<u64>(slot.width) * components;
        u64 padding = (alignment - rowBytes % alignment) % alignment;
        const u8 *source = slot.buffer->mapped();
        for (u32 row = 0; row < slot.copiedHeight; row++) {
            convertRow(format, source + static_cast<u64>(row) * slot.copiedWidth * 4,
                       destination + (static_cast<u64>(row) + slot.skipRows) * (rowBytes + padding) +
                       static_cast<u64>(slot.skipColumns) * components, slot.copiedWidth);
        }
        slot.ticket = 0;
        return true;
    }

    void Renderer::copyFramebuffer(Framebuffer *source, Framebuffer *destination, const i32 (&sourceRect)[4],
                                   const i32 (&destinationRect)[4], bool linear) {
        // A copy that reads or writes the picture being drawn straight into the window: bring the picture up to date
        // and draw into it again from here on, as a texture read of it does (directResolve), so the rest of the
        // frame lands in the picture with the copy.
        if (direct && (source == direct || destination == direct)) {
            Framebuffer *picture = direct;
            directResolve();
            direct = nullptr;
            if (requested == picture && target == surface.get()) switchTarget(picture);
        }
        DrawTarget *from = source ? static_cast<DrawTarget *>(source) : surface.get();
        DrawTarget *to = destination ? static_cast<DrawTarget *>(destination) : surface.get();
        if (from == to) return;
        ensureRecording();
        endPass(); // also applies a clear still waiting for the bound target
        struct Side {
            VkImage image;
            VkImageLayout layout;
            bool window;
            i32 height;
            i32 width;
        };
        auto side = [&](DrawTarget *drawTarget, bool write) -> std::optional<Side> {
            if (drawTarget == surface.get()) {
                // the window image can only be blitted from or into when the swapchain allows it
                if (write ? !surface->blitTarget() : !surface->readSource()) return std::nullopt;
                if (write ? !surface->acquireImage() : surface->imageIndex < 0) return std::nullopt;
                return Side{surface->image(), surface->layout(), true, static_cast<i32>(surface->height()),
                            static_cast<i32>(surface->width())};
            }
            auto *framebuffer = static_cast<Framebuffer *>(drawTarget);
            if (!framebuffer->color) return std::nullopt;
            return Side{framebuffer->color->handle, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, false,
                        static_cast<i32>(framebuffer->height()), static_cast<i32>(framebuffer->width())};
        };
        std::optional<Side> read = side(from, false), write = side(to, true);
        if (!read || !write) return;
        // OpenGL counts rows from the bottom; the window's image is stored top down, framebuffers bottom up
        auto offsets = [](const Side &at, const i32 (&rect)[4], VkOffset3D (&out)[2]) {
            out[0] = {.x = rect[0], .y = at.window ? at.height - rect[1] : rect[1], .z = 0};
            out[1] = {.x = rect[2], .y = at.window ? at.height - rect[3] : rect[3], .z = 1};
        };
        VkImageBlit region{};
        region.srcSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.dstSubresource = region.srcSubresource;
        offsets(*read, sourceRect, region.srcOffsets);
        offsets(*write, destinationRect, region.dstOffsets);
        // blit corners outside an image are not allowed: they are pulled to its edge (the scale stays close enough
        // for the copies games make, which lie inside both images anyway)
        auto inside = [](const Side &at, VkOffset3D (&corners)[2]) {
            for (VkOffset3D &corner: corners) {
                corner.x = std::clamp(corner.x, 0, at.width);
                corner.y = std::clamp(corner.y, 0, at.height);
            }
            return corners[0].x != corners[1].x && corners[0].y != corners[1].y;
        };
        if (!inside(*read, region.srcOffsets) || !inside(*write, region.dstOffsets)) return;
        crash::note("copy framebuffer", region.srcOffsets[1].x, region.srcOffsets[1].y, region.dstOffsets[1].x,
                    region.dstOffsets[1].y);
        imageBarrier(main, read->image, VK_IMAGE_ASPECT_COLOR_BIT, 1, read->layout, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        imageBarrier(main, write->image, VK_IMAGE_ASPECT_COLOR_BIT, 1, write->layout, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        vkCmdBlitImage(main, read->image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, write->image,
                       VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region, linear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST);
        imageBarrier(main, read->image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, read->layout);
        imageBarrier(main, write->image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, write->layout);
        if (write->window) surface->markWritten();
    }

    bool Renderer::blitToSurface(Framebuffer *source, u32 width, u32 height) {
        frameBlits++;
        if (source && source == direct) {
            // Already drawn into the window
            directNext = source;
            // A reader that comes between frames (a one-shot screenshot, a test tool) cannot get the window back:
            // its image already belongs to the screen. So the picture is brought up to date at the end of a frame
            // whenever it is older than ASTATINE_DIRECT_KEEP_MS (4 ms by default). Below 250 FPS that is every
            // frame; at thousands of frames a second it is one frame in many and costs little.
            if (prof::now() - directKeptAt >= directKeepNanos.load(std::memory_order_relaxed)) directCopyBack();
            return true;
        }
        if (target != surface.get() || !source || !source->color || !surface->blitTarget()) return false;
        ensureRecording();
        // The copy replaces the whole window, so a colour clear that is still waiting has nothing left to clear
        if (!passActive && !externalPass) pendingClear &= ~CLEAR_COLOR;
        endPass();
        if (!surface->acquireImage()) return true;
        width = surface->width();
        height = surface->height();
        VkImage destination = surface->image();
        VkImage image = source->color->handle;
        imageBarrier(main, image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                     VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        replaceBarrier(main, destination);
        auto sourceWidth = static_cast<i32>(source->width()), sourceHeight = static_cast<i32>(source->height());
        VkImageBlit region{};
        region.srcSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.srcOffsets[0] = {.x = 0, .y = 0, .z = 0};
        region.srcOffsets[1] = {.x = sourceWidth, .y = sourceHeight, .z = 1};
        region.dstSubresource = {.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .mipLevel = 0, .baseArrayLayer = 0, .layerCount = 1};
        region.dstOffsets[0] = {.x = 0, .y = static_cast<i32>(height), .z = 0};
        region.dstOffsets[1] = {.x = static_cast<i32>(width), .y = 0, .z = 1};
        bool scaled = source->width() != width || source->height() != height;
        vkCmdBlitImage(main, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, destination,
                       VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region, scaled ? VK_FILTER_LINEAR : VK_FILTER_NEAREST);
        imageBarrier(main, image, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        imageBarrier(main, destination, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                     surface->layout());
        surface->markWritten();
        if (!scaled && surface->readSource() && &source->pass == offscreenDepthPass.get()) directNext = source;
        return true;
    }

    VkRect2D Renderer::currentScissor() const {
        i32 targetWidth = static_cast<i32>(target->width());
        i32 targetHeight = static_cast<i32>(target->height());
        if (!state.scissorTest) {
            return {.offset = {.x = 0, .y = 0}, .extent = {.width = target->width(), .height = target->height()}};
        }
        i32 scissorX = state.scissorX, scissorY = state.scissorY;
        i32 scissorWidth = state.scissorWidth, scissorHeight = state.scissorHeight;
        if (scaleSource && target == scaleTarget) {
            // luka: render scale; the game's numbers are for the main picture
            auto scaleEdge = [](i32 at, u32 to, u32 from) {
                return static_cast<i32>((static_cast<i64>(at) * to + from / 2) / from);
            };
            i32 right = scaleEdge(scissorX + scissorWidth, target->width(), scaleSource->width());
            i32 top = scaleEdge(scissorY + scissorHeight, target->height(), scaleSource->height());
            scissorX = scaleEdge(scissorX, target->width(), scaleSource->width());
            scissorY = scaleEdge(scissorY, target->height(), scaleSource->height());
            scissorWidth = right - scissorX;
            scissorHeight = top - scissorY;
        }
        i32 y = target->pass.flipY() ? targetHeight - (scissorY + scissorHeight) : scissorY;
        i32 left = clamp(scissorX, 0, targetWidth);
        i32 top = clamp(y, 0, targetHeight);
        i32 right = clamp(scissorX + scissorWidth, left, targetWidth);
        i32 bottom = clamp(y + scissorHeight, top, targetHeight);
        return {.offset = {.x = left, .y = top},
                .extent = {.width = static_cast<u32>(right - left), .height = static_cast<u32>(bottom - top)}};
    }

    VkViewport Renderer::currentViewport() const {
        float x = static_cast<float>(state.viewportX), y = static_cast<float>(state.viewportY);
        float width = static_cast<float>(std::max(state.viewportWidth, 1));
        float height = static_cast<float>(std::max(state.viewportHeight, 1));
        if (scaleSource && target == scaleTarget) {
            // luka: render scale; the game's numbers are for the main picture
            float scaleX = static_cast<float>(target->width()) / static_cast<float>(scaleSource->width());
            float scaleY = static_cast<float>(target->height()) / static_cast<float>(scaleSource->height());
            x *= scaleX;
            y *= scaleY;
            width *= scaleX;
            height *= scaleY;
        }
        if (target->pass.flipY()) y = static_cast<float>(target->height()) - (y + height);
        return {x, y, width, height, 0.0f, 1.0f};
    }

    void Renderer::traceDraw(const std::string &name) {
        if (!prof::enabled || !frame->zones || frame->zoneCount >= FrameResources::ZONE_CAPACITY) return;
        ensureRecording();
        flushBatch();
        vkCmdWriteTimestamp(main, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, frame->zones, frame->zoneCount);
        frame->zoneNames.resize(frame->zoneCount + 1);
        frame->zoneNames[frame->zoneCount] = traceName;
        frame->zoneKinds[frame->zoneCount++] = static_cast<u8>(zoneKind);
        traceName = name;
    }

    void Renderer::zone(int kind) {
        if (!prof::enabled || !recording || !frame->zones || kind == zoneKind) return;
        if (frame->zoneCount >= FrameResources::ZONE_CAPACITY) return;
        vkCmdWriteTimestamp(main, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, frame->zones, frame->zoneCount);
        frame->zoneKinds[frame->zoneCount++] = static_cast<u8>(zoneKind);
        zoneKind = kind;
    }

    void Renderer::present() {
        crash::note("present", static_cast<long long>(frameIndex));
        renderScaleEnd(); // luka: a world pass that never finished (it threw)
        ensureRecording();
        if (externalPass && std::getenv("ASTATINE_PASS_DEBUG")) log::warn("present while a shader pack pass is open");
        // The window's depth does not live past the frame, so clearing it now would be a pass for nothing
        if (target == surface.get() && !passActive && !externalPass) pendingClear &= ~CLEAR_DEPTH;
        heldClear = 0;
        endPass();
        bool acquired = surface->imageIndex >= 0;
        SubmitSync sync;
        surface->sync(sync, main, true);
        submitWhy = "present";
        submit(sync);
        if (acquired) {
            prof::Scope timed(prof::QUEUE_PRESENT);
            surface->present();
            prof::presented();
            lastShown = prof::now();
        }
        surface->endFrame();
        if (!firstFramePresented && acquired) {
            firstFramePresented = true;
            crash::print("first frame presented");
        }
        updateDirect(acquired);
        frameIndex = (frameIndex + 1) % FRAMES;
        const u64 ended = prof::now();
        if (lastFrameEnd) frameNanos = (frameNanos * 7 + (ended - lastFrameEnd)) / 8;
        lastFrameEnd = ended;
    }

    void Renderer::flush() {
        if (!recording) return;
        bool resume = externalPass && externalResume;
        SubmitSync sync;
        surface->sync(sync, main, false);
        try {
            submit(sync);
            // luka: what frames let go of is freed oldest frame first. Without this, a shader pack switched off in this
            // frame was freed before the sets the frames in front of it still had to give back to it
            for (u32 ahead = 1; ahead < FRAMES; ahead++) frames[(frameIndex + ahead) % FRAMES]->await();
            frame->await();
            beginRecording();
        } catch (const std::exception &e) {
            if (std::getenv("ASTATINE_PASS_DEBUG")) log::warn("flush: starting to record again failed: %s", e.what());
            throw;
        } catch (...) {
            if (std::getenv("ASTATINE_PASS_DEBUG")) log::warn("flush: starting to record again failed (non-std exception)");
            throw;
        }
        if (std::getenv("ASTATINE_PASS_DEBUG")) log::warn("flush: recording again, resume=%d externalPass=%d", resume ? 1 : 0, externalPass ? 1 : 0);
        if (resume) {
            if (std::getenv("ASTATINE_PASS_DEBUG")) log::warn("shader pack pass resumed after a mid-frame submit");
            forgetBindings();
            externalResume(main); // luka: the shader pack's pass goes on where it was
        }
    }

    /*
     * luka: waiting for the window image was a bottleneck. A frame used to go to the GPU in one submission
     * that waits for the window image (at colour output), so none of its drawing could start until the screen gave an
     * image back: at thousands of frames a second the GPU sat idle about 190 us a frame while busy 71. Now, just before
     * the window image is first asked for, everything recorded so far is sent on its own, with no wait; the rest of the
     * frame (the copy into the window, or the drawing into it) goes in the frame's second pair of command buffers and is
     * the part that waits for the image. The frame's fence still comes with the last submission, which covers both
     * (a fence signal waits for every earlier submission on the queue). Only once a frame, never with a shader pack's
     * pass open. ASTATINE_SPLIT=0 is the old single submission.
     */
    void Renderer::splitSubmit() {
        if (!flags::get(flags::SPLIT) || !recording || frame->split || externalPass || passActive || !frame->tailMain) return;
        if (batchCount || !packets.empty()) return; // draws still waiting belong to a pass: keep the frame whole
        prof::Scope timed(prof::SUBMIT);
        finishSetup();
        SubmitSync sync;
        if (frame->transferRecording) {
            check(vkEndCommandBuffer(frame->transfer), "vkEndCommandBuffer");
            VkSubmitInfo transferInfo{VK_STRUCTURE_TYPE_SUBMIT_INFO};
            transferInfo.commandBufferCount = 1;
            transferInfo.pCommandBuffers = &frame->transfer;
            transferInfo.signalSemaphoreCount = 1;
            transferInfo.pSignalSemaphores = &frame->transferDone;
            check(vkQueueSubmit(contextValue->device->transferQueue, 1, &transferInfo, VK_NULL_HANDLE), "vkQueueSubmit");
            frame->transferRecording = false;
            frame->transferSubmitted = true;
            sync.wait(frame->transferDone, VK_PIPELINE_STAGE_VERTEX_INPUT_BIT);
        }
        noteCopies();
        endCommands(setup, 0);
        endCommands(main, 1);
        VkCommandBuffer buffers[2] = {setup, main};
        VkSubmitInfo info{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        info.commandBufferCount = 2;
        info.pCommandBuffers = buffers;
        info.waitSemaphoreCount = sync.waitCount;
        info.pWaitSemaphores = sync.waits;
        info.pWaitDstStageMask = sync.waitStages;
        check(vkQueueSubmit(contextValue->device->queue, 1, &info, VK_NULL_HANDLE), "vkQueueSubmit");
        submissions++;
        frame->split = true;
        setupCopies = mainCopies = 0;
        setup = frame->tailSetup;
        main = frame->tailMain;
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(vkBeginCommandBuffer(setup, &begin), "vkBeginCommandBuffer");
        check(vkBeginCommandBuffer(main, &begin), "vkBeginCommandBuffer");
        // a new command buffer has nothing bound: start its state as beginRecording does
        fixedSetsBound = true;
        boundPipeline = VK_NULL_HANDLE;
        recordIndex = -1;
        boundSets[0] = boundSets[1] = 0;
        boundVertexBuffers[0] = boundVertexBuffers[1] = VK_NULL_HANDLE;
        boundIndexBuffer = VK_NULL_HANDLE;
        boundIndexOffset = ~0ull;
        batchCount = 0;
        batchSource = nullptr;
        state.dirty = RenderState::ALL;
        Context &context = *contextValue;
        vkCmdBindDescriptorSets(main, VK_PIPELINE_BIND_POINT_GRAPHICS, context.pipelines->layout, 0, 1, &frameSet, 0,
                                nullptr);
        if (context.textures->bindless()) {
            VkDescriptorSet set = static_cast<BindlessTextureTable *>(context.textures.get())->set;
            vkCmdBindDescriptorSets(main, VK_PIPELINE_BIND_POINT_GRAPHICS, context.pipelines->layout, 1, 1, &set, 0,
                                    nullptr);
        }
    }

    // Says in the crash report which command buffer the driver could not finish, and how many copies were in it.
    void Renderer::endCommands(VkCommandBuffer commands, u32 which) {
        const u64 began = prof::now();
        VkResult result = vkEndCommandBuffer(commands);
        const u64 took = (prof::now() - began) / 1000000;
        if (result != VK_SUCCESS || took >= 250) {
            crash::note(which ? "ended drawing (result, ms, copies)" : "ended setup (result, ms, copies)",
                        static_cast<i64>(result), took, which ? mainCopies : setupCopies, submissions);
            std::fprintf(stderr, "[luka-vulkan] ending the %s commands: result %d, %llu ms, %u + %u picture copies, %s\n",
                         which ? "drawing" : "setup", static_cast<int>(result), static_cast<unsigned long long>(took),
                         setupCopies, mainCopies, submitWhy);
            std::fflush(stderr);
        }
        check(result, "vkEndCommandBuffer");
    }

    void Renderer::noteCopies() {
        if (setupCopies + mainCopies <= 256) return;
        static u32 noted = 0;
        if (noted++ >= 8) return;
        crash::note("many picture copies", setupCopies, mainCopies, submissions, 0);
        std::fprintf(stderr, "[luka-vulkan] %u + %u picture copies in one submission (%s)\n", setupCopies, mainCopies, submitWhy);
        std::fflush(stderr);
    }

    void Renderer::ensureRecording() {
        if (!recording) beginRecording();
    }

    VkCommandBuffer Renderer::setupCommands() {
        ensureRecording();
        return setup;
    }

    VkCommandBuffer Renderer::transferCommands() {
        ensureRecording();
        if (!frame->transfer || frame->transferSubmitted) { // already sent with the first half of a split frame
            markSetupTransfers();
            return setup;
        }
        if (!frame->transferRecording) {
            VkCommandBufferBeginInfo info{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
            info.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
            check(vkBeginCommandBuffer(frame->transfer, &info), "vkBeginCommandBuffer");
            frame->transferRecording = true;
        }
        return frame->transfer;
    }

    void Renderer::beginRecording() {
        frame = frames[frameIndex].get();
        {
            prof::Scope timed(prof::FENCE_WAIT);
            SlowStep slow("waiting for the graphics card to finish earlier frames");
            frame->await();
            // luka: slow frames keep the old two-in-flight pacing (see LOW_DELAY_NANOS). The slots after this one
            // hold the oldest to the newest frame; all but the newest one or two are waited for.
            const u32 newest = frameNanos > LOW_DELAY_NANOS ? 1 : frameNanos > SHORT_NANOS ? 2 : FRAMES;
            if (newest < FRAMES)
                for (u32 ahead = 1; ahead + newest < FRAMES; ahead++)
                    waitFence(*contextValue->device, frames[(frameIndex + ahead) % FRAMES]->fence, "an earlier frame");
        }
        if (growWanted && !externalPass) growTables();
        frame->reset();
        frame->split = false;
        frame->transferSubmitted = false;
        stream->begin(frameIndex);
        records->begin(frameIndex);
        sections->begin(frameIndex);
        environments->begin(frameIndex);
        setup = frame->setup;
        main = frame->main;
        surface->acquireSemaphore = frame->imageAvailable;
        // never while drawing straight into the window: the world would already be in the image that is not shown
        surface->mayDefer = frameNanos && frameNanos < PRESENT_DEFER_NANOS && !direct &&
                            prof::now() - lastShown < MAX_UNSHOWN_NANOS;
        surface->previousFrame = frames[(frameIndex + FRAMES - 1) % FRAMES]->fence;
        surface->screenHolds = screenHold && !direct && prof::now() - lastShown < SCREEN_UNSHOWN_NANOS;
        // luka: at most one shown frame per PRESENT_GAP_US while frames are fast (see core/flags.cpp)
        surface->paceHold = surface->mayDefer && presentGapActive() &&
                            prof::now() - lastShown < static_cast<u64>(flags::get(flags::PRESENT_GAP_US)) * 1000ull;
        VkCommandBufferBeginInfo info{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        info.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(vkBeginCommandBuffer(setup, &info), "vkBeginCommandBuffer");
        check(vkBeginCommandBuffer(main, &info), "vkBeginCommandBuffer");
        if (frame->timestamps) {
            vkCmdResetQueryPool(setup, frame->timestamps, 0, 2);
            vkCmdWriteTimestamp(setup, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, frame->timestamps, 0);
        }
        if (frame->zones) {
            vkCmdResetQueryPool(setup, frame->zones, 0, FrameResources::ZONE_CAPACITY);
            vkCmdWriteTimestamp(main, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, frame->zones, 0);
            frame->zoneCount = 1;
            zoneKind = prof::ZONE_OTHER;
        }
        recording = true;
        serial++;
        piecesRecorded = 0;
        setupCopies = mainCopies = 0;
        fixedSetsBound = true;
        boundPipeline = VK_NULL_HANDLE;
        recordIndex = -1;
        boundSets[0] = boundSets[1] = 0;
        boundVertexBuffers[0] = boundVertexBuffers[1] = VK_NULL_HANDLE;
        boundIndexBuffer = VK_NULL_HANDLE;
        boundIndexOffset = ~0ull;
        batchCount = 0;
        batchSource = nullptr;
        state.dirty = RenderState::ALL;
        Context &context = *contextValue;
        vkCmdBindDescriptorSets(main, VK_PIPELINE_BIND_POINT_GRAPHICS, context.pipelines->layout, 0, 1, &frameSet, 0,
                                nullptr);
        if (context.textures->bindless()) {
            VkDescriptorSet set = static_cast<BindlessTextureTable *>(context.textures.get())->set;
            vkCmdBindDescriptorSets(main, VK_PIPELINE_BIND_POINT_GRAPHICS, context.pipelines->layout, 1, 1, &set, 0,
                                    nullptr);
        }
    }

    void Renderer::submit(const SubmitSync &submitted) {
        prof::Scope timed(prof::SUBMIT);
        submissions++;
        endPass();
        if (externalPass && std::getenv("ASTATINE_PASS_DEBUG"))
            log::warn("submit %llu (%s) with a shader pack pass open, resume %s", (unsigned long long) submissions, submitWhy, externalResume ? "set" : "missing");
        if (externalPass && externalResume) vkCmdEndRenderPass(main); // luka: suspended, see flush()
        finishSetup();
        SubmitSync sync = submitted;
        if (frame->transferRecording) {
            check(vkEndCommandBuffer(frame->transfer), "vkEndCommandBuffer");
            VkSubmitInfo transferInfo{VK_STRUCTURE_TYPE_SUBMIT_INFO};
            transferInfo.commandBufferCount = 1;
            transferInfo.pCommandBuffers = &frame->transfer;
            transferInfo.signalSemaphoreCount = 1;
            transferInfo.pSignalSemaphores = &frame->transferDone;
            check(vkQueueSubmit(contextValue->device->transferQueue, 1, &transferInfo, VK_NULL_HANDLE),
                  "vkQueueSubmit");
            frame->transferRecording = false;
            sync.wait(frame->transferDone, VK_PIPELINE_STAGE_VERTEX_INPUT_BIT);
        }
        // luka: overlay semaphores signalled by OpenGL, waited once each at the fragment stage
        size_t consumed = 0;
        for (VkSemaphore semaphore : pendingOverlayWaits) {
            if (sync.waitCount >= 4) break;
            sync.wait(semaphore, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
            consumed++;
        }
        if (consumed) pendingOverlayWaits.erase(pendingOverlayWaits.begin(),
                                                pendingOverlayWaits.begin() + static_cast<std::ptrdiff_t>(consumed));
        if (frame->zones && frame->zoneCount < FrameResources::ZONE_CAPACITY) {
            vkCmdWriteTimestamp(main, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, frame->zones, frame->zoneCount);
            frame->zoneKinds[frame->zoneCount++] = static_cast<u8>(zoneKind);
            frame->zoned = true;
        }
        if (frame->timestamps) {
            vkCmdWriteTimestamp(main, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, frame->timestamps, 1);
            frame->timed = true;
        }
        noteCopies();
        endCommands(setup, 0);
        endCommands(main, 1);
        VkCommandBuffer buffers[2] = {setup, main};
        VkSubmitInfo info{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        info.commandBufferCount = 2;
        info.pCommandBuffers = buffers;
        info.waitSemaphoreCount = sync.waitCount;
        info.pWaitSemaphores = sync.waits;
        info.pWaitDstStageMask = sync.waitStages;
        info.signalSemaphoreCount = sync.signalCount;
        info.pSignalSemaphores = sync.signals;
        VkTimelineSemaphoreSubmitInfoKHR timeline{.sType = VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO_KHR};
        if (sync.timeline) {
            timeline.waitSemaphoreValueCount = sync.waitCount;
            timeline.pWaitSemaphoreValues = sync.waitValues;
            timeline.signalSemaphoreValueCount = sync.signalCount;
            timeline.pSignalSemaphoreValues = sync.signalValues;
            info.pNext = &timeline;
        }
        {
            SlowStep slow("handing the frame to the driver");
            check(vkQueueSubmit(contextValue->device->queue, 1, &info, frame->fence), "vkQueueSubmit");
        }
        if (prof::enabled) frame->submitNanos = prof::now();
        recording = false;
    }

    // luka: the game thread calls this after waitIdle, before OpenGL writes the shared overlay images for the first time
    void Renderer::transitionOverlayImages(GpuImage *const *images, u32 count) {
        if (!count) return;
        Context &context = *contextValue;
        VkCommandPool pool = VK_NULL_HANDLE;
        VkCommandPoolCreateInfo poolInfo{.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        poolInfo.flags = VK_COMMAND_POOL_CREATE_TRANSIENT_BIT;
        poolInfo.queueFamilyIndex = context.device->queueFamily;
        check(vkCreateCommandPool(context.device->handle, &poolInfo, nullptr, &pool), "vkCreateCommandPool");
        VkCommandBuffer buffer = VK_NULL_HANDLE;
        VkCommandBufferAllocateInfo allocInfo{.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        allocInfo.commandPool = pool;
        allocInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        allocInfo.commandBufferCount = 1;
        check(vkAllocateCommandBuffers(context.device->handle, &allocInfo, &buffer), "vkAllocateCommandBuffers");
        VkCommandBufferBeginInfo begin{.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(vkBeginCommandBuffer(buffer, &begin), "vkBeginCommandBuffer");
        for (u32 i = 0; i < count; i++) {
            imageBarrier(buffer, images[i]->handle, VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_UNDEFINED,
                         VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        check(vkEndCommandBuffer(buffer), "vkEndCommandBuffer");
        VkFence fence = VK_NULL_HANDLE;
        VkFenceCreateInfo fenceInfo{.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(context.device->handle, &fenceInfo, nullptr, &fence), "vkCreateFence");
        VkSubmitInfo submitInfo{.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submitInfo.commandBufferCount = 1;
        submitInfo.pCommandBuffers = &buffer;
        check(vkQueueSubmit(context.device->queue, 1, &submitInfo, fence), "vkQueueSubmit");
        waitFence(*context.device, fence, "overlay image setup");
        vkDestroyFence(context.device->handle, fence, nullptr);
        vkDestroyCommandPool(context.device->handle, pool, nullptr);
    }

    void Renderer::finishSetup() {
        for (Texture *texture: pendingTextures) {
            // luka: a frame sent in two parts comes here twice. An upload after the first time has to be noted again, or
            // the picture stays in the layout for copies.
            texture->pendingSerial = 0;
            GpuImage *image = texture->image;
            if (!image) continue;
            imageBarrier(setup, image->handle, VK_IMAGE_ASPECT_COLOR_BIT, image->levels, texture->layout,
                         VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            texture->layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        }
        pendingTextures.clear();
        for (GpuImage *image: pendingDepth) {
            imageBarrier(setup, image->handle, image->aspect, 1, VK_IMAGE_LAYOUT_UNDEFINED,
                         VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        }
        pendingDepth.clear();
        if (setupTransfers) {
            VkMemoryBarrier barrier{.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER};
            barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
            barrier.dstAccessMask = VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDEX_READ_BIT;
            vkCmdPipelineBarrier(setup, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_VERTEX_INPUT_BIT, 0, 1,
                                 &barrier, 0, nullptr, 0, nullptr);
            setupTransfers = false;
        }
    }

    void Renderer::reserve(u64 bytes, u64 sectionBytes) {
        ensureRecording();
        u64 room = bytes + 64ull * INDIRECT_STRIDE * 4 + 64;
        if (stream->remaining(16) < room || records->remaining(sizeof(DrawRecord)) < sizeof(DrawRecord) * 2 ||
            sections->remaining(sizeof(SectionDraw)) < sectionBytes ||
            environments->remaining(sizeof(EnvironmentBlock)) < sizeof(EnvironmentBlock) * (2 + programBlocks())) {
            submitWhy = stream->remaining(16) < room ? "flush:rings-full(stream)" : records->remaining(sizeof(DrawRecord)) < sizeof(DrawRecord) * 2 ? "flush:rings-full(records)" : sections->remaining(sizeof(SectionDraw)) < sectionBytes ? "flush:rings-full(sections)" : "flush:rings-full(environments)";
            if (stream->remaining(16) >= room) growWanted = true;
            flush();
        }
    }

    bool Renderer::prepare(u64 bytes, u64 sectionBytes) {
        reserve(bytes, sectionBytes);
        flushBatch();
        return beginPass();
    }

    u8 *Renderer::stage(u64 bytes, VkBuffer &buffer, u64 &offset) {
        ensureRecording();
        if (bytes <= STREAM_SIZE / 2) {
            if (stream->remaining(16) < bytes) { submitWhy = "flush:stream-full"; flush(); }
            offset = stream->allocate(bytes, 16);
            buffer = stream->handle();
            stagingBuffer = buffer;
            stagingOffset = offset;
            return stream->address(offset);
        }
        Context &context = *contextValue;
        auto *temporary = new GpuBuffer(*context.device, *context.allocator, bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                                        context.device->cachedStreams() ? context.device->streamMemory() : 0);
        defer([temporary] { delete temporary; });
        buffer = temporary->handle;
        offset = 0;
        stagingBuffer = buffer;
        stagingOffset = 0;
        return temporary->mapped();
    }

    bool Renderer::beginPass() {
        if (passActive || externalPass) return true;
        VkFramebuffer framebuffer = target->framebuffer();
        if (!framebuffer) {
            pendingClear = 0;
            return false;
        }
        VkAttachmentLoadOp colorLoad = (pendingClear & CLEAR_COLOR) ? VK_ATTACHMENT_LOAD_OP_CLEAR : target->loadOp();
        VkAttachmentLoadOp depthLoad = (pendingClear & CLEAR_DEPTH) ? VK_ATTACHMENT_LOAD_OP_CLEAR : target->depthLoadOp();
        VkClearValue clearValues[18]{};
        std::memcpy(clearValues[0].color.float32, clearColorValue, sizeof(clearColorValue));
        u32 depthIndex = std::min(target->depthAttachmentIndex(), 17u);
        clearValues[depthIndex].depthStencil = {clearDepthValue, 0};
        VkRenderPassBeginInfo info{.sType = VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        info.renderPass = target->renderPass(colorLoad, depthLoad);
        info.framebuffer = framebuffer;
        info.renderArea.extent = {.width = target->width(), .height = target->height()};
        info.clearValueCount = depthIndex + 1;
        info.pClearValues = clearValues;
        vkCmdBeginRenderPass(main, &info, VK_SUBPASS_CONTENTS_INLINE);
        prof::count(prof::PART + prof::N_PASSES, 1);
        if (colorLoad == VK_ATTACHMENT_LOAD_OP_LOAD) prof::count(prof::PART + prof::N_LOADS, 1);
        target->passStarted();
        pendingClear = 0;
        passActive = true;
        VkRect2D scissor{.offset = {.x = 0, .y = 0}, .extent = {.width = target->width(), .height = target->height()}};
        vkCmdSetScissor(main, 0, 1, &scissor);
        state.dirty |= RenderState::VIEWPORT;
        return true;
    }

    void Renderer::endPass() {
        if (externalPass) {
            flushBatch();
            return;
        }
        if (!passActive && pendingClear != 0) beginPass();
        if (!passActive) return;
        flushBatch();
        vkCmdEndRenderPass(main);
        passActive = false;
    }

    void Renderer::clearAttachments(u32 attachments) const {
        VkClearAttachment clears[2]{};
        u32 count = 0;
        if (attachments & CLEAR_COLOR) {
            clears[count].aspectMask = VK_IMAGE_ASPECT_COLOR_BIT;
            clears[count].colorAttachment = 0;
            std::memcpy(clears[count].clearValue.color.float32, clearColorValue, sizeof(clearColorValue));
            count++;
        }
        if (attachments & CLEAR_DEPTH) {
            clears[count].aspectMask = VK_IMAGE_ASPECT_DEPTH_BIT;
            clears[count].clearValue.depthStencil = {.depth = clearDepthValue, .stencil = 0};
            count++;
        }
        VkClearRect rect{
            .rect = {.offset = {.x = 0, .y = 0}, .extent = {.width = target->width(), .height = target->height()}},
            .baseArrayLayer = 0, .layerCount = 1
        };
        vkCmdClearAttachments(main, count, clears, 1, &rect);
    }

    void Renderer::clearMasked() {
        const VertexLayout &layout = layouts.position();
        if (!prepare(48)) return;
        u64 positions = stream->allocate(48, 16);
        constexpr float corners[12] = {-1, -1, 0, 1, -1, 0, -1, 1, 0, 1, 1, 0};
        std::memcpy(stream->address(positions), corners, sizeof(corners));
        EnvironmentBlock *block;
        i32 environment = allocateEnvironment(block);
        std::memset(block, 0, sizeof(EnvironmentBlock));
        constexpr float identity[16] = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0.5f, 0, 0, 0, 0.5f, 1};
        std::memcpy(block->projection, identity, sizeof(identity));
        u64 recordOffset = records->allocate(sizeof(DrawRecord), sizeof(DrawRecord));
        auto *drawRecord = reinterpret_cast<DrawRecord *>(records->address(recordOffset));
        std::memset(drawRecord, 0, sizeof(DrawRecord));
        mat4::identity(drawRecord->modelView);
        std::memcpy(drawRecord->color, clearColorValue, sizeof(clearColorValue));
        drawRecord->textures[3] = environment;
        u64 pipelineKey = key::draw(
            (static_cast<u64>(VK_COMPARE_OP_ALWAYS) << key::COMPARE_SHIFT) | (
                static_cast<u64>(state.colorMaskValue) << key::COLOR_MASK_SHIFT),
            VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, target->pass.id, layout.id);
        resolveTextures();
        try {
            bindPipeline(contextValue->pipelines->get(pipelineKey, layout, target->pass));
        } catch (const VulkanError &error) {
            if (error.result != VK_ERROR_UNKNOWN) throw;
            return; // the driver died on this shader: nothing is cleared
        }
        VkViewport viewport{0, 0, static_cast<float>(target->width()), static_cast<float>(target->height()), 0, 1};
        vkCmdSetViewport(main, 0, 1, &viewport);
        setVertexBuffers(stream->handle(), positions, VK_NULL_HANDLE, 0);
        vkCmdDraw(main, 4, 1, 0, static_cast<u32>(recordOffset / sizeof(DrawRecord)));
        state.dirty |= RenderState::VIEWPORT | RenderState::LINE_WIDTH |
                RenderState::DEPTH_BIAS;
    }

    u64 Renderer::writeIndices(u64 bytes) const {
        if (bytes == 0) return 0;
        u64 offset = stream->allocate(bytes, 4);
        plan.generate(reinterpret_cast<u32 *>(stream->address(offset)));
        return offset;
    }

    void Renderer::useFixedSets() {
        if (!fixedSetsBound) bindFixedSets();
    }

    void Renderer::bindFixedSets() {
        Context &context = *contextValue;
        flushBatch();
        vkCmdBindDescriptorSets(main, VK_PIPELINE_BIND_POINT_GRAPHICS, context.pipelines->layout, 0, 1, &frameSet, 0,
                                nullptr);
        if (context.textures->bindless()) {
            VkDescriptorSet set = static_cast<BindlessTextureTable *>(context.textures.get())->set;
            vkCmdBindDescriptorSets(main, VK_PIPELINE_BIND_POINT_GRAPHICS, context.pipelines->layout, 1, 1, &set, 0,
                                    nullptr);
        }
        boundSets[0] = boundSets[1] = 0;
        fixedSetsBound = true;
    }

    void Renderer::forgetBindings() {
        boundPipeline = VK_NULL_HANDLE;
        boundVertexBuffers[0] = boundVertexBuffers[1] = VK_NULL_HANDLE;
        boundIndexBuffer = VK_NULL_HANDLE;
        boundIndexOffset = ~0ull;
        fixedSetsBound = false;
        state.dirty |= RenderState::VIEWPORT | RenderState::LINE_WIDTH | RenderState::DEPTH_BIAS;
    }

    void Renderer::bindFramebufferTarget(Framebuffer *framebuffer) {
        DrawTarget *next = framebuffer ? static_cast<DrawTarget *>(framebuffer) : surface.get();
        if (next == target) return;
        holdSurfaceClear();
        endPass();
        target = next;
        restoreSurfaceClear();
        state.dirty |= RenderState::VIEWPORT | RenderState::ENVIRONMENT;
    }

    bool Renderer::bindState(const VertexLayout &layout, u32 topology) {
        Context &context = *contextValue;
        if (state.dirty & RenderState::TEXTURES) resolveTextures();
        if (state.dirty & RenderState::ENVIRONMENT) {
            EnvironmentBlock *block;
            currentEnvironment = allocateEnvironment(block, programBlocks());
            writeEnvironment(block, !externalPass && target->pass.flipY());
            writeProgramData(block, !externalPass && target->pass.flipY());
            recordIndex = -1;
            state.dirty &= ~RenderState::ENVIRONMENT;
        }
        if (externalPass) {
            flushBatch();
            return true;
        }
        u64 pipelineKey = key::draw(state.pipelineState(), topology, target->pass.id, layout.id);
        if (layout.terrain) {
            // terrain ignores custom programs; their bits carry the greedy flag instead (key::TERRAIN_GREEDY)
            pipelineKey &= ~(((1ull << key::CUSTOM_PROGRAM_BITS) - 1) << key::CUSTOM_PROGRAM_SHIFT);
            if (terrainGreedy) pipelineKey |= key::TERRAIN_GREEDY;
        }
        bindPipeline(context.pipelines->get(pipelineKey, layout, target->pass));
        useFixedSets();
        if (state.dirty & RenderState::VIEWPORT) {
            flushBatch();
            VkViewport viewport = currentViewport();
            vkCmdSetViewport(main, 0, 1, &viewport);
            VkRect2D scissor = currentScissor();
            vkCmdSetScissor(main, 0, 1, &scissor);
        }
        if (state.dirty & RenderState::LINE_WIDTH) {
            flushBatch();
            Device &device = *context.device;
            vkCmdSetLineWidth(main, device.wideLines ? clamp(state.lineWidthValue, 1.0f, device.lineWidthMax) : 1.0f);
        }
        if (state.dirty & RenderState::DEPTH_BIAS) {
            flushBatch();
            vkCmdSetDepthBias(main, state.offsetUnits, 0.0f, state.offsetFactor);
        }
        state.dirty &= ~(RenderState::VIEWPORT | RenderState::LINE_WIDTH | RenderState::DEPTH_BIAS |
                         RenderState::PIPELINE);
        return true;
    }

    void Renderer::resolveTextures() {
        Context &context = *contextValue;
        u32 flags = 0;
        // luka: a mod's GLSL program samples what is bound to a unit whether or not GL_TEXTURE_2D is enabled there
        bool custom = state.customProgramValue != 0 && context.textures->bindless();
        int units = custom ? 6 : 2;
        for (int unit = 0; unit < units; unit++) {
            if (Texture *texture = state.boundTexture(unit);
                texture && (custom || state.textureEnabled(unit)) && texture->complete()) {
                texture->usedSerial = serial;
                if (unit < 2) flags |= (1u << unit) | (texture->clampFlags() << (2 + unit * 2));
                textureHandles[unit] = texture->handle();
            } else {
                textureHandles[unit] = fallback->handle();
            }
        }
        textureFlags = flags;
        recordIndex = -1;
        state.dirty &= ~RenderState::TEXTURES;
        if (!context.textures->bindless() && (boundSets[0] != textureHandles[0] || boundSets[1] != textureHandles[1])) {
            flushBatch();
            boundSets[0] = textureHandles[0];
            boundSets[1] = textureHandles[1];
            VkDescriptorSet sets[2] = {
                reinterpret_cast<VkDescriptorSet>(textureHandles[0]),
                reinterpret_cast<VkDescriptorSet>(textureHandles[1])
            };
            vkCmdBindDescriptorSets(main, VK_PIPELINE_BIND_POINT_GRAPHICS, context.pipelines->layout, 1, 2, sets, 0,
                                    nullptr);
        }
    }

    u32 Renderer::record() {
        i32 blend[4] = {0, 0, 0, 0};
        if (state.blending() && externalPass) state.blendFactors(blend);
        bool fogOff = irisFogOff && externalPass;
        i32 stage = externalPass ? irisRenderStage : 0;
        bool blendChanged = std::memcmp(blend, recordBlend, sizeof(blend)) != 0 || fogOff != recordFogOff || stage != recordStage;
        if (recordIndex >= 0 && !blendChanged && !(state.dirty & RenderState::TRANSFORM)) return static_cast<u32>(recordIndex);
        std::memcpy(recordBlend, blend, sizeof(blend));
        recordFogOff = fogOff;
        recordStage = stage;
        u64 offset = records->allocate(sizeof(DrawRecord), sizeof(DrawRecord));
        bool bindless = contextValue->textures->bindless();
        // put together in ordinary memory and copied over once: the table lies in memory that is slow to write in pieces
        DrawRecord local{};
        auto *table = reinterpret_cast<DrawRecord *>(records->address(offset));
        bool fast = flags::get(flags::FAST_SMALL) != 0;
        writeRecord(fast ? &local : table, textureFlags | (fogOff ? FOG_OFF_FLAG : 0u),
                    bindless ? static_cast<i32>(textureHandles[0]) : 0,
                    bindless ? static_cast<i32>(textureHandles[1]) : 0);
        if (fast) std::memcpy(table, &local, sizeof(DrawRecord));
        recordIndex = static_cast<i64>(offset / sizeof(DrawRecord));
        state.dirty &= ~RenderState::TRANSFORM;
        return static_cast<u32>(recordIndex);
    }

    i32 Renderer::allocateEnvironment(EnvironmentBlock *&block, u32 extraBlocks) {
        u64 offset = environments->allocate(sizeof(EnvironmentBlock) * (1 + extraBlocks), sizeof(EnvironmentBlock));
        block = reinterpret_cast<EnvironmentBlock *>(environments->address(offset));
        return static_cast<i32>(offset / sizeof(EnvironmentBlock));
    }

    void Renderer::bindPipeline(VkPipeline pipeline) {
        if (pipeline == boundPipeline) return;
        flushBatch();
        vkCmdBindPipeline(main, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        boundPipeline = pipeline;
    }

    void Renderer::bindMesh(const GeometryPool *pool) {
        if (pool->positions) {
            setVertexBuffers(pool->positions->handle, 0, pool->attributes ? pool->attributes->handle : VK_NULL_HANDLE,
                             0);
        } else {
            setVertexBuffers(pool->attributes->handle, 0, VK_NULL_HANDLE, 0);
        }
    }

    void Renderer::setVertexBuffers(VkBuffer first, u64 firstOffset, VkBuffer second, u64 secondOffset) {
        u32 count = second ? 2 : 1;
        if (boundVertexBuffers[0] == first && boundVertexOffsets[0] == firstOffset &&
            (count == 1 || (boundVertexBuffers[1] == second && boundVertexOffsets[1] == secondOffset))) {
            return;
        }
        flushBatch();
        VkBuffer buffers[2] = {first, second};
        VkDeviceSize offsets[2] = {firstOffset, secondOffset};
        vkCmdBindVertexBuffers(main, 0, count, buffers, offsets);
        boundVertexBuffers[0] = first;
        boundVertexOffsets[0] = firstOffset;
        boundVertexBuffers[1] = second;
        boundVertexOffsets[1] = secondOffset;
    }

    void Renderer::bindIndices(VkBuffer buffer, u64 offset) {
        if (boundIndexBuffer == buffer && boundIndexOffset == offset) return;
        vkCmdBindIndexBuffer(main, buffer, offset, VK_INDEX_TYPE_UINT32);
        boundIndexBuffer = buffer;
        boundIndexOffset = offset;
    }

    void Renderer::bindQuadIndices(bool flat) {
        bindIndices(quadIndices->handle, flat ? u64(MAX_QUADS) * 6 * 4 : 0);
    }

    void Renderer::issue(u32 drawRecord, u32 firstVertex, VkBuffer indexBuffer, u64 indexOffset) {
        switch (plan.indexing) {
            case PrimitivePlan::DIRECT:
                vkCmdDraw(main, plan.vertexCount, 1, firstVertex, drawRecord);
                break;
            case PrimitivePlan::GENERATED:
                bindIndices(indexBuffer, indexOffset);
                vkCmdDrawIndexed(main, plan.indexCount, 1, 0, static_cast<i32>(firstVertex), drawRecord);
                break;
            default: {
                bindQuadIndices(state.flatShading);
                u32 quads = plan.vertexCount / 4;
                for (u32 quad = 0; quad < quads;) {
                    u32 run = std::min(MAX_QUADS, quads - quad);
                    vkCmdDrawIndexed(main, run * 6, 1, 0, static_cast<i32>(firstVertex + quad * 4), drawRecord);
                    quad += run;
                }
                break;
            }
        }
    }

    void Renderer::beginCapture() {
        ensureRecording();
        flushBatch();
        capturing = !externalPass && contextValue->textures->bindless();
    }

    void Renderer::endCapture() {
        if (!capturing) return;
        flushBatch();
        capturing = false;
    }

    Renderer::DynamicState Renderer::currentDynamicState() const {
        DynamicState dynamic{};
        dynamic.viewport = currentViewport();
        dynamic.scissor = currentScissor();
        Device &device = *contextValue->device;
        dynamic.lineWidth = device.wideLines ? clamp(state.lineWidthValue, 1.0f, device.lineWidthMax) : 1.0f;
        dynamic.biasUnits = state.offsetUnits;
        dynamic.biasFactor = state.offsetFactor;
        return dynamic;
    }

    void Renderer::drawOrder(u64 pipelineState, bool &ordered, bool &addsLight) {
        u32 compare = static_cast<u32>(pipelineState >> key::COMPARE_SHIFT) & 7;
        ordered = (pipelineState & (key::BLEND | key::LOGIC_OP)) != 0 ||
                       (pipelineState & key::DEPTH_TEST) == 0 || (pipelineState & key::DEPTH_WRITE) == 0 ||
                       compare == static_cast<u32>(0x0202 - gl::NEVER);
        // glint: colour + what was there, no depth written. Adding is the same in any order, and nothing in between changes
        // which pixels pass the depth test.
        constexpr u32 ONE = 1; // VK_BLEND_FACTOR_ONE
        auto readsTarget = [](u32 factor) {
            return factor == VK_BLEND_FACTOR_DST_COLOR || factor == VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR ||
                   factor == VK_BLEND_FACTOR_DST_ALPHA || factor == VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA ||
                   factor == VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
        };
        addsLight = (pipelineState & key::BLEND) != 0 &&
                         (pipelineState & (key::DEPTH_WRITE | key::LOGIC_OP | key::BLEND_MAX)) == 0 &&
                         key::field(pipelineState, key::DESTINATION_COLOR_SHIFT, 5) == ONE &&
                         key::field(pipelineState, key::DESTINATION_ALPHA_SHIFT, 5) == ONE &&
                         !readsTarget(key::field(pipelineState, key::SOURCE_COLOR_SHIFT, 5)) &&
                         !readsTarget(key::field(pipelineState, key::SOURCE_ALPHA_SHIFT, 5));
    }

    void Renderer::capture(const VertexLayout &layout, u32 topology, VkBuffer first, u64 firstOffset, VkBuffer second,
                           u64 secondOffset, u32 firstVertex, u32 vertices, bool flat) {
        Context &context = *contextValue;
        if (state.dirty & RenderState::TEXTURES) resolveTextures();
        if (state.dirty & RenderState::ENVIRONMENT) {
            EnvironmentBlock *block;
            currentEnvironment = allocateEnvironment(block, programBlocks());
            writeEnvironment(block, target->pass.flipY());
            writeProgramData(block, target->pass.flipY());
            recordIndex = -1;
            state.dirty &= ~RenderState::ENVIRONMENT;
        }
        u64 pipelineState = state.pipelineState();
        u32 quads = vertices / 4;
        if (flags::get(flags::FAST_SMALL) && lastCapture.valid && !(state.dirty & ~RenderState::TRANSFORM) &&
            lastCapture.first == first && lastCapture.firstOffset == firstOffset && lastCapture.second == second &&
            lastCapture.secondOffset == secondOffset && lastCapture.pipelineState == pipelineState &&
            lastCapture.target == target && lastCapture.layoutId == layout.id && lastCapture.topology == topology &&
            lastCapture.flat == flat) {
            u32 drawRecord = record();
            for (u32 quad = 0; quad < quads;) {
                u32 run = std::min(MAX_QUADS, quads - quad);
                packets.push_back({lastPacketState, run * 6, firstVertex + quad * 4, drawRecord, lastCapture.ordered, lastCapture.addsLight});
                quad += run;
            }
            return;
        }
        VkPipeline pipeline = context.pipelines->get(key::draw(pipelineState, topology, target->pass.id, layout.id), layout,
                                                     target->pass);
        constexpr u32 DYNAMIC = RenderState::VIEWPORT | RenderState::LINE_WIDTH | RenderState::DEPTH_BIAS;
        if (dynamicStates.empty() || (state.dirty & DYNAMIC)) {
            DynamicState dynamic = currentDynamicState();
            if (dynamicStates.empty() || std::memcmp(&dynamicStates.back(), &dynamic, sizeof(DynamicState)) != 0) {
                dynamicStates.push_back(dynamic);
            }
        }
        state.dirty &= ~(DYNAMIC | RenderState::PIPELINE);
        u32 drawRecord = record();
        bool ordered, addsLight;
        drawOrder(pipelineState, ordered, addsLight);
        u32 dynamicIndex = static_cast<u32>(dynamicStates.size() - 1);
        PacketState packetState{pipeline, {first, second}, {firstOffset, second ? secondOffset : 0}, dynamicIndex, flat};
        if (packetStates.empty() || !(packetStates[lastPacketState] == packetState)) {
            // the newest first; a state further back than this is entered again, which only costs setting it twice
            constexpr size_t LOOK_BACK = 64;
            size_t known = packetStates.size(), oldest = known > LOOK_BACK ? known - LOOK_BACK : 0, at = known;
            while (at > oldest && !(packetStates[at - 1] == packetState)) at--;
            if (at > oldest) {
                lastPacketState = static_cast<u32>(at - 1);
            } else {
                lastPacketState = static_cast<u32>(known);
                packetStates.push_back(packetState);
            }
        }
        lastCapture = {true, target, layout.id, topology, first, second, firstOffset, secondOffset, flat, pipelineState, ordered, addsLight};
        for (u32 quad = 0; quad < quads;) {
            u32 run = std::min(MAX_QUADS, quads - quad);
            packets.push_back({lastPacketState, run * 6, firstVertex + quad * 4, drawRecord, ordered, addsLight});
            quad += run;
        }
    }

    void Renderer::groupByState(size_t from) {
        size_t count = packetOrder.size() - from;
        if (count < 3) return;
        stateStarts.assign(packetStates.size() + 1, 0);
        for (size_t i = from; i < packetOrder.size(); i++) stateStarts[packets[packetOrder[i]].state + 1]++;
        for (size_t i = 1; i < stateStarts.size(); i++) stateStarts[i] += stateStarts[i - 1];
        stateSorted.resize(count);
        for (size_t i = from; i < packetOrder.size(); i++) stateSorted[stateStarts[packets[packetOrder[i]].state]++] = packetOrder[i];
        std::copy(stateSorted.begin(), stateSorted.end(), packetOrder.begin() + static_cast<std::ptrdiff_t>(from));
    }

    void Renderer::emitPackets() {
        emitting = true;
        submitBatch();
        u32 count = static_cast<u32>(packets.size());
        packetOrder.clear();
        for (u32 i = 0; i < count; i++) {
            if (!packets[i].ordered) packetOrder.push_back(i);
        }
        groupByState(0);
        bool group = flags::get(flags::GROUP_LIGHT) != 0;
        size_t run = packetOrder.size(); // where the current run of draws that only add light starts
        for (u32 i = 0; i < count; i++) {
            if (!packets[i].ordered) continue;
            bool light = group && packets[i].addsLight;
            if (!light) groupByState(run);
            packetOrder.push_back(i);
            if (!light) run = packetOrder.size();
        }
        groupByState(run);
        u32 boundDynamic = ~0u;
        u32 setState = ~0u;
        for (u32 index: packetOrder) {
            const Packet &packet = packets[index];
            if (packet.state != setState) {
                const PacketState &next = packetStates[packet.state];
                if (next.pipeline != boundPipeline) {
                    submitBatch();
                    vkCmdBindPipeline(main, VK_PIPELINE_BIND_POINT_GRAPHICS, next.pipeline);
                    boundPipeline = next.pipeline;
                    useFixedSets();
                }
                if (next.dynamic != boundDynamic) {
                    submitBatch();
                    const DynamicState &dynamic = dynamicStates[next.dynamic];
                    vkCmdSetViewport(main, 0, 1, &dynamic.viewport);
                    vkCmdSetScissor(main, 0, 1, &dynamic.scissor);
                    vkCmdSetLineWidth(main, dynamic.lineWidth);
                    vkCmdSetDepthBias(main, dynamic.biasUnits, 0.0f, dynamic.biasFactor);
                    boundDynamic = next.dynamic;
                }
                u32 bufferCount = next.buffers[1] ? 2 : 1;
                if (boundVertexBuffers[0] != next.buffers[0] || boundVertexOffsets[0] != next.offsets[0] ||
                    (bufferCount == 2 && (boundVertexBuffers[1] != next.buffers[1] ||
                                          boundVertexOffsets[1] != next.offsets[1]))) {
                    submitBatch();
                    VkDeviceSize offsets[2] = {next.offsets[0], next.offsets[1]};
                    vkCmdBindVertexBuffers(main, 0, bufferCount, next.buffers, offsets);
                    boundVertexBuffers[0] = next.buffers[0];
                    boundVertexOffsets[0] = next.offsets[0];
                    boundVertexBuffers[1] = next.buffers[1];
                    boundVertexOffsets[1] = next.offsets[1];
                }
                if (batchCount > 0 && batchFlat != next.flat) submitBatch();
                batchFlat = next.flat;
                setState = packet.state;
            }
            if (batchCount == BATCH_SIZE) submitBatch();
            batchIndexCounts[batchCount] = packet.indexCount;
            batchVertexOffsets[batchCount] = packet.vertexOffset;
            batchRecords[batchCount] = packet.record;
            batchCount++;
        }
        submitBatch();
        packets.clear();
        packetStates.clear();
        poses.packetAge++;
        lastCapture.valid = false;
        lastPacketState = 0;
        dynamicStates.clear();
        batchSource = nullptr;
        state.dirty |= RenderState::VIEWPORT | RenderState::LINE_WIDTH | RenderState::DEPTH_BIAS;
        emitting = false;
    }

    void Renderer::flushBatch() {
        if (!packets.empty() && !emitting) emitPackets();
        submitBatch();
    }

    void Renderer::submitBatch() {
        u32 count = batchCount;
        if (count == 0) return;
        batchCount = 0;
        bindQuadIndices(batchFlat);
        Device &device = *contextValue->device;
        u64 offset = device.multiDrawIndirect && count > 1
                         ? stream->allocate(static_cast<u64>(count) * INDIRECT_STRIDE, 4)
                         : FrameStream::FAILED;
        if (offset == FrameStream::FAILED) {
            for (u32 i = 0; i < count; i++) {
                vkCmdDrawIndexed(main, batchIndexCounts[i], 1, 0, static_cast<i32>(batchVertexOffsets[i]),
                                 batchRecords[i]);
            }
            return;
        }
        auto *commands = reinterpret_cast<VkDrawIndexedIndirectCommand *>(stream->address(offset));
        for (u32 i = 0; i < count; i++) {
            commands[i] = {batchIndexCounts[i], 1, 0, static_cast<i32>(batchVertexOffsets[i]), batchRecords[i]};
        }
        for (u32 first = 0; first < count;) {
            u32 draws = std::min(count - first, device.maxDrawIndirectCount);
            vkCmdDrawIndexedIndirect(main, stream->handle(), offset + static_cast<u64>(first) * INDIRECT_STRIDE, draws,
                                     INDIRECT_STRIDE);
            first += draws;
        }
    }

    void Renderer::uploadQuadIndices() {
        u64 bytes = static_cast<u64>(MAX_QUADS) * 6 * 4;
        VkBuffer buffer;
        u64 offset;
        auto *indices = reinterpret_cast<u32 *>(stage(bytes * 2, buffer, offset));
        u32 *flat = indices + MAX_QUADS * 6;
        for (u32 quad = 0; quad < MAX_QUADS; quad++) {
            u32 base = quad * 4;
            u32 *smooth = indices + quad * 6;
            smooth[0] = base;
            smooth[1] = base + 1;
            smooth[2] = base + 2;
            smooth[3] = base;
            smooth[4] = base + 2;
            smooth[5] = base + 3;
            u32 *leading = flat + quad * 6;
            leading[0] = base + 3;
            leading[1] = base;
            leading[2] = base + 1;
            leading[3] = base + 3;
            leading[4] = base + 1;
            leading[5] = base + 2;
        }
        VkBufferCopy region{offset, 0, bytes * 2};
        vkCmdCopyBuffer(setup, buffer, quadIndices->handle, 1, &region);
        setupTransfers = true;
    }

    void Renderer::createFrameSet() {
        Context &context = *contextValue;
        VkDevice device = context.device->handle;
        VkDescriptorPoolSize sizes[1] = {
            {.type = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .descriptorCount = 3}
        };
        VkDescriptorPoolCreateInfo poolInfo{.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        poolInfo.maxSets = 1;
        poolInfo.poolSizeCount = 1;
        poolInfo.pPoolSizes = sizes;
        check(vkCreateDescriptorPool(device, &poolInfo, nullptr, &framePool), "vkCreateDescriptorPool");
        VkDescriptorSetAllocateInfo allocateInfo{.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        allocateInfo.descriptorPool = framePool;
        allocateInfo.descriptorSetCount = 1;
        allocateInfo.pSetLayouts = &context.pipelines->frameSetLayout;
        check(vkAllocateDescriptorSets(device, &allocateInfo, &frameSet), "vkAllocateDescriptorSets");
        writeFrameSet();
    }

    void Renderer::writeFrameSet() {
        VkDevice device = contextValue->device->handle;
        VkDescriptorBufferInfo environment{.buffer = environments->handle(), .offset = 0, .range = VK_WHOLE_SIZE};
        VkDescriptorBufferInfo draws{.buffer = records->handle(), .offset = 0, .range = VK_WHOLE_SIZE};
        VkDescriptorBufferInfo terrainSections{.buffer = sections->handle(), .offset = 0, .range = VK_WHOLE_SIZE};
        VkWriteDescriptorSet writes[3]{};
        for (u32 i = 0; i < 3; i++) {
            writes[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
            writes[i].dstSet = frameSet;
            writes[i].dstBinding = i;
            writes[i].descriptorCount = 1;
        }
        writes[0].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        writes[0].pBufferInfo = &environment;
        writes[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        writes[1].pBufferInfo = &draws;
        writes[2].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        writes[2].pBufferInfo = &terrainSections;
        vkUpdateDescriptorSets(device, 3, writes, 0, nullptr);
    }

    /**
     * The tables the shaders read for every draw. Many cards only have a 256 MB window of memory that both sides reach,
     * shared by every program. The full tables often found no room there and ended up in the PC's memory, where each
     * read of a vertex shader goes over the bus (40 players in view: 3,360 against 3,730 FPS). So they start small, on the
     * card, which is enough for nearly every scene; one that outgrows them gets the full size (growTables).
     */
    void Renderer::createTables(bool full) {
        struct Table {
            std::unique_ptr<FrameStream> &stream;
            u64 stride, count, small;
            const char *name;
        };
        Table tables[3] = {
            {environments, sizeof(EnvironmentBlock), ENVIRONMENTS_PER_FRAME, 1ull << 11, "environments"},
            {records, sizeof(DrawRecord), RECORDS_PER_FRAME, 1ull << 14, "records"},
            {sections, sizeof(SectionDraw), SECTIONS_PER_FRAME, 1ull << 17, "sections"},
        };
        const Device &device = *contextValue->device;
        MemoryAllocator &allocator = *contextValue->allocator;
        smallTables = false;
        std::string places;
        for (auto &[stream, stride, count, small, name]: tables) {
            std::unique_ptr<FrameStream> made;
            u64 behind = &stream == &records ? Poses::TABLE_RECORDS * sizeof(DrawRecord) : 0; // recorded bodies (render/poses.h)
            const char *place = full ? "card, full size" : "card";
            try {
                made = std::make_unique<FrameStream>(device, allocator, (full ? count : small) * stride, FRAMES,
                                                     VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, behind, true);
                if (!full) smallTables = true;
            } catch (const std::exception &) {
                // no room there: any memory
            }
            if (!made) {
                made = std::make_unique<FrameStream>(device, allocator, count * stride, FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, behind);
                place = "any";
            }
            stream = std::move(made);
            places += std::string(places.empty() ? "" : ", ") + name + " " + place;
        }
        std::fprintf(stderr, "[luka-vulkan] draw tables: %s\n", places.c_str());
        std::fflush(stderr);
    }

    // Between two recordings: the frame about to start has not written anything yet.
    void Renderer::growTables() {
        growWanted = false;
        if (!smallTables) return;
        vkDeviceWaitIdle(contextValue->device->handle);
        createTables(true);
        poseTableLost();
        writeFrameSet();
    }

    static VkAccessFlags access(VkImageLayout layout) {
        switch (layout) {
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL: return VK_ACCESS_TRANSFER_WRITE_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL: return VK_ACCESS_TRANSFER_READ_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL: return VK_ACCESS_SHADER_READ_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL:
                return VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_GENERAL:
            case VK_IMAGE_LAYOUT_PRESENT_SRC_KHR: return VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            default: return 0;
        }
    }

    static VkPipelineStageFlags pipelineStage(VkImageLayout layout) {
        switch (layout) {
            case VK_IMAGE_LAYOUT_UNDEFINED: return VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL:
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL: return VK_PIPELINE_STAGE_TRANSFER_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL: return VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL:
                return VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            case VK_IMAGE_LAYOUT_GENERAL:
            case VK_IMAGE_LAYOUT_PRESENT_SRC_KHR: return VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            default: return VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        }
    }

    void Renderer::imageBarrier(VkCommandBuffer commands, VkImage image, VkImageAspectFlags aspect, u32 levels,
                                VkImageLayout oldLayout,
                                VkImageLayout newLayout) {
        VkImageMemoryBarrier barrier{.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        barrier.srcAccessMask = access(oldLayout);
        barrier.dstAccessMask = access(newLayout);
        barrier.oldLayout = oldLayout;
        barrier.newLayout = newLayout;
        barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.image = image;
        barrier.subresourceRange = {
            .aspectMask = aspect, .baseMipLevel = 0, .levelCount = levels, .baseArrayLayer = 0, .layerCount = VK_REMAINING_ARRAY_LAYERS
        };
        vkCmdPipelineBarrier(commands, pipelineStage(oldLayout), pipelineStage(newLayout), 0, 0, nullptr, 0, nullptr, 1,
                             &barrier);
    }

    // luka: before a copy that replaces a whole picture, so what it held does not matter (old layout UNDEFINED). The
    // change of layout still has to wait: for the window's image until the screen has given it back, which the submission
    // waits for at the colour output and copy stages (Swapchain::sync), so a barrier that starts at the top of the pipe
    // could run before that; for the game's own picture until earlier draws, copies and reads of it are done.
    void Renderer::replaceBarrier(VkCommandBuffer commands, VkImage image) {
        VkImageMemoryBarrier barrier{.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        barrier.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.image = image;
        barrier.subresourceRange = {
            .aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .baseMipLevel = 0, .levelCount = 1, .baseArrayLayer = 0, .layerCount = 1
        };
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT |
                                       VK_PIPELINE_STAGE_TRANSFER_BIT,
                             VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0, nullptr, 1, &barrier);
    }

    static i32 colorMaterialMode(i32 mode) {
        switch (mode) {
            case gl::AMBIENT: return 1;
            case gl::DIFFUSE: return 2;
            case gl::EMISSION: return 3;
            case gl::SPECULAR: return 4;
            default: return 0;
        }
    }

    void Renderer::writeEnvironment(EnvironmentBlock *block, bool flipY) {
        float matrix[16];
        std::memcpy(matrix, state.projection.top(), 64);
        for (int column = 0; column < 4; column++) {
            float *c = matrix + column * 4;
            if (flipY) c[1] = -c[1];
            c[2] = 0.5f * (c[2] + c[3]);
        }
        std::memcpy(block->projection, matrix, 64);
        std::memcpy(block->textureMatrix0, state.texture(0).top(), 64);
        std::memcpy(block->textureMatrix1, state.texture(1).top(), 64);
        for (int light = 0; light < 2; light++) {
            std::memcpy(block->lightPosition[light], state.lightPositions + light * 4, 16);
            std::memcpy(block->lightDiffuse[light], state.lightDiffuse + light * 4, 16);
        }
        float ambient[4];
        std::memcpy(ambient, state.lightModelAmbientValue, 16);
        for (int light = 0; light < 8; light++) {
            if (!state.lights[light]) continue;
            for (int i = 0; i < 3; i++) ambient[i] += state.lightAmbient[light * 4 + i];
        }
        std::memcpy(block->sceneAmbient, ambient, 16);
        constexpr float materialAmbient[4] = {0.2f, 0.2f, 0.2f, 1.0f};
        constexpr float materialDiffuse[4] = {0.8f, 0.8f, 0.8f, 1.0f};
        constexpr float materialEmission[4] = {0.0f, 0.0f, 0.0f, 1.0f};
        std::memcpy(block->materialAmbient, materialAmbient, 16);
        std::memcpy(block->materialDiffuse, materialDiffuse, 16);
        std::memcpy(block->materialEmission, materialEmission, 16);
        std::memcpy(block->fogColor, state.fogColorValue, 16);
        float range = state.fogEndValue - state.fogStartValue;
        block->fogParams[0] = state.fogStartValue;
        block->fogParams[1] = state.fogEndValue;
        block->fogParams[2] = state.fogDensityValue;
        block->fogParams[3] = range != 0.0f ? 1.0f / range : 0.0f;
        std::memcpy(block->overlayColor, state.overlayColor, 16);
        i32 modes = 0;
        for (int coordinate = 0; coordinate < 4; coordinate++) {
            bool eye = state.texGenModes[coordinate] == gl::EYE_LINEAR;
            std::memcpy(block->texGenPlanes[coordinate], (eye ? state.eyePlanes : state.objectPlanes) + coordinate * 4,
                        16);
            if (eye) modes |= 1 << (coordinate * 2);
        }
        i32 flags = 0;
        if (state.lighting) flags |= ff::LIGHTING;
        for (int light = 0; light < 2; light++) if (state.lights[light]) flags |= ff::LIGHT0 << light;
        if (state.colorMaterialEnabled) flags |= ff::COLOR_MATERIAL;
        flags |= colorMaterialMode(state.colorMaterialMode) << ff::COLOR_MATERIAL_SHIFT;
        if (state.fogEnabled && !(externalPass && irisFogDisabled)) flags |= ff::FOG;
        if (state.fogRadialValue) flags |= ff::FOG_RADIAL;
        if (state.alphaTest) flags |= ff::ALPHA_TEST;
        if (state.overlayEnabled) flags |= ff::OVERLAY;
        if (state.normalizeEnabled) flags |= ff::NORMALIZE;
        for (int coordinate = 0; coordinate < 4; coordinate++)
            if (state.texGenEnabled[coordinate])
                flags |= ff::TEXGEN_S << coordinate;
        i32 fogMode = state.fogModeValue == gl::LINEAR ? 0 : (state.fogModeValue == gl::EXP ? 1 : 2);
        block->flags[0] = flags;
        block->flags[1] = state.alphaFunctionValue - gl::NEVER;
        block->flags[2] = fogMode;
        block->flags[3] = modes;
        block->alphaReference[0] = state.alphaReference;
        // luka: the spare components carry the uniforms of a mod's built-in program
        block->alphaReference[1] = state.programValues[0];
        block->alphaReference[2] = state.programValues[1];
        block->alphaReference[3] = state.programValues[2];
    }

    // luka: what a mod's GLSL program reads behind its environment block, in 16-byte slots (CustomProgram.java):
    // 0-3 the projection as OpenGL has it, 4 (flip y, target height, 0, 0), then the program's uniforms.
    static constexpr u32 PROGRAM_HEADER_WORDS = 20;

    u32 Renderer::programBlocks() const {
        if (state.customProgramValue == 0) return 0;
        u64 bytes = (PROGRAM_HEADER_WORDS + state.programWords.size()) * 4;
        return static_cast<u32>((bytes + sizeof(EnvironmentBlock) - 1) / sizeof(EnvironmentBlock));
    }

    void Renderer::writeProgramData(EnvironmentBlock *block, bool flipY) {
        if (state.customProgramValue == 0) return;
        auto *words = reinterpret_cast<u32 *>(block + 1);
        std::memcpy(words, state.projection.top(), 64);
        float header[4] = {flipY ? 1.0f : 0.0f, static_cast<float>(target->height()), 0.0f, 0.0f};
        std::memcpy(words + 16, header, 16);
        if (!state.programWords.empty()) {
            std::memcpy(words + PROGRAM_HEADER_WORDS, state.programWords.data(), state.programWords.size() * 4);
        }
    }

    void Renderer::writeRecord(DrawRecord *drawRecord, u32 flags, i32 texture0, i32 texture1) {
        const float *modelView = state.modelView.top();
        std::memcpy(drawRecord->modelView, modelView, 64);
        if (state.lighting || externalPass) {
            mat4::normalMatrix(modelView, state.rescaleNormal, &drawRecord->normalMatrix[0][0]);
        }
        std::memcpy(drawRecord->color, state.colorValue, 16);
        drawRecord->normal[0] = state.normalValue[0];
        drawRecord->normal[1] = state.normalValue[1];
        drawRecord->normal[2] = state.normalValue[2];
        drawRecord->normal[3] = 0.0f;
        std::memcpy(drawRecord->texCoord0, state.texCoords, 16);
        std::memcpy(drawRecord->texCoord1, state.texCoords + 4, 16);
        if (externalPass && !(state.textureEnabled(1) && state.boundTexture(1))) {
            drawRecord->texCoord1[0] = 240.0f;
            drawRecord->texCoord1[1] = 240.0f;
            drawRecord->texCoord1[2] = 0.0f;
            drawRecord->texCoord1[3] = 1.0f;
        }
        drawRecord->textures[0] = texture0;
        drawRecord->textures[1] = texture1;
        drawRecord->textures[2] = static_cast<i32>(flags);
        drawRecord->textures[3] = currentEnvironment;
        drawRecord->ids[0] = state.drawIdValues[0];
        drawRecord->ids[1] = state.drawIdValues[1];
        drawRecord->ids[2] = state.drawIdValues[2];
        drawRecord->ids[3] = recordStage;
        drawRecord->pbr[0] = 0;
        drawRecord->pbr[1] = 0;
        drawRecord->pbr[2] = 0;
        drawRecord->pbr[3] = 0;
        if (state.customProgramValue != 0 && !externalPass && contextValue->textures->bindless()) {
            // luka: a mod's GLSL program reads units 2 to 5 from here (units 0 and 1 are in textures)
            for (int unit = 2; unit < 6; unit++) drawRecord->pbr[unit - 2] = static_cast<i32>(textureHandles[unit]);
        }
        drawRecord->blend[0] = recordBlend[0];
        drawRecord->blend[1] = recordBlend[1];
        drawRecord->blend[2] = recordBlend[2];
        drawRecord->blend[3] = recordBlend[3];
        if (externalPass && contextValue->textures->bindless()) {
            Texture *albedo = state.textureEnabled(0) ? state.boundTexture(0) : nullptr;
            drawRecord->pbr[0] = companionHandle(albedo ? albedo->normals : nullptr, defaultNormals);
            drawRecord->pbr[1] = companionHandle(albedo ? albedo->specular : nullptr, defaultSpecular);
            drawRecord->pbr[2] = albedo ? static_cast<i32>(albedo->width()) : 0;
            drawRecord->pbr[3] = albedo ? static_cast<i32>(albedo->height()) : 0;
        }
    }

    i32 Renderer::companionHandle(Texture *companion, Texture *fallbackCompanion) {
        Texture *chosen = companion && companion->complete() ? companion : fallbackCompanion;
        if (!chosen || !chosen->complete()) chosen = fallback.get();
        chosen->usedSerial = serial;
        return static_cast<i32>(chosen->handle());
    }
} // namespace at
