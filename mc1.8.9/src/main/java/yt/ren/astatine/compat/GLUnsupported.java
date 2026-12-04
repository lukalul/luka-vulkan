package yt.ren.astatine.compat;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * luka (2026-12-04): OpenGL calls this renderer does not do are dropped by {@link GLCompatPlugin}. Each one is named in
 * the log the first time it is called, with the first class outside LWJGL on the stack (the mod that made it), so a
 * player's log shows what a mod needed. At most 256 different calls are logged.
 */
public final class GLUnsupported {
	private static final Logger LOG = LogManager.getLogger("Astatine/GL");
	private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();

	private GLUnsupported() {
	}

	public static void hit(String call) {
		if (SEEN.size() >= 256 || !SEEN.add(call)) return;
		String caller = "?";
		for (StackTraceElement frame : new Throwable().getStackTrace()) {
			String name = frame.getClassName();
			if (name.startsWith("org.lwjgl.") || name.equals(GLUnsupported.class.getName())) continue;
			caller = name + "." + frame.getMethodName();
			break;
		}
		LOG.info("[GL] not done on the Vulkan renderer, ignored: {} (first called from {})", call, caller);
	}
}
