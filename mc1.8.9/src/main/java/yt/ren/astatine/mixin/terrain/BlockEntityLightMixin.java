package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.extension.TickLight;

/**
 * luka (2026-12-02, owner's lobby: sign walls were half the game thread, a sixth of it reading light). Every block
 * entity drawn asked the world for its light every frame: chunk lookup, sky and block light, neighbours for non-full
 * blocks. Light only changes when the world ticks, so each block entity now reads it once per world tick and keeps the
 * value for the frames in between (a light change shows within the same tick, as before, at most 50 ms later).
 * ASTATINE_TICK_LIGHT=off reads it every frame again.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityLightMixin {
	@Unique private BlockEntity astatine$drawing;

	@Inject(method = "render(Lnet/minecraft/block/entity/BlockEntity;FI)V", at = @At("HEAD"))
	private void astatine$remember(BlockEntity blockEntity, float tickDelta, int destroyStage, CallbackInfo callback) {
		this.astatine$drawing = blockEntity;
	}

	@Redirect(method = "render(Lnet/minecraft/block/entity/BlockEntity;FI)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/World;getLightColor(Lnet/minecraft/util/math/BlockPos;I)I"))
	private int astatine$tickLight(World world, BlockPos pos, int minBlockLight) {
		BlockEntity blockEntity = this.astatine$drawing;
		this.astatine$drawing = null;
		if (!yt.ren.astatine.compat.RigFlags.TICK_LIGHT || !(blockEntity instanceof TickLight) || minBlockLight != 0) return world.getLightColor(pos, minBlockLight);
		TickLight kept = (TickLight) blockEntity;
		long tick = world.getTime();
		if (kept.astatine$lightTick() == tick) return kept.astatine$light();
		int light = world.getLightColor(pos, minBlockLight);
		kept.astatine$light(light, tick);
		return light;
	}
}
