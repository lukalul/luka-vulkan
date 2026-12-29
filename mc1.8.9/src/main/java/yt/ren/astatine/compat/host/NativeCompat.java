package yt.ren.astatine.compat.host;

/** Native side of the compat host (installed in libastatine): JNI lookup fallback, JVMTI class-file translation. */
public final class NativeCompat {
	private NativeCompat() {
	}

	/** Installs the JNI function-table fallback, the class loader wrapper and the JVMTI pre/post translation hooks. */
	public static native void install();


	// ---- called from native ----

	public static int variant() {
		return CompatMapping.variant;
	}

	public static String resolveClass(String name) {
		return CompatMapping.jniResolveClass(name);
	}

	/** DefineClass through the legacy wrapper must land in the real game class loader so game classes can see it. */
	public static Object unwrapLoader(Object loader) {
		if (loader instanceof LegacyClassLoader) return ((LegacyClassLoader) loader).delegate();
		return loader;
	}

	public static String[] resolveMember(Class<?> owner, String name, String desc, boolean method) {
		return CompatMapping.jniResolveMember(owner, name, desc, method);
	}

	public static byte[] toLegacy(String name, byte[] bytes, int variant) {
		return CompatRemap.toLegacy(name, bytes, variant);
	}

	public static byte[] toRuntime(String name, byte[] bytes, int variant) {
		return CompatRemap.toRuntime(name, bytes, variant);
	}

	/** Runtime-namespace bytecode fix-up handed to overlays that work on runtime class bytes (null = unchanged). */
	public static byte[] preFix(String name, byte[] bytes, int variant) {
		return CompatRemap.restoreOverlaySites(name, bytes);
	}
}
