package yt.ren.astatine.window

/**
 * luka: a game with no window at all (`-Dluka.headless=true`), for replay renders. SDL runs its "offscreen" video
 * driver, so pylon, the game and its mods still see a window of the usual size, but nothing is ever shown. The renderer
 * makes no Vulkan surface or swapchain and draws into offscreen images instead (native OffscreenPresenter).
 */
object Headless {
    @JvmField
    val enabled: Boolean = java.lang.Boolean.getBoolean("luka.headless")
}
