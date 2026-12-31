package yt.ren.astatine.compat;

import java.util.Locale;
import net.minecraft.client.Minecraft;
import yt.ren.astatine.Native;

/**
 * luka: every A/B switch of the renderer in one place, changeable while the
 * game runs, so the rig compares A, B, A, B in one game instead of starting a game per setting. Each starts from its
 * ASTATINE_* environment variable as before. The rig calls {@link #set} ("callstatic yt.ren.astatine.compat.RigFlags set
 * TEXT_CACHE=0"); names it does not know here go to the native table (core/flags.h: RASTER_CULL, RASTER_BUDGET_US, SPLIT,
 * DIRECT, NEAR_FIRST, PRESENT_EVERY). Switches that change what the chunks hold rebuild the terrain. 1.7.10 copy: its own
 * switches (BAKE_SIGNS, BAKE_SKULLS; no item-mesh or model-part switch here).
 */
public final class RigFlags {
	public static volatile boolean TEXT_CACHE = on("ASTATINE_TEXT_CACHE");
	public static volatile boolean TICK_LIGHT = on("ASTATINE_TICK_LIGHT");
	public static volatile boolean BIND_CACHE = on("ASTATINE_BIND_CACHE");
	/** Bars for far sign text: paused, only with ASTATINE_SIGN_LOD=on. */
	public static volatile boolean SIGN_LOD = "on".equalsIgnoreCase(System.getenv("ASTATINE_SIGN_LOD"));
	public static volatile float SIGN_LOD_PX = number("ASTATINE_SIGN_LOD_PX", 2.5f);
	/** Signs (SignBake) and skulls (SkullBake) in the chunk: only switched off live (their textures join the atlas at its stitch). */
	public static volatile boolean BAKE_SIGNS = on("ASTATINE_BAKE_SIGNS");
	public static volatile boolean BAKE_SKULLS = true;
	/** Worn heads and skulls: owner profile, textures and skin name kept per object (2026-12-03, SkullCacheMixin). */
	public static volatile boolean SKULL_CACHE = !"off".equalsIgnoreCase(System.getenv("ASTATINE_SKULL_CACHE"));
	/** Particles in sections the terrain culling hid are not drawn (2026-12-03, ParticleCull). */
	public static volatile boolean PARTICLE_CULL = !"off".equalsIgnoreCase(System.getenv("ASTATINE_PARTICLE_CULL"));

	/** Draws of a display list are joined into one mesh (GLCompat.captureDraw); lists already made keep what they have. */
	public static volatile boolean JOIN_LISTS = on("ASTATINE_JOIN_LISTS");

	/** Glint, mob eyes and sign text are left out of a shader pack's shadow map (Shaderpacks.skipInShadow). */
	public static volatile boolean SHADOW_SKIP = on("ASTATINE_SHADOW_SKIP");

	/** Other players and mobs recorded once per tick (render/geometry/Poses). */
	public static volatile boolean POSES = bool(String.valueOf(System.getenv("ASTATINE_POSES")));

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
			case "SIGN_LOD": SIGN_LOD = bool(value); break;
			case "SIGN_LOD_PX": SIGN_LOD_PX = Float.parseFloat(value.trim()); break;
			case "BAKE_SIGNS": BAKE_SIGNS = bool(value); rebuild = true; break;
			case "BAKE_SKULLS": BAKE_SKULLS = bool(value); rebuild = true; break;
			case "PARTICLE_CULL": PARTICLE_CULL = bool(value); break;
			case "JOIN_LISTS": JOIN_LISTS = bool(value); break;
			case "SKULL_CACHE": SKULL_CACHE = bool(value); break;
			case "SHADOW_SKIP": SHADOW_SKIP = bool(value); break;
			case "POSES": POSES = bool(value); break;
			default: {
				int number;
				String v = value.trim().toLowerCase(Locale.ROOT);
				if (v.equals("on") || v.equals("true")) number = 1;
				else if (v.equals("off") || v.equals("false")) number = 0;
				else if (v.equals("auto")) number = 2;
				else if (v.equals("buffer")) number = 0;
				else number = Integer.parseInt(v);
				if (!Native.setFlag(name, number)) return "no flag " + name;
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
		return "TEXT_CACHE=" + TEXT_CACHE + " TICK_LIGHT=" + TICK_LIGHT + " BIND_CACHE=" + BIND_CACHE + " SIGN_LOD=" + SIGN_LOD
			+ " SIGN_LOD_PX=" + SIGN_LOD_PX + " BAKE_SIGNS=" + BAKE_SIGNS + " BAKE_SKULLS=" + BAKE_SKULLS + " SKULL_CACHE=" + SKULL_CACHE + " JOIN_LISTS=" + JOIN_LISTS + " SHADOW_SKIP=" + SHADOW_SKIP + " " + Native.describeFlags();
	}
}
