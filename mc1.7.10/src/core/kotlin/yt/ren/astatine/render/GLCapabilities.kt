package yt.ren.astatine.render

import org.lwjgl.opengl.ContextCapabilities
import org.lwjgl.opengl.GL11.*
import yt.ren.astatine.Native
import yt.ren.astatine.compat.host.CompatSwitch
import yt.ren.astatine.memory.Memory

object GLCapabilities {
    private val SUPPORTED = listOf(
        "OpenGL11", "OpenGL12", "OpenGL13", "OpenGL14", "OpenGL15", "OpenGL20", "OpenGL21", "OpenGL30",
        "GL_ARB_multitexture", "GL_ARB_texture_env_combine", "GL_EXT_blend_func_separate",
        "GL_ARB_framebuffer_object", "GL_ARB_vertex_buffer_object", "GL_NV_fog_distance",
    )

    private val glContextThreadLocal: ThreadLocal<ContextCapabilities>? by lazy {
        runCatching {
            val field = Class.forName("org.lwjgl.opengl.GLContext").getDeclaredField("current_capabilities")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            field.get(null) as ThreadLocal<ContextCapabilities>
        }.getOrNull()
    }

    /** Mods that call lwjgl2 GLContext.getCapabilities() themselves (not through vanilla classes) get the same capabilities as the game. */
    @JvmStatic
    fun installForThread() {
        if (!CompatSwitch.enabled()) return
        val tl = glContextThreadLocal ?: return
        if (tl.get() == null) tl.set(capabilities)
    }

    @JvmStatic
    val capabilities: ContextCapabilities by lazy {
        val capabilities = Memory.UNSAFE.allocateInstance(ContextCapabilities::class.java) as ContextCapabilities
        for (name in SUPPORTED) {
            runCatching { ContextCapabilities::class.java.getField(name).setBoolean(capabilities, true) }
        }
        capabilities
    }

    init {
        runCatching { installForThread() }
    }

    @JvmStatic
    fun string(name: Int): String {
        installForThread()
        return when (name) {
        GL_VENDOR -> when (Native.vendorId()) {
            0x10DE -> "NVIDIA Corporation"
            0x1002 -> "ATI Technologies Inc."
            0x8086 -> "Intel"
            else -> "Vulkan"
        }

        GL_RENDERER -> Native.deviceName()
        GL_VERSION -> if (CompatSwitch.enabled()) {
            // Mods parse this as "major.minor" (GLAD, GL version checks); keep the OpenGL prefix format.
            "4.6.0 (Astatine Vulkan)"
        } else {
            val version = Native.apiVersion()
            "Vulkan ${version ushr 22}.${(version ushr 12) and 0x3FF}.${version and 0xFFF} (Astatine)"
        }

        GL_EXTENSIONS -> if (CompatSwitch.enabled()) "GL_EXT_texture_filter_anisotropic" else ""

        else -> ""
        }
    }
}
