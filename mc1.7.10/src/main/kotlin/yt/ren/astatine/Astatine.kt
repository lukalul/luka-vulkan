package yt.ren.astatine

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.frontend.FrontendGpuDevice
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint
import org.lwjgl.sdl.SDLHints.SDL_HINT_VIDEO_DRIVER
import pl.tomgirl.pylon.window.DisplaySdl
import yt.ren.astatine.backend.AstatineDevice
import yt.ren.astatine.window.Headless
import yt.ren.astatine.window.VulkanSurface

class Astatine : PreLaunchEntrypoint {
    override fun onPreLaunch() {
        // compat host: legacy-name bridge for overlay modules on Windows (inert until an overlay registers)
        if (System.getProperty("os.name", "").lowercase().contains("win")) {
            yt.ren.astatine.compat.host.CompatHost.install()
        }
        // shader packs (Iris) reach the renderer through this device; it is only created when Iris starts
        RenderSystem.setDeviceFactory { FrontendGpuDevice(AstatineDevice.get()) }

        // luka: no window at all for replay renders: SDL's offscreen driver never shows anything
        if (Headless.enabled) DisplaySdl.instance().setWindowHint(SDL_HINT_VIDEO_DRIVER, "offscreen")
        DisplaySdl.instance().setSurface(VulkanSurface())
        // luka: the client's Render Scale card hands the scale to the renderer (render/RenderScale)
        System.setProperty(yt.ren.astatine.render.RenderScale.SUPPORTED, "true")
        // luka: hcfopt's particle view culling (plain OpenGL) stands aside while this renderer culls particles by section
        if (!"off".equals(System.getenv("ASTATINE_PARTICLE_CULL"), ignoreCase = true)) System.setProperty("luka.particleSectionCull", "true")
    }
}
