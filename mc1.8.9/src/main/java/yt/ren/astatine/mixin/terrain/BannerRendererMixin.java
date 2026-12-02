package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BannerBlockEntity;
import net.minecraft.client.render.block.entity.BannerRenderer;
import net.minecraft.client.render.model.block.entity.BannerModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.extension.LidBaked;

/** luka: a baked banner's pole and crossbar are in the chunk; only the waving cloth is drawn here. The crack overlay draws all. */
@Mixin(BannerRenderer.class)
public abstract class BannerRendererMixin {
	@Unique private boolean astatine$poleInChunk;

	@Inject(method = "render(Lnet/minecraft/block/entity/BannerBlockEntity;DDDFI)V", at = @At("HEAD"))
	private void astatine$check(BannerBlockEntity banner, double x, double y, double z, float tickDelta, int destroyStage, CallbackInfo callback) {
		this.astatine$poleInChunk = destroyStage < 0 && ((LidBaked) banner).astatine$baked();
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/BannerBlockEntity;DDDFI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/model/block/entity/BannerModel;render()V"))
	private void astatine$cloth(BannerModel model) {
		if (!this.astatine$poleInChunk) {
			model.render();
			return;
		}
		boolean pole = model.pole.visible, bar = model.bar.visible;
		model.pole.visible = false;
		model.bar.visible = false;
		try {
			model.render();
		} finally {
			model.pole.visible = pole;
			model.bar.visible = bar;
		}
	}
}
