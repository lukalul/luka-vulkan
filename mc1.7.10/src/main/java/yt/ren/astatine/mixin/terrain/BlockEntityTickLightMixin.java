package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import yt.ren.astatine.extension.TickLight;

/** luka (2026-12-02): where BlockEntityLightMixin keeps a block entity's light between frames. */
@Mixin(BlockEntity.class)
public abstract class BlockEntityTickLightMixin implements TickLight {
	@Unique private int astatine$light;
	@Unique private long astatine$lightTick = Long.MIN_VALUE;

	@Override
	public int astatine$light() {
		return this.astatine$light;
	}

	@Override
	public long astatine$lightTick() {
		return this.astatine$lightTick;
	}

	@Override
	public void astatine$light(int light, long tick) {
		this.astatine$light = light;
		this.astatine$lightTick = tick;
	}
}
