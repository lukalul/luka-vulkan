package yt.ren.astatine.render;

import net.minecraft.client.render.texture.TextureAtlas;
import net.minecraft.client.render.texture.TextureAtlasSprite;
import yt.ren.astatine.Native;

/**
 * Whether a block sheet's animated pictures are kept moving. On Qualcomm a copy into a picture costs as much as the whole
 * picture, however small the copy: with a 4096x4096 sheet each game tick took about 150 ms. There the animations of large
 * sheets stand still on their first picture. ASTATINE_SHEET_ANIMATIONS: 0 never move, 1 always, unset as described.
 */
public final class SheetAnimations {
	private static final org.apache.logging.log4j.Logger LOG = org.apache.logging.log4j.LogManager.getLogger("luka-vulkan");
	private static final int QUALCOMM = 0x5143;
	private static final float LARGEST = 1024 * 512;
	private static final String CHOICE = System.getenv("ASTATINE_SHEET_ANIMATIONS");

	private SheetAnimations() {
	}

	/** Asked once each time a sheet has been put together. */
	public static boolean still(TextureAtlas atlas) {
		if ("1".equals(CHOICE)) return false;
		if (Native.vendorId() != QUALCOMM && !"0".equals(CHOICE)) return false;
		TextureAtlasSprite any = atlas.getSprite("missingno");
		int width = Math.round(any.getWidth() / (any.getUMax() - any.getUMin()) / 16.0f) * 16;
		int height = Math.round(any.getHeight() / (any.getVMax() - any.getVMin()) / 16.0f) * 16;
		boolean still = "0".equals(CHOICE) || (float) width * height > LARGEST * 1.1f;
		if (still) LOG.info("Animated pictures of the {}x{} block sheet stand still: changing it is slow on this card", width, height);
		return still;
	}
}
