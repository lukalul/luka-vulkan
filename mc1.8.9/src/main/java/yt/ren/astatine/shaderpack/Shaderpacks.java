package yt.ren.astatine.shaderpack;

/**
 * Shader packs are not supported (luka removed them). Every check answers as with no shader pack loaded, so the
 * renderer takes its normal path everywhere.
 */
public final class Shaderpacks {
	private Shaderpacks() {
	}

	public static void load() {
	}

	public static void onDimensionChanged() {
	}

	public static long terrainBlockIds() {
		return 0L;
	}

	public static boolean skipAllRendering() {
		return false;
	}

	public static boolean frustumCulling() {
		return true;
	}

	public static boolean occlusionCulling() {
		return true;
	}

	public static float ambientOcclusionLevel() {
		return 1.0f;
	}

	public static boolean directionalShading() {
		return true;
	}

	public static boolean separateAo() {
		return false;
	}

	public static boolean isInitialized() {
		return false;
	}

	public static boolean isActive() {
		return false;
	}

	public static boolean isWorldActive() {
		return false;
	}

	public static void fogMode(int mode) {
	}

	public static void fogDensity(float density) {
	}

	public static void beginFrame() {
	}

	public static void beginTranslucent() {
	}

	public static void endWorld() {
	}
}
