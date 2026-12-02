package yt.ren.astatine.render.geometry;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import net.minecraft.client.resource.Identifier;
import yt.ren.astatine.Native;
import org.lwjgl.system.MemoryUtil;
import yt.ren.astatine.compat.GLCompat;
import yt.ren.astatine.render.GL;

/**
 * luka (2026-12-02, owner: name tags "flushing seems to take a lot of time", "sign rendering is taking up 6.7% of CPU
 * time"). 1.8.9 lays out and emits every glyph of every string again each frame: sign lines, name tags, the scoreboard,
 * the tab list, the HUD. (1.7.10 port of the 1.8.9 class: ints for positions, GL11 colours.) Text that stays the same is now kept as GPU meshes: the third time a string is drawn with the
 * same colour and shadow, its glyph quads are recorded per colour run (one run per colour code or font page) while it is
 * drawn as usual, and from then on the string is drawn by moving to its position and replaying the runs. Positions are
 * kept relative to the string's start, so the same mesh serves the string anywhere.
 * Never kept: obfuscated text (it changes every frame), underlined or struck-through text (those lines are drawn apart
 * from the glyphs), text drawn into a display list. Cleared on a resource reload or a unicode switch; an entry not drawn
 * for five seconds is dropped. ASTATINE_TEXT_CACHE=off draws everything as before, for comparisons. Game thread only.
 */
public final class TextMeshes {
	/** 2026-12-02: live, see RigFlags.TEXT_CACHE. */
	public static boolean enabled() {
		return yt.ren.astatine.compat.RigFlags.TEXT_CACHE;
	}

	/** Draws of the same string before it is recorded (text that changes every frame never gets that far). */
	private static final int RECORD_AT = 3;
	private static final long UNUSED_NANOS = 5_000_000_000L;
	private static final int MAX_ENTRIES = 4096;

	/** One colour run of a string: the colour set before it, the font page it uses and its glyphs (0 = no glyphs). */
	public static final class Run {
		public final float r, g, b, a;
		public final Identifier texture;
		public final long mesh;

		Run(float r, float g, float b, float a, Identifier texture, long mesh) {
			this.r = r;
			this.g = g;
			this.b = b;
			this.a = a;
			this.texture = texture;
			this.mesh = mesh;
		}
	}

	public static final class Entry {
		final String text;
		final int color;
		final boolean shadow;
		Entry next;
		int seen;
		long usedAt;
		boolean never;
		/** Null until recorded. */
		public Run[] runs;
		/** How far the string moves the pen (vanilla returns (int) (x + advance)). */
		public float advance;

		Entry(String text, int color, boolean shadow) {
			this.text = text;
			this.color = color;
			this.shadow = shadow;
		}

		void release() {
			if (runs != null) for (Run run : runs) if (run.mesh != 0) GL.releaseMesh(run.mesh);
			runs = null;
		}
	}

	private final HashMap<String, Entry> entries = new HashMap<>();
	private long sweptAt;

	/**
	 * The entry for this draw: recorded (draw it from {@link Entry#runs}), ready to record (runs null, seen reached), or
	 * null (draw as usual).
	 */
	public Entry lookup(String text, int color, boolean shadow) {
		long now = System.nanoTime();
		if (now - sweptAt > 1_000_000_000L || entries.size() > MAX_ENTRIES) sweep(now);
		Entry head = entries.get(text), e = head;
		while (e != null && (e.color != color || e.shadow != shadow)) e = e.next;
		if (e == null) {
			if (obfuscated(text)) return null;
			e = new Entry(text, color, shadow);
			e.next = head;
			entries.put(text, e);
		}
		e.usedAt = now;
		if (e.never) return null;
		if (e.runs != null) return e;
		return ++e.seen >= RECORD_AT ? e : null;
	}

	private static boolean obfuscated(String text) {
		for (int i = text.indexOf('§'); i >= 0 && i + 1 < text.length(); i = text.indexOf('§', i + 1)) {
			char c = Character.toLowerCase(text.charAt(i + 1));
			if (c == 'k' || c == 'n' || c == 'm') return true;
		}
		return false;
	}

	private void sweep(long now) {
		sweptAt = now;
		boolean crowded = entries.size() > MAX_ENTRIES;
		for (Iterator<Entry> it = entries.values().iterator(); it.hasNext(); ) {
			Entry head = it.next(), kept = null, last = null;
			for (Entry e = head; e != null; ) {
				Entry next = e.next;
				boolean drop = now - e.usedAt > UNUSED_NANOS || (crowded && e.runs == null);
				if (drop) {
					e.release();
				} else {
					e.next = null;
					if (kept == null) kept = e; else last.next = e;
					last = e;
				}
				e = next;
			}
			if (kept == null) it.remove();
			else if (kept != head) entries.put(kept.text, kept); // safe: same key, value replaced in place
		}
	}

	public void clear() {
		for (Entry head : entries.values()) for (Entry e = head; e != null; e = e.next) e.release();
		entries.clear();
	}

	// ---- recording, driven by TextRendererMixin while one string is drawn

	/** The string being recorded, or null. */
	public Entry recording;
	private float originX, originY;
	private float runR, runG, runB, runA;
	private Identifier runTexture;
	private int[] vertices = new int[20 * 64];
	private int used;
	private final ArrayList<Run> runs = new ArrayList<>();
	private boolean failed;
	private static ByteBuffer upload = ByteBuffer.allocateDirect(20 * 4 * 256).order(ByteOrder.nativeOrder());

	public void begin(Entry entry, float x, float y) {
		recording = entry;
		originX = x;
		originY = y;
		runs.clear();
		used = 0;
		failed = false;
		runTexture = null;
	}

	/** The colour the string starts with (the font's colour fields when its glyph loop begins). */
	public void startColor(float r, float g, float b, float a) {
		runR = r;
		runG = g;
		runB = b;
		runA = a;
	}

	/** A quad of POSITION_TEX ints (4 vertices x 5), positions made relative to the string's start. */
	public void quad(int[] quad) {
		if (used + 20 > vertices.length) vertices = java.util.Arrays.copyOf(vertices, vertices.length * 2);
		for (int v = 0; v < 20; v += 5) {
			vertices[used + v] = Float.floatToRawIntBits(Float.intBitsToFloat(quad[v]) - originX);
			vertices[used + v + 1] = Float.floatToRawIntBits(Float.intBitsToFloat(quad[v + 1]) - originY);
			vertices[used + v + 2] = quad[v + 2];
			vertices[used + v + 3] = quad[v + 3];
			vertices[used + v + 4] = quad[v + 4];
		}
		used += 20;
	}

	/** Ends the current run (its glyphs become a mesh) and starts the next with this colour. */
	public void color(float r, float g, float b, float a) {
		endRun();
		startColor(r, g, b, a);
	}

	/** A font page is about to be bound: glyphs after it go in a run of their own. */
	public void texture(Identifier texture) {
		if (texture == runTexture) return;
		if (used > 0) endRun();
		runTexture = texture;
	}

	/** Something drawn without the glyph path (an underline): this string is not kept. */
	public void fail() {
		failed = true;
	}

	private void endRun() {
		long mesh = 0;
		if (used > 0 && !failed) {
			int bytes = used * 4;
			if (upload.capacity() < bytes) upload = ByteBuffer.allocateDirect(Math.max(bytes, upload.capacity() * 2)).order(ByteOrder.nativeOrder());
			upload.clear();
			upload.asIntBuffer().put(vertices, 0, used);
			mesh = Native.uploadMesh(GLCompat.positionTexLayout(), MemoryUtil.memAddress0(upload), used / 5);
		}
		runs.add(new Run(runR, runG, runB, runA, runTexture, mesh));
		used = 0;
	}

	/** The string is done; keep it (or forget it for good when it could not be recorded). */
	public void end(float advance) {
		Entry e = recording;
		recording = null;
		if (e == null) return;
		endRun();
		if (failed) {
			for (Run run : runs) if (run.mesh != 0) GL.releaseMesh(run.mesh);
			e.never = true;
		} else {
			e.runs = runs.toArray(new Run[0]);
			e.advance = advance;
		}
		runs.clear();
	}
}
