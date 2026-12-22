package yt.ren.astatine.mixin.client;

import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.texture.TextureManager;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.BufferUploader;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import java.util.Locale;
import net.minecraft.resource.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.lwjgl.opengl.GL11;
import yt.ren.astatine.compat.GLCompat;
import yt.ren.astatine.extension.GlyphSink;
import yt.ren.astatine.render.geometry.TextMeshes;
import yt.ren.astatine.shaderpack.WorldDraws;

@Mixin(TextRenderer.class)
public abstract class TextRendererMixin implements GlyphSink {
	@Unique
	private static final String FORMATTING_CODES = "0123456789abcdefklmnor";

	@Unique
	private final BufferBuilder astatine$glyphs = new BufferBuilder(16384);

	@Shadow private float x;
	@Shadow private float y;
	@Shadow private float r;
	@Shadow private float g;
	@Shadow private float b;
	@Shadow private float a;
	@Shadow @Final private TextureManager textureManager;

	/** luka (2026-12-02): strings that stay the same are drawn from kept meshes (see TextMeshes). */
	@Unique
	private final TextMeshes astatine$texts = new TextMeshes();

	@Inject(method = "drawLayer(Ljava/lang/String;FFIZ)I", at = @At("HEAD"), cancellable = true)
	private void astatine$cachedText(String text, float x, float y, int color, boolean shadow, CallbackInfoReturnable<Integer> callback) {
		if (this.astatine$drawCached(text, x, y, color, shadow)) callback.setReturnValue((int) this.x);
	}

	/** On its own, not in the hook: a hook this long is not inlined, and then every text of a frame leaves a callback object behind. */
	@Unique
	private boolean astatine$drawCached(String text, float x, float y, int color, boolean shadow) {
		if (text == null || !TextMeshes.enabled() || this.astatine$texts.recording != null || GLCompat.isCompiling()) return false;
		TextMeshes.Entry entry = this.astatine$texts.lookup(text, color, shadow);
		if (entry == null) return false;
		if (entry.runs == null) {
			this.astatine$texts.begin(entry, x, y); // drawn as usual below, and recorded on the way
			return false;
		}
		GlStateManager.pushMatrix();
		GlStateManager.translatef(x, y, 0f);
		Identifier bound = null;
		TextMeshes.Run last = null;
		for (TextMeshes.Run run : entry.runs) {
			GlStateManager.color4f(run.r, run.g, run.b, run.a);
			last = run;
			if (run.mesh == 0) continue;
			if (run.texture != null && run.texture != bound) {
				this.textureManager.bind(run.texture);
				bound = run.texture;
			}
			WorldDraws.drawMesh(run.mesh, GL11.GL_QUADS);
		}
		GlStateManager.popMatrix();
		if (last != null) {
			this.r = last.r;
			this.g = last.g;
			this.b = last.b;
			this.a = last.a;
		}
		this.x = x + entry.advance;
		this.y = y;
		this.astatine$texture = null;
		return true;
	}

	@Inject(method = "drawLayer(Ljava/lang/String;FFIZ)I", at = @At("RETURN"))
	private void astatine$recordedText(String text, float x, float y, int color, boolean shadow, CallbackInfoReturnable<Integer> callback) {
		if (this.astatine$texts.recording != null) this.astatine$texts.end(this.x - x);
	}

	@Inject(method = "drawLayer(Ljava/lang/String;Z)V", at = @At("HEAD"))
	private void astatine$textColor(String text, boolean shadow, CallbackInfo callback) {
		GlyphSink.Current.sink = this;
		if (this.astatine$texts.recording != null) this.astatine$texts.startColor(this.r, this.g, this.b, this.a);
	}

	@Inject(method = {"reload", "setUnicode"}, at = @At("RETURN"))
	private void astatine$forgetTexts(CallbackInfo callback) {
		this.astatine$texts.clear();
	}

	@Unique
	private final BufferUploader astatine$uploader = new BufferUploader();

	@Unique
	private final float[] astatine$corners = new float[20];

	@Unique
	private int astatine$corner;

	@Unique
	private boolean astatine$open;

	@Unique
	private Identifier astatine$texture;

	@Unique
	private void astatine$flush() {
		if (this.astatine$open) {
			this.astatine$open = false;
			this.astatine$glyphs.end();
			this.astatine$uploader.end(this.astatine$glyphs);
		}
	}

	@Redirect(method = {"drawBasicGlyph", "bindFontPageTexture"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/texture/TextureManager;bind(Lnet/minecraft/resource/Identifier;)V"))
	private void astatine$bindFont(TextureManager textureManager, Identifier texture) {
		if (texture != this.astatine$texture) {
			this.astatine$flush();
			if (this.astatine$texts.recording != null) this.astatine$texts.texture(texture);
			textureManager.bind(texture);
			this.astatine$texture = texture;
		}
	}

	@Redirect(method = {"drawBasicGlyph", "drawUnicodeGlyph"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glBegin(I)V"))
	private void astatine$begin(int mode) {
		this.astatine$corner = 0;
	}

	@Redirect(method = {"drawBasicGlyph", "drawUnicodeGlyph"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glTexCoord2f(FF)V"))
	private void astatine$texCoord(float u, float v) {
		int at = this.astatine$corner * 5;
		this.astatine$corners[at + 3] = u;
		this.astatine$corners[at + 4] = v;
	}

	@Redirect(method = {"drawBasicGlyph", "drawUnicodeGlyph"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glVertex3f(FFF)V"))
	private void astatine$vertex(float x, float y, float z) {
		int at = this.astatine$corner++ * 5;
		this.astatine$corners[at] = x;
		this.astatine$corners[at + 1] = y;
		this.astatine$corners[at + 2] = z;
	}

	@Redirect(method = {"drawBasicGlyph", "drawUnicodeGlyph"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glEnd()V"))
	private void astatine$end() {
		if (!this.astatine$open) {
			this.astatine$glyphs.begin(7, DefaultVertexFormat.POSITION_TEX);
			this.astatine$open = true;
		}
		// luka (2026-12-01, a lobby profile: this was 18 % of the game thread with signs and holograms): the four
		// corners go in as one block of raw vertex data (POSITION_TEX = 5 ints a vertex) instead of vertex().texture()
		// .nextVertex(), which looks up the format element for every value
		int[] quad = this.astatine$quad;
		this.astatine$emit(quad, 0, 0);
		this.astatine$emit(quad, 5, 1);
		this.astatine$emit(quad, 10, 3);
		this.astatine$emit(quad, 15, 2);
		this.astatine$glyphs.vertices(quad);
		if (this.astatine$texts.recording != null) this.astatine$texts.quad(quad);
	}

	@Unique
	private final int[] astatine$quad = new int[20];

	@Unique
	private void astatine$emit(int[] quad, int to, int corner) {
		float[] corners = this.astatine$corners;
		int at = corner * 5;
		quad[to] = Float.floatToRawIntBits(corners[at]);
		quad[to + 1] = Float.floatToRawIntBits(corners[at + 1]);
		quad[to + 2] = Float.floatToRawIntBits(corners[at + 2]);
		quad[to + 3] = Float.floatToRawIntBits(corners[at + 3]);
		quad[to + 4] = Float.floatToRawIntBits(corners[at + 4]);
	}

	@Redirect(method = "drawLayer(Ljava/lang/String;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GlStateManager;color4f(FFFF)V"))
	private void astatine$color(float r, float g, float b, float a) {
		this.astatine$flush();
		if (this.astatine$texts.recording != null) this.astatine$texts.color(r, g, b, a);
		GlStateManager.color4f(r, g, b, a);
	}

	@Redirect(method = "drawLayer(Ljava/lang/String;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GlStateManager;disableTexture()V"))
	private void astatine$disableTexture() {
		this.astatine$flush();
		if (this.astatine$texts.recording != null) this.astatine$texts.fail();
		GlStateManager.disableTexture();
	}

	@Inject(method = "drawLayer(Ljava/lang/String;Z)V", at = @At("RETURN"))
	private void astatine$finish(String text, boolean shadow, CallbackInfo callback) {
		this.astatine$flush();
		this.astatine$texture = null;
		GlyphSink.Current.sink = null;
	}

	// luka (2026-12-03): customcolors' HD-font glyphs arrive here through HdTextMixin (see GlyphSink)
	@Override
	public void astatine$glyphTexture(Identifier texture) {
		this.astatine$bindFont(this.textureManager, texture);
	}

	@Override
	public void astatine$glyphBegin() {
		this.astatine$corner = 0;
	}

	@Override
	public void astatine$glyphTexCoord(float u, float v) {
		this.astatine$texCoord(u, v);
	}

	@Override
	public void astatine$glyphVertex(float x, float y, float z) {
		this.astatine$vertex(x, y, z);
	}

	@Override
	public void astatine$glyphEnd() {
		this.astatine$end();
	}

	@Redirect(method = "drawLayer(Ljava/lang/String;Z)V", at = @At(value = "INVOKE", target = "Ljava/lang/String;toLowerCase(Ljava/util/Locale;)Ljava/lang/String;"))
	private String astatine$skipLowerCase(String text, Locale locale) {
		return text;
	}

	@Redirect(method = "drawLayer(Ljava/lang/String;Z)V", at = @At(value = "INVOKE", target = "Ljava/lang/String;indexOf(I)I"))
	private int astatine$indexOf(String table, int character) {
		if (table == FORMATTING_CODES) {
			return table.indexOf(Character.toLowerCase((char) character));
		}
		// luka (2026-12-01): the glyph table is 256 characters with non-Latin letters in it, so every character drawn was a
		// scan of up to 256 UTF-16 chars (10 % of a tab list frame); an index built once answers the same (first match)
		if (table.length() > 64 && character >= 0 && character <= 0xFFFF) {
			short[] index = astatine$glyphIndex;
			if (table != astatine$glyphTable) {
				index = new short[0x10000];
				java.util.Arrays.fill(index, (short) -1);
				for (int i = table.length() - 1; i >= 0; i--) {
					index[table.charAt(i)] = (short) i;
				}
				astatine$glyphIndex = index;
				astatine$glyphTable = table;
			}
			return index[character];
		}
		return table.indexOf(character);
	}

	@Unique
	private static String astatine$glyphTable;

	@Unique
	private static short[] astatine$glyphIndex;
}
