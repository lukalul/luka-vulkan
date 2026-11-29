package yt.ren.astatine.mixin.shaderpack;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.shaderpack.DrawIds;
import yt.ren.astatine.shaderpack.Shaderpacks;

/** 1.7.10's render(BlockEntity, x, y, z, tickDelta) has no destroy progress argument. */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
	@Inject(method = "render(Lnet/minecraft/block/entity/BlockEntity;DDDF)V", at = @At("HEAD"))
	private void astatine$beginBlockEntity(BlockEntity blockEntity, double x, double y, double z, float tickDelta, CallbackInfo callback) {
		if (Shaderpacks.isWorldActive()) {
			DrawIds.setBlockEntity(DrawIds.blockEntityId(blockEntity));
		}
	}

	@Inject(method = "render(Lnet/minecraft/block/entity/BlockEntity;DDDF)V", at = @At("RETURN"))
	private void astatine$endBlockEntity(BlockEntity blockEntity, double x, double y, double z, float tickDelta, CallbackInfo callback) {
		if (Shaderpacks.isWorldActive()) {
			DrawIds.setBlockEntity(-1);
		}
	}
}
