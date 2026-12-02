package yt.ren.astatine.extension;

import net.minecraft.text.Text;

/**
 * luka (2026-12-02): sign text drawn as part of the chunk mesh (BakedBlockEntities.signText). The chunk builder says
 * which lines it saw and whether it put them in the mesh; the sign renderer then only draws the words itself while the
 * sign shows other lines than those (and asks for the chunk to be built again, once per change).
 */
public interface SignTextBaked {
	/** Build thread: the lines this build saw, and whether their glyphs are in its mesh. */
	void astatine$textBuilt(Text[] lines, boolean baked);

	/** Render thread: true when the chunk mesh draws these lines; otherwise the caller draws them and a rebuild is asked for. */
	boolean astatine$textInChunk(Text[] lines, int x, int y, int z);
}
