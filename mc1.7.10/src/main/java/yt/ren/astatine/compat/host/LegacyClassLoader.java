package yt.ren.astatine.compat.host;

/** Class loader wrapper that resolves legacy (official/MCP) Minecraft class names to the runtime's intermediary classes. */
public final class LegacyClassLoader extends ClassLoader {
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
		String target = mapped != null ? mapped.replace('/', '.') : name;
		Class<?> type;
		try {
			type = delegate.loadClass(target);
		} catch (ClassNotFoundException error) {
			System.err.println("[compat] class load failed: " + name + " -> " + target);
			throw error;
		}
		if (resolve) resolveClass(type);
		return type;
	}
}
