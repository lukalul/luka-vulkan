package yt.ren.astatine.compat.host;

/** Class loader wrapper that resolves legacy (official/MCP) Minecraft class names to the runtime's intermediary classes. */
public final class LegacyClassLoader extends ClassLoader {
	private static int missLogs;
	private final ClassLoader delegate;

	public LegacyClassLoader(ClassLoader delegate) {
		super(delegate);
		this.delegate = delegate;
	}

	public ClassLoader delegate() {
		return delegate;
	}

	@Override
	public Class<?> loadClass(String name) throws ClassNotFoundException {
		return loadClass(name, false);
	}

	@Override
	protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
		String mapped = CompatMapping.jniResolveClass(name);
		if (mapped == null && name.equals("org.lwjgl.opengl.Display")) {
			return delegate.loadClass("yt.ren.astatine.compat.host.LegacyDisplay");
		}
		if (mapped == null && missLogs++ < 60 && (name.indexOf("minecraft") >= 0 || name.indexOf('.') < 0)) {
			System.err.println("[compat] class miss: " + name);
		}
		String target = mapped != null ? mapped.replace('/', '.') : name;
		Class<?> type;
		try {
			type = delegate.loadClass(target);
		} catch (ClassNotFoundException error) {
			if (missLogs < 60) {
				missLogs++;
				System.err.println("[compat] class load failed: " + name + " -> " + target);
			}
			throw error;
		}
		if (resolve) resolveClass(type);
		return type;
	}
}
