#pragma once

#include "core/common.h"
#include "core/vk.h"

#include <memory>
#include <string>
#include <vector>

namespace at {
    class GpuImage;
    class Texture;
}

namespace at::overlay {
    class GlLayer;

    // luka: keeps a small OpenGL context beside Vulkan while an overlay program is loaded and lays what it draws over
    // the game. Game thread only.
    class OverlayHost {
    public:
        static OverlayHost &get();

        // One frame: returns the ring index to draw, or -1 when there is nothing to show.
        int frame(void *window, u32 width, u32 height);

        // The renderer texture handle for a ring index, or 0.
        u64 texture(int index);

        // The texture the game's picture is to be copied into now (width x height of it), or 0 when nobody needs it.
        u64 backdrop(u32 width, u32 height);

        // Frees everything now.
        void close(const char *why);

        ~OverlayHost();

    private:
        OverlayHost();

        OverlayHost(const OverlayHost &) = delete;

        OverlayHost &operator=(const OverlayHost &) = delete;

        struct Slot {
            GpuImage *image = nullptr;
            VkSemaphore semaphore = VK_NULL_HANDLE;
            Texture *texture = nullptr;
            u64 lastUse = 0;
            bool used = false;
        };

        struct Backdrop {
            GpuImage *image = nullptr;
            Texture *texture = nullptr;
            u64 written = 0;
            u64 read = 0;
            u32 width = 0;
            u32 height = 0;
        };

        bool open(void *window, u32 width, u32 height);

        bool build(u32 width, u32 height);

        bool buildShared(u32 width, u32 height);

        bool buildCopy(u32 width, u32 height);

        bool resize(u32 width, u32 height);
        Texture *takeTexture();

        void releaseSlots();

        void releaseCopy();

        void fail(const std::string &why);

        int frameShared(u32 width, u32 height);

        int frameCopy(u32 width, u32 height);

        std::unique_ptr<GlLayer> layer;
        bool active = false;
        bool failed = false;
        bool copyWay = false;
        void *window = nullptr;
        u32 width = 0;
        u32 height = 0;
        u64 lastCheck = 0;
        u64 lastDraw = 0;
        int newest = -1;
        std::vector<Slot> slots;
        std::vector<Backdrop> backdrops;
        Texture *copyTexture = nullptr;
        std::vector<Texture *> spare; // let go, used again by the next build
        bool copyHasPicture = false;
        std::vector<u8> swapBuffer;
    };
} // namespace at::overlay
