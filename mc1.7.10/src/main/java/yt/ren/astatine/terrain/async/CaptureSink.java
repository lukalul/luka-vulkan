package yt.ren.astatine.terrain.async;

/** luka: where a mesh worker's Tesselator hands its finished vertices instead of drawing them. */
public interface CaptureSink {
	void append(int[] vertices, int ints);

	/** Implemented by the Tesselator (TesselatorMixin); null, the default, is the game's normal behaviour. */
	interface Holder {
		void astatine$setSink(CaptureSink sink);

		/** luka, shader packs: the Tesselator's vertex ints and how many are written (see terrain/ShaderTags). */
		int[] astatine$vertices();

		int astatine$index();

		/** luka, shader packs: drops what was tesselated without drawing it (a sky part the pack hides). */
		void astatine$discard();


	}
}
