package yt.ren.astatine.mixin.terrain;

import net.minecraft.block.Block;
import net.minecraft.client.render.block.BlockRenderer;
import net.minecraft.client.render.texture.Sprite;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.world.WorldView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import yt.ren.astatine.terrain.ConnectedTextures;
import yt.ren.astatine.terrain.CtmFlat;
import yt.ren.astatine.terrain.async.CaptureSink;
import yt.ren.astatine.terrain.async.MeshThread;

/** Connected textures for panes, bars, plants, ladders, vines, rails and lily pads, see {@link CtmFlat}. */
@Mixin(BlockRenderer.class)
public abstract class BlockRendererFlatCtmMixin {
	@Shadow private Sprite forcedSprite;
	@Shadow public WorldView world;
	@Unique private int astatine$flatFrom = -1;

	@Unique
	private static CaptureSink.Holder astatine$holder() {
		Thread thread = Thread.currentThread();
		return (CaptureSink.Holder) (thread instanceof MeshThread worker ? worker.astatine$tesselator() : Tesselator.INSTANCE);
	}

	@Inject(method = "tesselateInWorld(Lnet/minecraft/block/Block;III)Z", at = @At("HEAD"), require = 0)
	private void astatine$beginFlat(Block block, int x, int y, int z, CallbackInfoReturnable<Boolean> callback) {
		this.astatine$flatFrom = -1;
		if (!ConnectedTextures.loaded || !ConnectedTextures.enabled || this.forcedSprite != null) return;
		switch (block.getRenderType()) {
			// cross, crops, ladder, rail, pane or bars, vine, lily pad, stained pane
			case 1, 6, 8, 9, 18, 20, 23, 41 -> this.astatine$flatFrom = astatine$holder().astatine$index();
			default -> { }
		}
	}

	@Inject(method = "tesselateInWorld(Lnet/minecraft/block/Block;III)Z", at = @At("RETURN"), require = 0)
	private void astatine$endFlat(Block block, int x, int y, int z, CallbackInfoReturnable<Boolean> callback) {
		int from = this.astatine$flatFrom;
		if (from < 0) return;
		this.astatine$flatFrom = -1;
		CaptureSink.Holder holder = astatine$holder();
		int to = holder.astatine$index();
		// fewer ints than before: the buffer was handed on in the middle of the block, which then keeps its own texture
		if (to > from) CtmFlat.apply(block, this.world, x, y, z, holder.astatine$vertices(), from, to);
	}
}
