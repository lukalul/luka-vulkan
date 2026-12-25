package yt.ren.astatine.compat;

import java.util.Arrays;
import net.minecraft.client.entity.particle.Particle;
import net.minecraft.client.render.FrustumData;
import yt.ren.astatine.memory.Memory;
import yt.ren.astatine.mixin.client.FrustumAccessor;
import yt.ren.astatine.terrain.TerrainRenderer;

/**
 * luka (2026-12-03, clean-room from luka's own behaviour notes): particles that cannot show are not drawn. Vanilla
 * 1.8.9/1.7.10 draws every particle, even the ones behind the camera, and looks up each one's light first. Two tests,
 * cheapest first: (1) a sphere of 1.5 blocks around the particle against this frame's view planes (the ones the game
 * computed for its world pass); (2) the chunk sections the terrain culling hid (behind hills, out of the cave search): the
 * visible section list is stamped into a grid once per particle pass, and a particle counts as visible when its own
 * section, or one within a block of it, is visible. Particles outside the world's 0..255 height pass (2). Off with
 * ASTATINE_PARTICLE_CULL=off or the rig flag PARTICLE_CULL=0.
 */
public final class ParticleCull {
	private static final double RADIUS = 1.5;
	public static long drawn, skipped, skippedView;
	/** Rig: time spent in the particle pass (layers 0-2) and how many passes, since the last reset. */
	public static long passNanos, passes;
	private static long passStart;

	private static int[] marks = new int[0];
	private static int stamp;
	private static int originX, originZ, span;
	private static boolean sectionsReady;
	/** The grid is stamped for the first particle that is in view: most frames have none. */
	private static boolean sectionsDue;
	/** Render distance in chunks this pass: past it no terrain is drawn, so nothing there can hide a particle. */
	private static int viewChunks;
	private static float[][] planes;
	private static boolean active;
	/** One-entry memo of the last section looked up (particles of one burst sit together). */
	private static int lastX = Integer.MIN_VALUE, lastY, lastZ;
	private static boolean lastVisible;

	private ParticleCull() {
	}

	/**
	 * luka (replays showed no particles): SubFrame's replay viewer and renders draw
	 * from their own camera, so this frame's view planes and visible sections do not match it. No culling while any
	 * SubFrame screen is open (the viewer, its menus and the render all run under one).
	 */
	private static boolean inReplay() {
		Object screen = net.minecraft.client.Minecraft.getInstance().screen;
		return screen != null && screen.getClass().getName().startsWith("dev.subframe.");
	}

	/** Start of a particle pass. */
	public static void begin() {
		passStart = System.nanoTime();
		active = false;
		sectionsReady = false;
		sectionsDue = false;
		planes = null;
		lastX = Integer.MIN_VALUE;
		if (!RigFlags.PARTICLE_CULL || inReplay()) return;
		FrustumData frustum = FrustumAccessor.astatine$current();
		if (frustum != null && frustum.frustum != null && frustum.frustum.length >= 6) planes = frustum.frustum;
		active = true;
		viewChunks = net.minecraft.client.Minecraft.getInstance().options.viewDistance;
		sectionsDue = true;
	}

	private static void markSections() {
		int count = TerrainRenderer.visibleCount();
		if (count <= 0) return;
		long address = TerrainRenderer.visibleAddress();
		int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
		for (int i = 0; i < count; i++) {
			long at = address + i * 12L;
			int x = Memory.INSTANCE.getInt(at), z = Memory.INSTANCE.getInt(at + 8);
			if (x < minX) minX = x;
			if (x > maxX) maxX = x;
			if (z < minZ) minZ = z;
			if (z > maxZ) maxZ = z;
		}
		int s = Math.max(maxX - minX, maxZ - minZ) + 1;
		if (s > 160) return; // far beyond any render distance: something is off, use the view test alone
		int size = s * s * 16;
		if (marks.length < size) marks = new int[size];
		if (++stamp == 0) {
			Arrays.fill(marks, 0);
			stamp = 1;
		}
		originX = minX;
		originZ = minZ;
		span = s;
		int[] m = marks;
		int st = stamp;
		for (int i = 0; i < count; i++) {
			long at = address + i * 12L;
			int x = Memory.INSTANCE.getInt(at) - minX, y = Memory.INSTANCE.getInt(at + 4), z = Memory.INSTANCE.getInt(at + 8) - minZ;
			if (y < 0 || y > 15) continue;
			m[(z * s + x) * 16 + y] = st;
		}
		sectionsReady = true;
	}

	/** End of a particle pass (rig timing). */
	public static void end() {
		passNanos += System.nanoTime() - passStart;
		passes++;
	}

	/** Whether a particle at this world position may show this frame. */
	public static boolean visible(double x, double y, double z) {
		if (!active) return true;
		float[][] p = planes;
		if (p != null) {
			double rx = x - Particle.cameraX, ry = y - Particle.cameraY, rz = z - Particle.cameraZ;
			for (int i = 0; i < 6; i++) {
				float[] plane = p[i];
				if (plane[0] * rx + plane[1] * ry + plane[2] * rz + plane[3] < -RADIUS) {
					skipped++;
					skippedView++;
					return false;
				}
			}
		}
		if (sectionsDue) {
			sectionsDue = false;
			markSections();
		}
		if (sectionsReady && !sectionVisible(x, y, z)) {
			skipped++;
			return false;
		}
		drawn++;
		return true;
	}

	private static boolean sectionVisible(double x, double y, double z) {
		int fx = (int) Math.floor(x), fy = (int) Math.floor(y), fz = (int) Math.floor(z);
		int sx = fx >> 4, sy = fy >> 4, sz = fz >> 4;
		// luka: at or past the render distance the particle is drawn as in vanilla (no terrain there to hide it; at a short render
		// distance the particles of entities behind the missing terrain stay visible)
		int cx = (int) Math.floor(Particle.cameraX) >> 4, cz = (int) Math.floor(Particle.cameraZ) >> 4;
		if (Math.abs(sx - cx) >= viewChunks || Math.abs(sz - cz) >= viewChunks) return true;
		if (sx == lastX && sy == lastY && sz == lastZ) {
			if (lastVisible) return true;
		} else {
			lastX = sx;
			lastY = sy;
			lastZ = sz;
			lastVisible = sy < 0 || sy > 15 || marked(sx, sy, sz);
			if (lastVisible) return true;
		}
		// its own section is hidden: a quad within a block of the next section may still reach into a visible one
		int x0 = (fx - 1) >> 4, x1 = (fx + 1) >> 4, y0 = (fy - 1) >> 4, y1 = (fy + 1) >> 4, z0 = (fz - 1) >> 4, z1 = (fz + 1) >> 4;
		for (int ax = x0; ax <= x1; ax++) {
			for (int ay = y0; ay <= y1; ay++) {
				for (int az = z0; az <= z1; az++) {
					if (ax == sx && ay == sy && az == sz) continue;
					if (ay < 0 || ay > 15 || marked(ax, ay, az)) return true;
				}
			}
		}
		return false;
	}

	private static boolean marked(int sx, int sy, int sz) {
		int x = sx - originX, z = sz - originZ, s = span;
		if (x < 0 || z < 0 || x >= s || z >= s) return false;
		return marks[(z * s + x) * 16 + sy] == stamp;
	}

	public static String stats() {
		return "particlesDrawn=" + drawn + " particlesSkipped=" + skipped + " skippedView=" + skippedView + " passUs=" + (passes == 0 ? 0 : passNanos / 1000.0 / passes) + " on=" + RigFlags.PARTICLE_CULL;
	}

	public static String reset() {
		drawn = skipped = skippedView = passNanos = passes = 0;
		return "reset";
	}
}
