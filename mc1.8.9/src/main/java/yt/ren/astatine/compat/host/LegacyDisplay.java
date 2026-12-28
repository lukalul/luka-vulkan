package yt.ren.astatine.compat.host;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

import org.lwjgl.opengl.DisplayMode;
import org.lwjgl.opengl.Drawable;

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
	private static Class<?> displayClass;
	private static Method getWidthMethod;
	private static Method getHeightMethod;
	private static Method isActiveMethod;
	private static Method updateMethod;
	private static int tick;

	private LegacyDisplay() {
	}

	private static void resolve() {
		if (looked) return;
		looked = true;
		try {
			displayClass = Class.forName("org.lwjgl.opengl.Display", false, LegacyDisplay.class.getClassLoader());
			getWidthMethod = displayClass.getMethod("getWidth");
			getHeightMethod = displayClass.getMethod("getHeight");
			isActiveMethod = displayClass.getMethod("isActive");
			updateMethod = displayClass.getMethod("update");
		} catch (Throwable ignored) {
		}
	}

	private static Object call(String name, Class<?>[] types, Object... args) {
		resolve();
		if (displayClass == null) return null;
		try {
			Method method = displayClass.getMethod(name, types);
			return method.invoke(null, args);
		} catch (Throwable ignored) {
			return null;
		}
	}

	public static void sync() {
		resolve();
		try {
			if (getWidthMethod != null) width = ((Number) getWidthMethod.invoke(null)).intValue();
			if (getHeightMethod != null) height = ((Number) getHeightMethod.invoke(null)).intValue();
			framebufferWidth = width;
			framebufferHeight = height;
		} catch (Throwable ignored) {
		}
	}

	public static int getWidth() {
		resolve();
		try {
			if (getWidthMethod != null) {
				width = ((Number) getWidthMethod.invoke(null)).intValue();
				return width;
			}
		} catch (Throwable ignored) {
		}
		return width;
	}

	public static int getHeight() {
		resolve();
		try {
			if (getHeightMethod != null) {
				height = ((Number) getHeightMethod.invoke(null)).intValue();
				return height;
			}
		} catch (Throwable ignored) {
		}
		return height;
	}

	public static int getX() {
		Object value = call("getX", new Class<?>[0]);
		return value instanceof Number ? ((Number) value).intValue() : 0;
	}

	public static int getY() {
		Object value = call("getY", new Class<?>[0]);
		return value instanceof Number ? ((Number) value).intValue() : 0;
	}

	public static void setLocation(int x, int y) {
		call("setLocation", new Class<?>[]{int.class, int.class}, x, y);
	}

	public static String getTitle() {
		Object value = call("getTitle", new Class<?>[0]);
		return value instanceof String ? (String) value : "Minecraft";
	}

	public static void setTitle(String title) {
		call("setTitle", new Class<?>[]{String.class}, title);
	}

	public static DisplayMode getDisplayMode() {
		sync();
		Object value = call("getDisplayMode", new Class<?>[0]);
		if (value instanceof DisplayMode) return (DisplayMode) value;
		return new DisplayMode(Math.max(width, 1), Math.max(height, 1));
	}

	public static void setDisplayMode(DisplayMode mode) {
		call("setDisplayMode", new Class<?>[]{DisplayMode.class}, mode);
	}

	public static DisplayMode getDesktopDisplayMode() {
		Object value = call("getDesktopDisplayMode", new Class<?>[0]);
		if (value instanceof DisplayMode) return (DisplayMode) value;
		return getDisplayMode();
	}

	public static DisplayMode[] getAvailableDisplayModes() {
		Object value = call("getAvailableDisplayModes", new Class<?>[0]);
		if (value instanceof DisplayMode[]) return (DisplayMode[]) value;
		return new DisplayMode[]{getDisplayMode()};
	}

	public static int setIcon(ByteBuffer[] icons) {
		Object value = call("setIcon", new Class<?>[]{ByteBuffer[].class}, (Object) icons);
		return value instanceof Number ? ((Number) value).intValue() : 0;
	}

	public static boolean isFullscreen() {
		Object value = call("isFullscreen", new Class<?>[0]);
		return value instanceof Boolean && ((Boolean) value).booleanValue();
	}

	public static void setFullscreen(boolean fullscreen) {
		call("setFullscreen", new Class<?>[]{boolean.class}, fullscreen);
	}

	public static boolean isCreated() {
		Object value = call("isCreated", new Class<?>[0]);
		return !(value instanceof Boolean) || ((Boolean) value).booleanValue();
	}

	public static boolean isCurrent() {
		Object value = call("isCurrent", new Class<?>[0]);
		return !(value instanceof Boolean) || ((Boolean) value).booleanValue();
	}

	public static boolean isResizable() {
		return true;
	}

	public static void setResizable(boolean resizable) {
		call("setResizable", new Class<?>[]{boolean.class}, resizable);
	}

	public static boolean isVisible() {
		Object value = call("isVisible", new Class<?>[0]);
		return !(value instanceof Boolean) || ((Boolean) value).booleanValue();
	}

	public static boolean isCloseRequested() {
		Object value = call("isCloseRequested", new Class<?>[0]);
		return value instanceof Boolean && ((Boolean) value).booleanValue();
	}

	public static boolean wasResized() {
		Object value = call("wasResized", new Class<?>[0]);
		return value instanceof Boolean && ((Boolean) value).booleanValue();
	}

	public static void setVSyncEnabled(boolean enabled) {
		call("setVSyncEnabled", new Class<?>[]{boolean.class}, enabled);
	}

	public static void setDisplayConfiguration(float gamma, float brightness, float contrast) {
		call("setDisplayConfiguration", new Class<?>[]{float.class, float.class, float.class}, gamma, brightness, contrast);
	}

	public static void processMessages() {
		call("processMessages", new Class<?>[0]);
	}

	public static void makeCurrent() {
	}

	public static Drawable getDrawable() {
		Object value = call("getDrawable", new Class<?>[0]);
		return value instanceof Drawable ? (Drawable) value : null;
	}

	public static void swapBuffers() {
		call("swapBuffers", new Class<?>[0]);
	}

	public static void update() {
		resolve();
		sync();
		try {
			if (updateMethod != null) updateMethod.invoke(null);
		} catch (Throwable ignored) {
		}
	}

	public static void sync(int fps) {
		call("sync", new Class<?>[]{int.class}, fps);
	}

	public static boolean isActive() {
		resolve();
		try {
			if (isActiveMethod != null) return ((Boolean) isActiveMethod.invoke(null)).booleanValue();
		} catch (Throwable ignored) {
		}
		return true;
	}

	public static void tickSync() {
		if ((++tick & 3) == 0) sync();
	}
}
