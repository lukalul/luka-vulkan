package yt.ren.astatine.shaderpack;

import net.minecraft.client.render.block.BlockLayer;
import yt.ren.astatine.Native;

/** Draws straight through the native renderer (shader packs were removed). */
public final class WorldDraws {
	private WorldDraws() {
	}

	public static void draw(int layout, int mode, long source, int count) {
		Native.draw(layout, mode, source, count);
	}

	public static void drawMesh(long mesh, int mode) {
		Native.drawMesh(mesh, mode);
	}

	public static int terrain(BlockLayer layer) {
		return Native.terrainDraw(layer.ordinal());
	}
}
