package yt.ren.astatine.mixin.terrain;

import net.minecraft.client.network.handler.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.SignUpdateS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.terrain.SignBake;
import yt.ren.astatine.terrain.TerrainRenderer;

/**
 * luka (2026-12-02): a sign's words can be part of its section's mesh (SignBake), and 1.7.10 sends sign text in its own
 * packet after the chunk, without a block change: the section is built again when the text arrives.
 */
@Mixin(ClientPlayNetworkHandler.class)
public abstract class SignUpdateRebuildMixin {
	@Inject(method = "handleSignBlockEntityUpdate", at = @At("TAIL"))
	private void astatine$rebuild(SignUpdateS2CPacket packet, CallbackInfo callback) {
		if (!SignBake.active()) return;
		int x = packet.getX(), y = packet.getY(), z = packet.getZ();
		TerrainRenderer.markDirty(x, y, z, x, y, z, false);
	}
}
