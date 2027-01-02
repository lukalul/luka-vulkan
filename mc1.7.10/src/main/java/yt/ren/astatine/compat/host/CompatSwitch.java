package yt.ren.astatine.compat.host;

/** Switch for the overlay compatibility host: on Windows only, when ASTATINE_COMPAT=1 or -Dastatine.compat=true. */
public final class CompatSwitch {
	private static final boolean ENABLED = compute();

	private CompatSwitch() {
	}

	private static boolean compute() {
		if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return false;
		if ("1".equals(System.getenv("ASTATINE_COMPAT"))) return true;
		return Boolean.getBoolean("astatine.compat");
	}

	public static boolean enabled() {
		return ENABLED;
	}
}
