package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.SkullBlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.terrain.BakedBlockEntities;

/**
 * luka: a skull's type, angle and owner arrive in their own packet after the chunk, often after its section was built,
 * and the game never redraws a skull's block for it (skulls used to be drawn every frame). Baked skulls are part of the
 * section, so the section is rebuilt when that data comes in.
 */
@Mixin(SkullBlockEntity.class)
public abstract class SkullBlockEntityMixin {
	@Inject(method = "readNbt", at = @At("TAIL"), require = 0)
	private void astatine$rebake(NbtCompound nbt, CallbackInfo callback) {
		if (!BakedBlockEntities.active()) return;
		BlockEntity self = (BlockEntity) (Object) this;
		World world = self.getWorld();
		if (world != null && world.isClient) world.notifyRegionChanged(self.getPos(), self.getPos());
	}
}
