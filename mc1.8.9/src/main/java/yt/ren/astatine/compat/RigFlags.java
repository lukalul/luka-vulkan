package yt.ren.astatine.compat;

import java.util.Locale;
import net.minecraft.client.Minecraft;
import yt.ren.astatine.Native;

/**
 * luka: every A/B switch of the renderer in one place, changeable while the
 * game runs, so the rig compares A, B, A, B in one game instead of starting a game per setting. Each starts from its
 * ASTATINE_* environment variable as before. The rig calls {@link #set} ("callstatic yt.ren.astatine.compat.RigFlags set
 * TEXT_CACHE=0"); names it does not know here go to the native table (core/flags.h: RASTER_CULL, RASTER_BUDGET_US, SPLIT,
 * DIRECT, NEAR_FIRST, PRESENT_EVERY). Switches that change what the chunks hold rebuild the terrain.
 */
public final class RigFlags {
	public static volatile boolean TEXT_CACHE = on("ASTATINE_TEXT_CACHE");
	public static volatile boolean TICK_LIGHT = on("ASTATINE_TICK_LIGHT");
	public static volatile boolean BIND_CACHE = on("ASTATINE_BIND_CACHE");
	/** Other players and mobs recorded once per tick (render/geometry/Poses). */
	public static volatile boolean POSES = bool(String.valueOf(System.getenv("ASTATINE_POSES")));
	public static volatile boolean FAST_PARTS = on("ASTATINE_FAST_PARTS");
	public static volatile boolean ITEM_MESHES = on("ASTATINE_ITEM_MESHES");
	/** Bars for far sign text: paused, only with ASTATINE_SIGN_LOD=on. */
	public static volatile boolean SIGN_LOD = "on".equalsIgnoreCase(System.getenv("ASTATINE_SIGN_LOD"));
	public static volatile float SIGN_LOD_PX = number("ASTATINE_SIGN_LOD_PX", 2.5f);
	public static volatile boolean BAKE_SIGN_TEXT = on("ASTATINE_BAKE_SIGN_TEXT");
	/** Worn heads and skulls: owner profile, textures and skin name kept per object (2026-12-03, SkullCacheMixin). */
	public static volatile boolean SKULL_CACHE = on("ASTATINE_SKULL_CACHE");
	/** Only switches baking off live: the entity textures are put in the atlas at its stitch, when this was on. */
	public static volatile boolean BAKE_BLOCK_ENTITIES = on("ASTATINE_BAKE_BLOCK_ENTITIES");
	/** Particles in sections the terrain culling hid are not drawn (2026-12-03, ParticleCull). */
	public static volatile boolean PARTICLE_CULL = on("ASTATINE_PARTICLE_CULL");
	/** Shader packs: glint, mob eye glow and sign text are not drawn into the shadow map; they cannot change a shadow (2026-12-09). */
	public static volatile boolean SHADOW_SKIP = on("ASTATINE_SHADOW_SKIP");

	/** Held and dropped items without half-transparent pixels are drawn without blending (ItemRendererMeshMixin). */
	public static volatile boolean SOLID_ITEMS = on("ASTATINE_SOLID_ITEMS");

	private RigFlags() {
	}

	private static boolean on(String name) {
		return !"off".equalsIgnoreCase(System.getenv(name));
	}

	private static float number(String name, float fallback) {
		try {
			String value = System.getenv(name);
			return value == null ? fallback : Float.parseFloat(value);
		} catch (NumberFormatException bad) {
			return fallback;
		}
	}

	private static boolean bool(String value) {
		String v = value.trim().toLowerCase(Locale.ROOT);
		return !(v.equals("0") || v.equals("off") || v.equals("false"));
	}

	/** "NAME=VALUE" (NAME with or without ASTATINE_); returns what is set now, or why not. */
	public static String set(String spec) {
		int at = spec.indexOf('=');
		if (at < 0) return "expected NAME=VALUE";
		String name = spec.substring(0, at).trim().toUpperCase(Locale.ROOT);
		if (name.startsWith("ASTATINE_")) name = name.substring(9);
		String value = spec.substring(at + 1);
		boolean rebuild = false;
		switch (name) {
			case "TEXT_CACHE": TEXT_CACHE = bool(value); break;
			case "TICK_LIGHT": TICK_LIGHT = bool(value); break;
			case "BIND_CACHE": BIND_CACHE = bool(value); break;
			case "POSES": POSES = bool(value); break;
			case "FAST_PARTS": FAST_PARTS = bool(value); break;
			case "ITEM_MESHES": ITEM_MESHES = bool(value); break;
			case "SOLID_ITEMS": SOLID_ITEMS = bool(value); break;
			case "SIGN_LOD": SIGN_LOD = bool(value); break;
			case "SHADOW_SKIP": SHADOW_SKIP = bool(value); break;
			case "GREEDY": System.setProperty("luka.greedyMeshing", String.valueOf(bool(value))); break; // TerrainRenderer.updateGreedy picks it up
			case "SIGN_LOD_PX": SIGN_LOD_PX = Float.parseFloat(value.trim()); break;
			case "SKULL_CACHE": SKULL_CACHE = bool(value); break;
			case "PARTICLE_CULL": PARTICLE_CULL = bool(value); break;
			case "BAKE_SIGN_TEXT": BAKE_SIGN_TEXT = bool(value); rebuild = true; break;
			case "BAKE_BLOCK_ENTITIES": BAKE_BLOCK_ENTITIES = bool(value); rebuild = true; break;
			default: {
				int number;
				String v = value.trim().toLowerCase(Locale.ROOT);
				if (v.equals("on") || v.equals("true")) number = 1;
				else if (v.equals("off") || v.equals("false")) number = 0;
				else if (v.equals("auto")) number = 2;
				else if (v.equals("buffer")) number = 0;
				else number = Integer.parseInt(v);
				if (!Native.setFlag(name, number)) return "no flag " + name;
				rebuild = name.equals("SOLID_FACES"); // read while a section is built
			}
		}
		if (rebuild) {
			Minecraft mc = Minecraft.getInstance();
			if (mc.worldRenderer != null) mc.worldRenderer.reload();
		}
		return list();
	}

	/** Every switch and its value now. */
	public static String list() {
		return "TEXT_CACHE=" + TEXT_CACHE + " TICK_LIGHT=" + TICK_LIGHT + " BIND_CACHE=" + BIND_CACHE + " FAST_PARTS=" + FAST_PARTS + " POSES=" + POSES
			+ " ITEM_MESHES=" + ITEM_MESHES + " SOLID_ITEMS=" + SOLID_ITEMS + " SIGN_LOD=" + SIGN_LOD + " SHADOW_SKIP=" + SHADOW_SKIP + " SIGN_LOD_PX=" + SIGN_LOD_PX + " BAKE_SIGN_TEXT=" + BAKE_SIGN_TEXT + " SKULL_CACHE=" + SKULL_CACHE
			+ " BAKE_BLOCK_ENTITIES=" + BAKE_BLOCK_ENTITIES + " " + Native.describeFlags();
	}
}
