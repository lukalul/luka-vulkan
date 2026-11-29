package yt.ren.astatine.iris;

/**
 * luka (1.7.10): stands in for 1.8.9's net.minecraft.client.render.block.BlockLayer, which 1.7.10 does not have. The ordinals
 * are the native terrain layer indices (TerrainRenderer: 0 solid, 1 cutout, 3 translucent; 2 is unused here).
 */
public enum BlockLayer {
	SOLID,
	CUTOUT_MIPPED,
	CUTOUT,
	TRANSLUCENT
}
