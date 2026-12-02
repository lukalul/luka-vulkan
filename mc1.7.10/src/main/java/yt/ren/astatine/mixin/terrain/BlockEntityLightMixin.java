package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.extension.TickLight;

/**
 * luka (2026-12-02, as on 1.8.9): a block entity's light is read once per world tick and kept for the frames in between,
 * instead of asking the world every frame. ASTATINE_TICK_LIGHT=off reads it every frame again.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityLightMixin {
	@Unique private BlockEntity astatine$drawing;

	@Inject(method = "render(Lnet/minecraft/block/entity/BlockEntity;F)V", at = @At("HEAD"))
	private void astatine$remember(BlockEntity blockEntity, float tickDelta, CallbackInfo callback) {
		this.astatine$drawing = blockEntity;
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/BlockEntity;F)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/World;getLightColor(IIII)I"))
	private int astatine$tickLight(World world, int x, int y, int z, int minBlockLight) {
		BlockEntity blockEntity = this.astatine$drawing;
		this.astatine$drawing = null;
		if (!yt.ren.astatine.compat.RigFlags.TICK_LIGHT || !(blockEntity instanceof TickLight) || minBlockLight != 0) return world.getLightColor(x, y, z, minBlockLight);
		TickLight kept = (TickLight) blockEntity;
		long tick = world.getTime();
		if (kept.astatine$lightTick() == tick) return kept.astatine$light();
		int light = world.getLightColor(x, y, z, minBlockLight);
		kept.astatine$light(light, tick);
		return light;
	}
}
