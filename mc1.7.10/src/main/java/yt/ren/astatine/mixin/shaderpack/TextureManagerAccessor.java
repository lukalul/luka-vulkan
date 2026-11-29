package yt.ren.astatine.mixin.shaderpack;

import java.util.Map;
import net.minecraft.client.render.texture.Texture;
import net.minecraft.client.render.texture.TextureManager;
import net.minecraft.client.resource.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TextureManager.class)
public interface TextureManagerAccessor {
	@Accessor("textures")
	Map<Identifier, Texture> astatine$textures();
}
