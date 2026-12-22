package yt.ren.astatine.mixin.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.texture.TextureManager;
import net.minecraft.client.resource.Identifier;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.compat.GLCompat;
import yt.ren.astatine.extension.GlyphSink;
import yt.ren.astatine.render.geometry.TextMeshes;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 1.7.10 draws every glyph with its own glBegin/glEnd. These redirects batch consecutive glyphs into one draw, flushing
 * whenever the colour, texture or a textured-off rectangle (underline, strikethrough) forces a break.
 */
@Mixin(TextRenderer.class)
public abstract class TextRendererMixin implements GlyphSink {
	@Unique
	private static final int STRIDE = 20;

	@Unique
	private ByteBuffer astatine$batch = ByteBuffer.allocateDirect(STRIDE * 4 * 256).order(ByteOrder.nativeOrder());

	@Unique
	private int astatine$vertices;

	@Unique
	private final float[] astatine$corners = new float[20];

	@Unique
	private int astatine$corner;

	@Unique
	private Identifier astatine$texture;

	@Shadow private float x;
	@Shadow private float y;
	@Shadow private float r;
	@Shadow private float g;
	@Shadow private float b;
	@Shadow private float a;
	@Shadow @Final private TextureManager textureManager;

	/** luka (2026-12-02, as on 1.8.9): strings that stay the same are drawn from kept meshes (see TextMeshes). */
	@Unique
	private final TextMeshes astatine$texts = new TextMeshes();

	@Unique
	private final int[] astatine$quad = new int[20];

	@Inject(method = "drawLayer(Ljava/lang/String;IIIZ)I", at = @At("HEAD"), cancellable = true)
	private void astatine$cachedText(String text, int x, int y, int color, boolean shadow, CallbackInfoReturnable<Integer> callback) {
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
		GL11.glPushMatrix();
		GL11.glTranslatef(x, y, 0f);
		Identifier bound = null;
		TextMeshes.Run last = null;
		for (TextMeshes.Run run : entry.runs) {
			GL11.glColor4f(run.r, run.g, run.b, run.a);
			last = run;
			if (run.mesh == 0) continue;
			if (run.texture != null && run.texture != bound) {
				this.textureManager.bind(run.texture);
				bound = run.texture;
			}
			GLCompat.drawKeptMesh(run.mesh, 7);
		}
		GL11.glPopMatrix();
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

	@Inject(method = "drawLayer(Ljava/lang/String;IIIZ)I", at = @At("RETURN"))
	private void astatine$recordedText(String text, int x, int y, int color, boolean shadow, CallbackInfoReturnable<Integer> callback) {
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
	private void astatine$flush() {
		if (this.astatine$vertices > 0) {
			GLCompat.drawPositionTex(this.astatine$batch, this.astatine$vertices);
			this.astatine$vertices = 0;
			this.astatine$batch.clear();
		}
	}

	@Redirect(method = {"drawBasicGlyph", "bindFontPageTexture"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/texture/TextureManager;bind(Lnet/minecraft/client/resource/Identifier;)V"))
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
		if (this.astatine$batch.remaining() < STRIDE * 4) {
			this.astatine$flush();
		}
		this.astatine$emit(0);
		this.astatine$emit(1);
		this.astatine$emit(3);
		this.astatine$emit(2);
		this.astatine$vertices += 4;
		if (this.astatine$texts.recording != null) {
			int[] quad = this.astatine$quad;
			float[] corners = this.astatine$corners;
			int to = 0;
			for (int corner : new int[] {0, 1, 3, 2}) {
				for (int i = 0; i < 5; i++) quad[to++] = Float.floatToRawIntBits(corners[corner * 5 + i]);
			}
			this.astatine$texts.quad(quad);
		}
	}

	@Unique
	private void astatine$emit(int corner) {
		float[] corners = this.astatine$corners;
		int at = corner * 5;
		this.astatine$batch.putFloat(corners[at]).putFloat(corners[at + 1]).putFloat(corners[at + 2]).putFloat(corners[at + 3]).putFloat(corners[at + 4]);
	}

	@Redirect(method = "drawLayer(Ljava/lang/String;Z)V", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glColor4f(FFFF)V"))
	private void astatine$color(float r, float g, float b, float a) {
		this.astatine$flush();
		if (this.astatine$texts.recording != null) this.astatine$texts.color(r, g, b, a);
		GL11.glColor4f(r, g, b, a);
	}

	@Redirect(method = "drawLayer(Ljava/lang/String;Z)V", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glDisable(I)V"))
	private void astatine$disable(int capability) {
		this.astatine$flush();
		if (this.astatine$texts.recording != null) this.astatine$texts.fail(); // an underline or strikethrough line
		GL11.glDisable(capability);
	}

	@Inject(method = "drawLayer(Ljava/lang/String;Z)V", at = @At("RETURN"))
	private void astatine$finish(String text, boolean shadow, CallbackInfo callback) {
		this.astatine$flush();
		this.astatine$texture = null;
		GlyphSink.Current.sink = null;
	}

	// luka (2026-12-03, as on 1.8.9): customcolors' HD-font glyphs arrive here through HdTextMixin (see GlyphSink)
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

	/*
	 * luka (2026-12-01, as on 1.8.9): the glyph table is 256 characters with non-Latin letters in it, so every character
	 * drawn was a scan of up to 256 UTF-16 chars (10 % of a tab list frame there); an index built once answers the same
	 * (first match). Shorter tables (the formatting codes) keep indexOf.
	 */
	@Redirect(method = "drawLayer(Ljava/lang/String;Z)V", at = @At(value = "INVOKE", target = "Ljava/lang/String;indexOf(I)I"), require = 0)
	private int astatine$indexOf(String table, int character) {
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

	@org.spongepowered.asm.mixin.Unique
	private static String astatine$glyphTable;

	@org.spongepowered.asm.mixin.Unique
	private static short[] astatine$glyphIndex;
}
