package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.SignBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import yt.ren.astatine.extension.LidBaked;
import yt.ren.astatine.extension.SignLines;
import yt.ren.astatine.extension.SignTextBaked;
import net.minecraft.text.Text;

@Mixin(SignBlockEntity.class)
public abstract class SignBlockEntityMixin implements LidBaked, SignLines.Holder, SignTextBaked {
	@Unique private volatile boolean astatine$boardBaked;
	@Unique private final SignLines astatine$lines = new SignLines();
	/** luka (2026-12-02): what the last chunk build saw and decided about the words (see SignTextBaked). */
	@Unique private volatile Text[] astatine$builtLines;
	@Unique private volatile boolean astatine$textBaked;
	@Unique private volatile long astatine$builtAt;
	@Unique private Text[] astatine$asked;

	@Override
	public void astatine$textBuilt(Text[] lines, boolean baked) {
		this.astatine$textBaked = baked;
		this.astatine$builtAt = System.nanoTime();
		this.astatine$builtLines = lines;
	}

	@Override
	public boolean astatine$textInChunk(Text[] lines, int x, int y, int z) {
		Text[] built = this.astatine$builtLines;
		if (built == null) return false;
		if (!astatine$same(built, lines)) {
			// new words since the build: drawn here until the chunk is built again with them (asked for once per change)
			if (!astatine$same(this.astatine$asked, lines)) {
				this.astatine$asked = lines.clone();
				yt.ren.astatine.terrain.TerrainRenderer.markDirty(x, y, z, x, y, z, false);
			}
			return false;
		}
		// the build that put them in has to reach the screen first; drawing both for a moment looks the same
		return this.astatine$textBaked && System.nanoTime() - this.astatine$builtAt > 250_000_000L;
	}

	@Unique
	private static boolean astatine$same(Text[] a, Text[] b) {
		if (a == null || b == null || a.length != b.length) return false;
		for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
		return true;
	}

	@Override
	public SignLines astatine$lines() {
		return this.astatine$lines;
	}

	@Override
	public void astatine$built(boolean baked) {
		this.astatine$boardBaked = baked;
	}

	@Override
	public boolean astatine$baked() {
		return this.astatine$boardBaked;
	}
}
