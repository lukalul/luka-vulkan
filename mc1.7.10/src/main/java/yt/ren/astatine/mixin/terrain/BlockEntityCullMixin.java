package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BeaconBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.render.Culler;
import net.minecraft.client.render.FrustumCuller;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.render.world.WorldRenderer;
import net.minecraft.entity.living.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.terrain.PistonGhosts;

/**
 * luka (2026-12-01, same as 1.8.9's block entity loop): vanilla draws every block entity of a visible section, so a sign
 * or chest floor around the player was drawn behind them too. Each is tested against the plain view frustum first (box a
 * block larger on every side for moving pistons; beacons always draw their beam). Shader shadow passes bring their own
 * culler and are left alone. Finished pistons waiting for their section are drawn here as well ({@link PistonGhosts}).
 */
@Mixin(WorldRenderer.class)
public abstract class BlockEntityCullMixin {
	@Unique
	private Culler astatine$culler;

	@Inject(method = "renderEntities", at = @At("HEAD"))
	private void astatine$keepCuller(LivingEntity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		this.astatine$culler = culler;
	}

	@Inject(method = "renderEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/Lighting;turnOn()V", ordinal = 0, shift = At.Shift.AFTER), require = 0)
	private void astatine$ghosts(LivingEntity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		PistonGhosts.render();
	}

	@Redirect(method = "renderEntities", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/block/entity/BlockEntityRenderDispatcher;render(Lnet/minecraft/block/entity/BlockEntity;F)V"), require = 0)
	private void astatine$cull(BlockEntityRenderDispatcher dispatcher, BlockEntity blockEntity, float tickDelta) {
		Culler culler = this.astatine$culler;
		if (culler != null && culler.getClass() == FrustumCuller.class && !(blockEntity instanceof BeaconBlockEntity)) {
			int x = blockEntity.x, y = blockEntity.y, z = blockEntity.z;
			if (!((FrustumCuller) culler).isVisible(x - 1, y - 1, z - 1, x + 2, y + 2, z + 2)) return;
		}
		dispatcher.render(blockEntity, tickDelta);
	}
}
