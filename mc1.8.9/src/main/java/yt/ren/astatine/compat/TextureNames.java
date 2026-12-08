package yt.ren.astatine.compat;

import java.util.HashMap;
import java.util.Map;

/** Maps OpenGL-style int texture names to the renderer's texture objects, for mods that bind textures by name. */
public final class TextureNames {
	private static final Map<Integer, Long> NAMES = new HashMap<>();
	private static int current;
	private static int nextName = 1 << 24; // above the names vanilla's texture code hands out

	private TextureNames() {
	}

	public static void put(int name, long texture) {
		Long old = NAMES.put(name, texture);
		// a texture object took over a name that had a texture made on its first bind: that one is dropped
		if (MADE_ON_BIND.remove(name) && old != null && old != texture) yt.ren.astatine.Native.textureDetach(old);
	}

	/**
	 * luka (2026-12-04, the Loam overlay's menu text drew as white boxes): only names that a texture object owns
	 * (AbstractTexture.getGlId) or that GLCompat.glGenTextures made had a renderer texture. A name a mod took from
	 * TextureUtil.glGenTextures / GlStateManager.generateTexture and filled with TextureUtil.uploadTextureImageAllocate
	 * had none, so the upload went nowhere and every draw sampled the white fallback. Such a name gets its own texture
	 * when it is first bound, as OpenGL creates one on first bind.
	 */
	public static void ensure(int name) {
		if (name > 0 && !NAMES.containsKey(name)) {
			NAMES.put(name, yt.ren.astatine.Native.textureCreate());
			MADE_ON_BIND.add(name);
		}
	}

	/** glDeleteTextures / GlStateManager.deleteTexture: a texture made on bind is freed (the next bind makes a new one). */
	public static void deleted(int name) {
		if (!MADE_ON_BIND.remove(name)) return;
		Long texture = NAMES.remove(name);
		if (texture != null) yt.ren.astatine.Native.textureDetach(texture);
	}

	public static boolean madeOnBind(int name) {
		return MADE_ON_BIND.contains(name);
	}

	private static final java.util.Set<Integer> MADE_ON_BIND = new java.util.HashSet<>();

	public static int allocate() {
		return nextName++;
	}

	public static boolean has(int name) {
		return NAMES.containsKey(name);
	}

	public static void remove(int name) {
		NAMES.remove(name);
	}

	public static long handle(int name) {
		current = name;
		Long texture = NAMES.get(name);
		return texture == null ? 0L : texture;
	}

	/** luka: like {@link #handle} but leaves {@link #current} alone. */
	public static long peek(int name) {
		Long texture = NAMES.get(name);
		return texture == null ? 0L : texture;
	}

	public static int current() {
		return current;
	}
}
