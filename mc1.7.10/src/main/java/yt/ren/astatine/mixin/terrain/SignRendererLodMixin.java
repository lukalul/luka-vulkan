package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.block.entity.SignRenderer;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.compat.GLCompat;

/*
 * luka (sign text LODs based on the character length, to avoid quad overdraw; as on 1.8.9): when a
 * letter on a sign comes out under ASTATINE_SIGN_LOD_PX screen pixels (default 2.5, from the distance, the window height
 * and the field of view), each line is one bar as wide as its text, in its first colour at about the share of a cell a
 * letter covers, instead of a quad per letter. ASTATINE_SIGN_LOD=off draws the letters always.
 */
@Mixin(SignRenderer.class)
public abstract class SignRendererLodMixin {
	@Unique private boolean astatine$lod;

	@Unique
	private static float astatine$lodPixels() {
		try {
			String value = System.getenv("ASTATINE_SIGN_LOD_PX");
			return value == null ? 2.5f : Float.parseFloat(value);
		} catch (NumberFormatException bad) {
			return 2.5f;
		}
	}

	@Inject(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDF)V", at = @At("HEAD"))
	private void astatine$decide(SignBlockEntity sign, double x, double y, double z, float tickDelta, CallbackInfo callback) {
		Minecraft mc = Minecraft.getInstance();
		if (!yt.ren.astatine.compat.RigFlags.SIGN_LOD || mc.screen instanceof net.minecraft.client.gui.screen.game.SignEditScreen) {
			this.astatine$lod = false;
			return;
		}
		double distance = Math.max(0.5, Math.sqrt(x * x + y * y + z * z));
		double fov = Math.max(1.0, Math.min(170.0, mc.options.fov));
		double pixelsPerBlock = mc.height / (2.0 * Math.tan(Math.toRadians(fov) / 2.0) * distance);
		// 1.7.10 draws sign text at 1/60 of 2/3 block per font pixel (1.8.9: 1/64)
		this.astatine$lod = 8.0 * 0.016666668 * 0.6666667 * pixelsPerBlock < yt.ren.astatine.compat.RigFlags.SIGN_LOD_PX;
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDF)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/TextRenderer;draw(Ljava/lang/String;III)I"))
	private int astatine$drawLine(TextRenderer renderer, String text, int x, int y, int color) {
		// no text in a shader pack's shadow map (drawn without depth writes: it cannot change a shadow)
		if (yt.ren.astatine.shaderpack.Shaderpacks.skipInShadow()) return x;
		if (!this.astatine$lod || text == null || text.isEmpty()) return renderer.draw(text, x, y, color);
		int width = renderer.getWidth(text);
		if (width <= 0) return x;
		int argb = color;
		for (int i = 0; i + 1 < text.length() && text.charAt(i) == '§'; i += 2) {
			int code = "0123456789abcdef".indexOf(Character.toLowerCase(text.charAt(i + 1)));
			if (code >= 0) argb = astatine$formattingColor(code);
		}
		if ((argb & 0xFC000000) == 0) argb |= 0xFF000000;
		float a = (argb >>> 24 & 255) / 255f * 0.45f;
		GLCompat.glDisable(GL11.GL_TEXTURE_2D);
		GLCompat.glColor4f((argb >> 16 & 255) / 255f, (argb >> 8 & 255) / 255f, (argb & 255) / 255f, a);
		GLCompat.glBegin(GL11.GL_QUADS);
		GLCompat.glVertex3f(x, y + 1, 0);
		GLCompat.glVertex3f(x, y + 7, 0);
		GLCompat.glVertex3f(x + width, y + 7, 0);
		GLCompat.glVertex3f(x + width, y + 1, 0);
		GLCompat.glEnd();
		GLCompat.glEnable(GL11.GL_TEXTURE_2D);
		GLCompat.glColor4f(1f, 1f, 1f, 1f);
		return x + width;
	}

	/** Minecraft's sixteen text colours. */
	@Unique
	private static int astatine$formattingColor(int code) {
		int dark = (code >> 3 & 1) * 85;
		int r = (code >> 2 & 1) * 170 + dark, g = (code >> 1 & 1) * 170 + dark, b = (code & 1) * 170 + dark;
		if (code == 6) r += 85;
		return 0xFF000000 | r << 16 | g << 8 | b;
	}
}
