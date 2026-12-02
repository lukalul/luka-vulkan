package yt.ren.astatine.extension;

/** luka (2026-12-02): a block entity's light as last read, and the world tick it was read in (BlockEntityLightMixin). */
public interface TickLight {
	int astatine$light();

	long astatine$lightTick();

	void astatine$light(int light, long tick);
}
