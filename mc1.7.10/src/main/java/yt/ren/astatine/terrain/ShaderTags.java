package yt.ren.astatine.terrain;

import net.minecraft.block.Block;

/**
 * luka, shader packs on 1.7.10: captured terrain vertices name their block for the pack (mc_Entity, at_midBlock). The
 * Tesselator's normal int (int 6 of each 8-int vertex) is unused for terrain, so while a pack is active the capture
 * loops write the block there; the native mesher reads it when its tables ask for extended vertices (see
 * appendCapturedQuad in mesher.cpp). Bits 0-15: block id << 4 | metadata; 16-27: x, y, z inside the section; 28-31:
 * light emission. Without a pack nothing here runs.
 */
public final class ShaderTags {
	private ShaderTags() {
	}

	public static int tag(Block block, int meta, int localX, int localY, int localZ) {
		return ((Block.getId(block) << 4 | meta & 15) & 0xFFFF) | (localX & 15) << 16 | (localY & 15) << 20 | (localZ & 15) << 24
			| (block.getLight() & 15) << 28;
	}

	/** Writes the tag into the vertices between two int offsets of a Tesselator buffer. */
	public static void stamp(int[] vertices, int from, int to, int tag) {
		for (int i = from + 6; i < to; i += 8) {
			vertices[i] = tag;
		}
	}
}
