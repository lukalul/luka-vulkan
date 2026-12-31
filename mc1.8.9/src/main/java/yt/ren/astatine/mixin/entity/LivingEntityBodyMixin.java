package yt.ren.astatine.mixin.entity;

import net.minecraft.entity.living.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import yt.ren.astatine.render.geometry.Poses;

@Mixin(LivingEntity.class)
public abstract class LivingEntityBodyMixin implements Poses.Holder {
	@Unique
	private Poses.Body astatine$body;

	@Override
	public Poses.Body astatine$body() {
		return this.astatine$body;
	}

	@Override
	public void astatine$body(Poses.Body body) {
		this.astatine$body = body;
	}
}
