package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.MovingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.terrain.PistonGhosts;

/** luka: the end of a piston move hands the block to {@link PistonGhosts} until its section is rebuilt. */
@Mixin(MovingBlockEntity.class)
public abstract class MovingBlockEntityMixin {
	@Inject(method = {"tick", "finish"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/World;setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/BlockState;I)Z",
		shift = At.Shift.AFTER), require = 0)
	private void astatine$finished(CallbackInfo callback) {
		BlockEntity self = (BlockEntity) (Object) this;
		PistonGhosts.finished(self.getWorld(), self.getPos());
	}
}
