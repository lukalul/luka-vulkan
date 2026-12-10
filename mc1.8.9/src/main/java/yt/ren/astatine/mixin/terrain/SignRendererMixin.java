package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.game.SignEditScreen;
import net.minecraft.client.render.block.entity.SignRenderer;
import net.minecraft.client.render.model.block.entity.SignModel;
import net.minecraft.text.Text;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.TextRenderUtils;
import net.minecraft.resource.Identifier;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.extension.LidBaked;
import yt.ren.astatine.extension.SignLines;

/** luka: a baked sign only needs its words drawn. The crack overlay and the sign editor still draw the whole sign. */
@Mixin(SignRenderer.class)
public abstract class SignRendererMixin extends net.minecraft.client.render.block.entity.BlockEntityRenderer<SignBlockEntity> {
	@Unique private boolean astatine$boardInChunk;

	/*
	 * luka: sign text LODs based on the character length, to avoid quad overdraw. A letter on a sign
	 * is 8 font pixels of 1/96 block; when that comes out under ASTATINE_SIGN_LOD_PX screen pixels (default 2.5, worked
	 * out from the distance, the window height and the field of view) the letters are a smudge anyway, so each line is
	 * drawn as one bar as wide as its text, in its colour at about the share of a cell a letter covers, instead of a quad
	 * per letter. Signs whose text is baked into the chunk never get here. ASTATINE_SIGN_LOD=off draws the letters always.
	 */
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

	/** How tall a letter on the sign comes out on screen, in pixels. */
	@Unique
	private static double astatine$glyphPixels(double x, double y, double z) {
		Minecraft mc = Minecraft.getInstance();
		double distance = Math.max(0.5, Math.sqrt(x * x + y * y + z * z));
		double fov = Math.max(1.0, Math.min(170.0, mc.options.fov));
		double pixelsPerBlock = mc.height / (2.0 * Math.tan(Math.toRadians(fov) / 2.0) * distance);
		return 8.0 * 0.010416667 * pixelsPerBlock;
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/TextRenderer;draw(Ljava/lang/String;III)I"))
	private int astatine$drawLine(TextRenderer renderer, String text, int x, int y, int color) {
		// luka (2026-12-09): no text in a shader pack's shadow map (drawn without depth writes: it cannot change a shadow)
		if (yt.ren.astatine.shaderpack.Shaderpacks.skipInShadow()) return x;
		if (!this.astatine$lod || text == null || text.isEmpty()) return renderer.draw(text, x, y, color);
		int width = renderer.getWidth(text);
		if (width <= 0) return x;
		// the colour the line starts in: its first colour code, else the sign's own
		int argb = color;
		for (int i = 0; i + 1 < text.length() && text.charAt(i) == '§'; i += 2) {
			int code = "0123456789abcdef".indexOf(Character.toLowerCase(text.charAt(i + 1)));
			if (code >= 0) argb = astatine$formattingColor(code);
		}
		if ((argb & 0xFC000000) == 0) argb |= 0xFF000000;
		float a = (argb >>> 24 & 255) / 255f * 0.45f;
		GlStateManager.disableTexture();
		GlStateManager.color4f((argb >> 16 & 255) / 255f, (argb >> 8 & 255) / 255f, (argb & 255) / 255f, a);
		net.minecraft.client.render.vertex.Tesselator tesselator = net.minecraft.client.render.vertex.Tesselator.getInstance();
		net.minecraft.client.render.vertex.BufferBuilder buffer = tesselator.getBuffer();
		buffer.begin(7, net.minecraft.client.render.vertex.DefaultVertexFormat.POSITION);
		buffer.vertex(x, y + 1, 0).nextVertex();
		buffer.vertex(x, y + 7, 0).nextVertex();
		buffer.vertex(x + width, y + 7, 0).nextVertex();
		buffer.vertex(x + width, y + 1, 0).nextVertex();
		tesselator.end();
		GlStateManager.enableTexture();
		return x + width;
	}

	/** Minecraft's sixteen text colours (TextRenderer's table without the shadow half). */
	@Unique
	private static int astatine$formattingColor(int code) {
		int dark = (code >> 3 & 1) * 85;
		int r = (code >> 2 & 1) * 170 + dark, g = (code >> 1 & 1) * 170 + dark, b = (code & 1) * 170 + dark;
		if (code == 6) r += 85;
		return 0xFF000000 | r << 16 | g << 8 | b;
	}

	/** luka (2026-12-02): the sign being drawn and the line it is on, for the per-sign answers below. */
	@Unique private SignLines astatine$lines;
	@Unique private int astatine$line = -1;

	@Inject(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At("HEAD"), cancellable = true)
	private void astatine$skipEmpty(SignBlockEntity sign, double x, double y, double z, float tickDelta, int destroyStage, CallbackInfo callback) {
		this.astatine$boardInChunk = destroyStage < 0 && ((LidBaked) sign).astatine$baked()
			&& !(Minecraft.getInstance().screen instanceof SignEditScreen);
		SignLines lines = ((SignLines.Holder) sign).astatine$lines();
		lines.refresh(sign.lines);
		this.astatine$lines = lines;
		this.astatine$line = -1;
		this.astatine$lod = yt.ren.astatine.compat.RigFlags.SIGN_LOD && destroyStage < 0 && !(Minecraft.getInstance().screen instanceof SignEditScreen)
			&& astatine$glyphPixels(x, y, z) < yt.ren.astatine.compat.RigFlags.SIGN_LOD_PX;
		if (this.astatine$boardInChunk && lines.empty) callback.cancel();
		// luka (2026-12-02): words baked into the chunk too (BakedBlockEntities.signText): nothing left to draw
		else if (this.astatine$boardInChunk && ((yt.ren.astatine.extension.SignTextBaked) sign).astatine$textInChunk(sign.lines,
			sign.getPos().getX(), sign.getPos().getY(), sign.getPos().getZ())) callback.cancel();
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/model/block/entity/SignModel;render()V"))
	private void astatine$board(SignModel model) {
		if (!this.astatine$boardInChunk) model.render();
	}

	/*
	 * luka (2026-12-01, a lobby with 220 wall signs, block entities 26 % of the game thread): sign text only
	 * changes when the server sends new lines, but every frame vanilla wrapped each line to the sign's width, rebuilt its
	 * formatted string and measured it twice. Those results are kept; the board's texture is not bound when the board is
	 * drawn with the chunk. 2026-12-02: kept on the sign itself (SignLines) instead of in three maps shared by all signs,
	 * whose lookups (identity hashes of every line object, string hashes) had become a fifth of the sign cost.
	 */
	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/TextRenderUtils;wrapText(Lnet/minecraft/text/Text;ILnet/minecraft/client/render/TextRenderer;ZZ)Ljava/util/List;"))
	private List<Text> astatine$wrap(Text text, int width, TextRenderer renderer, boolean a, boolean b) {
		SignLines lines = this.astatine$lines;
		this.astatine$line = -1;
		if (text == null || width != 90 || lines == null) return TextRenderUtils.wrapText(text, width, renderer, a, b);
		for (int i = 0; i < 4; i++) {
			if (lines.seen[i] != text) continue;
			if (lines.wrapped[i] == null) lines.wrapped[i] = TextRenderUtils.wrapText(text, width, renderer, a, b);
			this.astatine$line = i;
			return lines.wrapped[i];
		}
		return TextRenderUtils.wrapText(text, width, renderer, a, b);
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/text/Text;getFormattedString()Ljava/lang/String;"))
	private String astatine$formatted(Text text) {
		SignLines lines = this.astatine$lines;
		int line = this.astatine$line;
		if (lines == null || line < 0 || lines.wrapped[line] == null || lines.wrapped[line].isEmpty() || lines.wrapped[line].get(0) != text)
			return text.getFormattedString();
		if (lines.formatted[line] == null) lines.formatted[line] = text.getFormattedString();
		return lines.formatted[line];
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/TextRenderer;getWidth(Ljava/lang/String;)I"))
	private int astatine$width(TextRenderer renderer, String s) {
		SignLines lines = this.astatine$lines;
		int line = this.astatine$line;
		// the line being edited is drawn as "> text <": a string of its own, measured as usual
		if (s == null || lines == null || line < 0 || lines.formatted[line] != s) return renderer.getWidth(s);
		if (lines.widths[line] < 0) lines.widths[line] = renderer.getWidth(s);
		return lines.widths[line];
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/block/entity/SignRenderer;bindTexture(Lnet/minecraft/resource/Identifier;)V"))
	private void astatine$bind(SignRenderer self, Identifier texture) {
		if (!this.astatine$boardInChunk) this.bindTexture(texture);
	}
}
