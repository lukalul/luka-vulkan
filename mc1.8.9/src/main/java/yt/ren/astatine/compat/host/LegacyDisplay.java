package yt.ren.astatine.compat.host;

import java.lang.reflect.Method;

/**
 * LWJGL2-style Display exposed to overlay code: the runtime ships pylon's LWJGL3-backed Display without the
 * static fields (width/height) older overlay code reads directly. Forwards to the real Display and keeps the fields fresh.
 */
public final class LegacyDisplay {
	public static int width;
	public static int height;
	public static int framebufferWidth;
	public static int framebufferHeight;

	private static boolean looked;
	private static Method getWidth;
	private static Method getHeight;
	private static Method isActive;
	private static Method update;
	private static int tick;

	private LegacyDisplay() {
	}

	private static void resolve() {
		if (looked) return;
		looked = true;
		try {
			Class<?> display = Class.forName("org.lwjgl.opengl.Display", false, LegacyDisplay.class.getClassLoader());
			getWidth = display.getMethod("getWidth");
			getHeight = display.getMethod("getHeight");
			isActive = display.getMethod("isActive");
			update = display.getMethod("update");
		} catch (Throwable ignored) {
		}
	}

	public static void sync() {
		resolve();
		try {
			if (getWidth != null) width = ((Number) getWidth.invoke(null)).intValue();
			if (getHeight != null) height = ((Number) getHeight.invoke(null)).intValue();
			framebufferWidth = width;
			framebufferHeight = height;
		} catch (Throwable ignored) {
		}
	}

	public static void update() {
		resolve();
		sync();
		try {
			if (update != null) update.invoke(null);
		} catch (Throwable ignored) {
		}
	}

	public static boolean isActive() {
		resolve();
		try {
			if (isActive != null) return ((Boolean) isActive.invoke(null)).booleanValue();
		} catch (Throwable ignored) {
		}
		return true;
	}

	public static void tickSync() {
		if ((++tick & 3) == 0) sync();
	}
}
