package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BannerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import yt.ren.astatine.extension.LidBaked;

/** luka: whether this banner's pole and crossbar are part of its chunk (BakedBlockEntities). */
@Mixin(BannerBlockEntity.class)
public abstract class BannerBlockEntityMixin implements LidBaked {
	@Unique private volatile boolean astatine$poleBaked;

	@Override
	public void astatine$built(boolean baked) {
		this.astatine$poleBaked = baked;
	}

	@Override
	public boolean astatine$baked() {
		return this.astatine$poleBaked;
	}
}
