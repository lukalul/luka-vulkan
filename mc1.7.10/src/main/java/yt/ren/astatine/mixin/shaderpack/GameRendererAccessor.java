package yt.ren.astatine.mixin.shaderpack;

import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.texture.DynamicTexture;
import net.minecraft.entity.living.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(GameRenderer.class)
public interface GameRendererAccessor {
	/** 1.7.10 takes a player here (1.8.9: any living entity). */
	@Invoker("getNightVisionScale")
	float astatine$getNightVisionScale(PlayerEntity player, float tickDelta);

	@Accessor("lightmapTexture")
	DynamicTexture astatine$lightmapTexture();

	@Accessor("thiccFog")
	boolean astatine$hasThickFog();
}
