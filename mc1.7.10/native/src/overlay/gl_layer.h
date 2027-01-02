#pragma once

#include "core/common.h"

#include <memory>
#include <string>
#include <vector>

namespace at::overlay {
    // One picture made by Vulkan that OpenGL draws into. Both are NT handles; GlLayer::build takes them over and closes them,
    // also when it fails.
    struct SharedImage {
        void *memory = nullptr;
        u64 memorySize = 0;
        void *semaphore = nullptr;
    };

    /*
     * A small real OpenGL context beside Vulkan, for programs that draw over the game from a hook on wglSwapBuffers.
     * Windows only; on other systems programLoaded() is false and open() gives nothing. Every call except programLoaded()
     * must come from the thread that called open(). Nothing here throws; a failing call returns false and says why.
     */
    class GlLayer {
    public:
        // Is such a program in this process? Cheap enough for once a second.
        static bool programLoaded();

        // gameWindow: the HWND whose DC the program is given. Makes the context and leaves it current.
        static std::unique_ptr<GlLayer> open(void *gameWindow, std::string &why);

        virtual ~GlLayer() = default;

        // Frees the layer. While the program is still loaded its hooks and OpenGL objects live in our context, and taking that
        // away crashes it: then only the input hook and our own pictures go, and the context stays until the process ends.
        static void leave(std::unique_ptr<GlLayer> layer);

        virtual const char *gpuName() const = 0;

        // The OpenGL driver can import Vulkan pictures and runs on the GPU with this LUID.
        virtual bool canShare(const u8 (&luid)[8]) const = 0;

        // Sets the size. With images: draw(i) resolves into images[i] (RGBA8, one level, optimal tiling, dedicated memory).
        // Without: the copy way, drawCopy() and finished(). Called again on a resize; drops what was built before.
        // backdrops: pictures Vulkan copies the game into (no semaphore), for programs that blur what is behind their menu.
        virtual bool build(u32 width, u32 height, const std::vector<SharedImage> &images,
                           const std::vector<SharedImage> &backdrops, std::string &why) = 0;

        // Lets the program draw once and resolves into image `index`, then signals its semaphore and flushes.
        // False: nothing was signalled.
        // backdrop: index of a finished picture of the game to draw over, or -1; backdropWidth x backdropHeight of it is used.
        virtual bool draw(u32 index, int backdrop, u32 backdropWidth, u32 backdropHeight, std::string &why) = 0;

        // The program's last pictures covered the whole window, as a menu with a blurred background does.
        virtual bool covering() const = 0;

        // The copy way: lets the program draw once and starts reading the picture back. Never waits for the GPU.
        virtual bool drawCopy(std::string &why) = 0;

        // The newest picture that has arrived since the last call, width * height * 4 bytes RGBA, bottom row first; null when
        // there is none. Valid until the next call on this object.
        virtual const u8 *finished() = 0;

        // For tests: called in place of wglSwapBuffers when set. Gets the DC the program would get.
        static void (*swapForTest)(void *dc);
    };
} // namespace at::overlay
