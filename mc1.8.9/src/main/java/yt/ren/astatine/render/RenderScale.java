package yt.ren.astatine.render;

import net.minecraft.client.render.pipeline.RenderTarget;
import yt.ren.astatine.Native;
import yt.ren.astatine.extension.FramebufferHolder;
import yt.ren.astatine.shaderpack.Shaderpacks;

/**
 * luka: render scale (luka V2). The client's Render Scale card (cbui) asks for it through system properties, so it
 * never imports renderer classes:
 * <ul>
 * <li>{@code luka.renderScaleNative=true}, set by the renderer at start: the renderer scales the world itself.</li>
 * <li>{@code luka.renderScale}: {@code <percent>} or {@code <percent>,nearest}, set by the client; missing or 100
 * means off. Read once per frame.</li>
 * </ul>
 * Around {@code GameRenderer.renderWorld} (GameRendererMixin) the native renderer draws the game's main framebuffer
 * at that percent of its size and stretches it back before the HUD (Renderer::renderScaleBegin). Off while a shader
 * pack runs and while SubFrame renders a replay.
 */
public final class RenderScale {
	public static final String SUPPORTED = "luka.renderScaleNative";
	public static final String PROPERTY = "luka.renderScale";

	private static String lastValue;
	private static int percent = 100;
	private static boolean nearest;
	/** The native side holds a scaled picture that a begin at 100 % frees. */
	private static boolean holding;
	private static boolean active;

	private RenderScale() {
	}

	/** Start of the world pass. */
	public static void begin(RenderTarget main) {
		active = false;
		String value = System.getProperty(PROPERTY);
		if (value != lastValue) parse(value);
		boolean on = percent != 100 && main != null && !Shaderpacks.isActive() && System.getProperty("luka.rendering") == null;
		long framebuffer = on ? ((FramebufferHolder) main).astatine$framebuffer() : 0L;
		if (framebuffer == 0L) {
			if (holding) {
				Native.renderScaleBegin(0L, 100, false);
				holding = false;
			}
			return;
		}
		Native.renderScaleBegin(framebuffer, percent, nearest);
		holding = true;
		active = true;
	}

	/** End of the world pass: the scaled picture is stretched over the main one. */
	public static void end() {
		if (!active) return;
		active = false;
		Native.renderScaleEnd();
	}

	private static void parse(String value) {
		lastValue = value;
		percent = 100;
		nearest = false;
		if (value == null) return;
		String text = value.trim();
		int comma = text.indexOf(',');
		if (comma >= 0) {
			nearest = "nearest".equalsIgnoreCase(text.substring(comma + 1).trim());
			text = text.substring(0, comma).trim();
		}
		try {
			percent = Math.max(10, Math.min(400, Math.round(Float.parseFloat(text))));
		} catch (NumberFormatException ignored) {
			percent = 100;
		}
	}
}
