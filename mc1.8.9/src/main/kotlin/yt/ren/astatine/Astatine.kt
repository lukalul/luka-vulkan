package yt.ren.astatine

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint
import org.lwjgl.sdl.SDLHints.SDL_HINT_VIDEO_DRIVER
import pl.tomgirl.pylon.window.DisplaySdl
import yt.ren.astatine.window.Headless
import yt.ren.astatine.window.VulkanSurface

class Astatine : PreLaunchEntrypoint {
    override fun onPreLaunch() {
        // luka: no window at all for replay renders: SDL's offscreen driver never shows anything
        if (Headless.enabled) DisplaySdl.instance().setWindowHint(SDL_HINT_VIDEO_DRIVER, "offscreen")
        DisplaySdl.instance().setSurface(VulkanSurface())
    }
}
