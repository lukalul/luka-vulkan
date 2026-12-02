package yt.ren.astatine.mixin.client;

import net.minecraft.client.render.texture.TextureManager;
import net.minecraft.client.resource.Identifier;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import yt.ren.astatine.extension.GlyphSink;

/** luka (2026-12-03): customcolors' HD-font glyphs into the text renderer's batch and text cache (see GlyphSink). */
@Pseudo
@Mixin(targets = "dev.customcolors.font.HdText", remap = false)
public abstract class HdTextMixin {
	@Inject(method = "drawGlyph", at = @At("HEAD"), require = 0)
	private static void astatine$texture(TextureManager textures, Identifier sheet, int cell, boolean italic, float x, float y, float advance, CallbackInfoReturnable<Float> callback) {
		GlyphSink sink = GlyphSink.Current.sink;
		if (sink != null) sink.astatine$glyphTexture(sheet); // flushes the batch first when the texture changes
	}

	@Redirect(method = "drawGlyph", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glBegin(I)V"), require = 0)
	private static void astatine$begin(int mode) {
		GlyphSink sink = GlyphSink.Current.sink;
		if (sink != null) sink.astatine$glyphBegin();
		else GL11.glBegin(mode);
	}

	@Redirect(method = "drawGlyph", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glTexCoord2f(FF)V"), require = 0)
	private static void astatine$texCoord(float u, float v) {
		GlyphSink sink = GlyphSink.Current.sink;
		if (sink != null) sink.astatine$glyphTexCoord(u, v);
		else GL11.glTexCoord2f(u, v);
	}

	@Redirect(method = "drawGlyph", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glVertex3f(FFF)V"), require = 0)
	private static void astatine$vertex(float x, float y, float z) {
		GlyphSink sink = GlyphSink.Current.sink;
		if (sink != null) sink.astatine$glyphVertex(x, y, z);
		else GL11.glVertex3f(x, y, z);
	}

	@Redirect(method = "drawGlyph", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glEnd()V"), require = 0)
	private static void astatine$end() {
		GlyphSink sink = GlyphSink.Current.sink;
		if (sink != null) sink.astatine$glyphEnd();
		else GL11.glEnd();
	}
}
