package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.game.SignEditScreen;
import net.minecraft.client.render.block.entity.SignRenderer;
import net.minecraft.client.render.model.block.entity.SignModel;
import net.minecraft.text.Text;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.TextRenderUtils;
import net.minecraft.resource.Identifier;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.extension.LidBaked;

/** luka: a baked sign only needs its words drawn. The crack overlay and the sign editor still draw the whole sign. */
@Mixin(SignRenderer.class)
public abstract class SignRendererMixin extends net.minecraft.client.render.block.entity.BlockEntityRenderer<SignBlockEntity> {
	@Unique private boolean astatine$boardInChunk;

	@Inject(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At("HEAD"), cancellable = true)
	private void astatine$skipEmpty(SignBlockEntity sign, double x, double y, double z, float tickDelta, int destroyStage, CallbackInfo callback) {
		this.astatine$boardInChunk = destroyStage < 0 && ((LidBaked) sign).astatine$baked()
			&& !(Minecraft.getInstance().screen instanceof SignEditScreen);
		if (!this.astatine$boardInChunk) return;
		for (Text line : sign.lines) {
			if (line != null && !line.getString().isEmpty()) return;
		}
		callback.cancel();
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/model/block/entity/SignModel;render()V"))
	private void astatine$board(SignModel model) {
		if (!this.astatine$boardInChunk) model.render();
	}

	/*
	 * luka (2026-12-01, owner's profile: a lobby with 220 wall signs, block entities 26 % of the game thread): sign text only
	 * changes when the server sends new lines, but every frame vanilla wrapped each line to the sign's width, rebuilt its
	 * formatted string and measured it twice. Those results are kept per line object (a new line from the server is a new
	 * object, so it is worked out again); the board's texture is not bound when the board is drawn with the chunk.
	 */
	// by identity: Text.hashCode() can throw (a component without a style), and a changed line is a new object anyway;
	// cleared when large, so lines of signs long gone do not pile up
	@Unique private static final Map<Text, List<Text>> astatine$wrapped = new java.util.IdentityHashMap<>();
	@Unique private static final Map<Text, String> astatine$formatted = new java.util.IdentityHashMap<>();
	@Unique private static final Map<String, Integer> astatine$widths = new WeakHashMap<>();

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/TextRenderUtils;wrapText(Lnet/minecraft/text/Text;ILnet/minecraft/client/render/TextRenderer;ZZ)Ljava/util/List;"))
	private List<Text> astatine$wrap(Text text, int width, TextRenderer renderer, boolean a, boolean b) {
		if (text == null || width != 90) return TextRenderUtils.wrapText(text, width, renderer, a, b);
		List<Text> lines = astatine$wrapped.get(text);
		if (lines == null) {
			lines = TextRenderUtils.wrapText(text, width, renderer, a, b);
			if (astatine$wrapped.size() > 8192) astatine$wrapped.clear();
			astatine$wrapped.put(text, lines);
		}
		return lines;
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/text/Text;getFormattedString()Ljava/lang/String;"))
	private String astatine$formatted(Text text) {
		String s = astatine$formatted.get(text);
		if (s == null) {
			s = text.getFormattedString();
			if (astatine$formatted.size() > 8192) astatine$formatted.clear();
			astatine$formatted.put(text, s);
		}
		return s;
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/TextRenderer;getWidth(Ljava/lang/String;)I"))
	private int astatine$width(TextRenderer renderer, String s) {
		if (s == null) return renderer.getWidth(s);
		Integer w = astatine$widths.get(s);
		if (w == null) {
			w = renderer.getWidth(s);
			if (astatine$widths.size() > 8192) astatine$widths.clear();
			astatine$widths.put(s, w);
		}
		return w;
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/block/entity/SignRenderer;bindTexture(Lnet/minecraft/resource/Identifier;)V"))
	private void astatine$bind(SignRenderer self, Identifier texture) {
		if (!this.astatine$boardInChunk) this.bindTexture(texture);
	}
}
