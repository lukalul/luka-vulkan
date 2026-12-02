package yt.ren.astatine.mixin.client;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.Native;

/**
 * luka low-latency mode (2026-12-01): with the system property luka.lowLatency=true (set by luka's Performance option),
 * each pass of the game loop starts by waiting until the render thread and the GPU are done with the previous frame,
 * so input is read with no frames queued in front of it, as NVIDIA Reflex does. The property is looked at twice a
 * second, not every frame.
 */
@Mixin(Minecraft.class)
public abstract class LowLatencyMixin {
	@Unique private static boolean astatine$lowLatency;
	@Unique private static long astatine$checkedAt;

	@Inject(method = "runGame", at = @At("HEAD"))
	private void astatine$latencyWait(CallbackInfo callback) {
		long now = System.nanoTime();
		if (now - astatine$checkedAt > 500_000_000L) {
			astatine$checkedAt = now;
			astatine$lowLatency = Boolean.getBoolean("luka.lowLatency");
		}
		if (astatine$lowLatency) Native.latencyWait();
	}
}
