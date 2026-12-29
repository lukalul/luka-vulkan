package yt.ren.astatine.compat.host;

import yt.ren.astatine.NativeLoader;

/** Entry point of the overlay compatibility host. Active whenever the Vulkan renderer is running. */
public final class CompatHost {
	private static boolean installed;
	private static boolean wrapped;

	private CompatHost() {
	}

	/** True once the host is installed (Windows only). */
	public static boolean isInstalled() {
		return installed;
	}

	/** Called at PreLaunch: loads the mapping, native bridge and JVMTI shim (inert until an overlay renderer registers). */
	public static synchronized void install() {
		if (installed) return;
		installed = true;
		try {
			CompatMapping.init(CompatHost.class.getClassLoader());
			System.out.println("[compat] mapping ready, ave -> " + CompatMapping.jniResolveClass("net/minecraft/client/Minecraft"));
			NativeLoader.load();
			try {
				NativeLoader.extract("opengl32.dll");
			} catch (Throwable ignored) {
			}
			System.out.println("[compat] native loaded");
			NativeCompat.install();
			System.out.println("[compat] host installed");
		} catch (Throwable error) {
			System.err.println("[compat] host install failed: " + error);
			error.printStackTrace();
		}
	}

	/** Called on the game thread once the game is running: expose the legacy-name class loader to overlay code. */
	public static synchronized void wrapGameThread() {
		if (wrapped) return;
		wrapped = true;
		try {
			Thread thread = Thread.currentThread();
			ClassLoader current = thread.getContextClassLoader();
			if (current != null && !(current instanceof LegacyClassLoader)) {
				thread.setContextClassLoader(new LegacyClassLoader(current));
			}
		} catch (Throwable error) {
			System.err.println("[compat] game thread wrap failed: " + error);
		}
	}
}
