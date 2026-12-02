package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.SkullBlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.terrain.SkullBake;

/**
 * luka: a skull's type, angle and owner arrive in their own packet, often after its section was meshed, and the game never
 * redraws the block for it (skulls used to be drawn every frame). Baked skulls are in the section's mesh, so it is redone.
 */
@Mixin(SkullBlockEntity.class)
public abstract class SkullBlockEntityMixin {
	@Inject(method = "readNbt", at = @At("TAIL"), require = 0)
	private void astatine$rebake(NbtCompound nbt, CallbackInfo callback) {
		if (!SkullBake.active()) return;
		BlockEntity self = (BlockEntity) (Object) this;
		World world = self.getWorld();
		if (world != null && world.isMultiplayer) world.notifyRegionChanged(self.x, self.y, self.z, self.x, self.y, self.z);
	}
}
