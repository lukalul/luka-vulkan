package yt.ren.astatine.render.geometry;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import net.minecraft.client.render.model.block.BakedModel;
import yt.ren.astatine.render.GL;

/**
 * luka (2026-12-02, owner's "Minecart_Testing_v2" world: 2,231 hopper minecarts, 42 % of the game thread drawing the
 * hoppers). A block drawn as part of an entity (the block in a minecart, an enderman's block, primed TNT) went through
 * BlockModelRenderer.render(model, brightness, r, g, b), which draws every quad of the model as a draw of its own, every
 * frame. The finished vertices only depend on the model, the brightness (one of the world's 16 light levels) and the
 * block colour, so they are kept as one GPU mesh per model and those values. Game thread only; cleared with the item
 * meshes on a texture reload. ASTATINE_ITEM_MESHES=off turns this off too.
 */
public final class BlockMeshes {
	private BlockMeshes() {}

	private static final int MAX_MESHES = 4096;

	private static final class Entry {
		final float brightness, r, g, b;
		final long mesh;

		Entry(float brightness, float r, float g, float b, long mesh) {
			this.brightness = brightness;
			this.r = r;
			this.g = g;
			this.b = b;
			this.mesh = mesh;
		}
	}

	private static final IdentityHashMap<BakedModel, ArrayList<Entry>> entries = new IdentityHashMap<>();
	private static int count;

	/** The mesh for these values, or ItemMeshes.NONE. */
	public static long find(BakedModel model, float brightness, float r, float g, float b) {
		ArrayList<Entry> list = entries.get(model);
		if (list == null) return ItemMeshes.NONE;
		for (int i = 0, n = list.size(); i < n; i++) {
			Entry e = list.get(i);
			if (e.brightness == brightness && e.r == r && e.g == g && e.b == b) return e.mesh;
		}
		return ItemMeshes.NONE;
	}

	public static void store(BakedModel model, float brightness, float r, float g, float b, long mesh) {
		if (count >= MAX_MESHES) clear();
		entries.computeIfAbsent(model, k -> new ArrayList<>(4)).add(new Entry(brightness, r, g, b, mesh));
		count++;
	}

	public static void clear() {
		for (ArrayList<Entry> list : entries.values()) for (Entry e : list) GL.releaseMesh(e.mesh);
		entries.clear();
		count = 0;
	}
}
