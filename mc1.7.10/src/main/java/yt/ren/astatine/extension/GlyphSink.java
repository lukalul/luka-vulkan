package yt.ren.astatine.extension;

import net.minecraft.client.resource.Identifier;

/**
 * luka (2026-12-03, profile 213248: HD-font text was ~11 % of the frame, every glyph in GL immediate mode): customcolors'
 * HD font draws its glyphs itself (dev.customcolors.font.HdText.drawGlyph, from a cancelled renderDefaultChar), so
 * TextRendererMixin's glyph batch and the kept text meshes never saw them. HdTextMixin hands those calls here, to the
 * text renderer that is drawing the string right now, which batches and records them like vanilla glyphs.
 */
public interface GlyphSink {
	/** The text renderer inside drawLayer(String, boolean) right now (render thread only), or null. */
	final class Current {
		public static GlyphSink sink;

		private Current() {
		}
	}

	void astatine$glyphTexture(Identifier texture);

	void astatine$glyphBegin();

	void astatine$glyphTexCoord(float u, float v);

	void astatine$glyphVertex(float x, float y, float z);

	void astatine$glyphEnd();
}
