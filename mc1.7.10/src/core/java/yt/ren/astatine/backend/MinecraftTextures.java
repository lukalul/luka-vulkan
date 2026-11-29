package yt.ren.astatine.backend;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.texture.SimpleTexture;
import net.minecraft.client.render.texture.Texture;
import net.minecraft.client.render.texture.TextureAtlas;
import net.minecraft.client.render.texture.TextureManager;
import net.minecraft.client.resource.Identifier;
import yt.ren.astatine.compat.TextureNames;

public final class MinecraftTextures {
	private MinecraftTextures() {
	}

	public static long handle(Texture texture) {
		// 1.7.10: a texture is its GL name, which GLCompat maps to the renderer's texture
		if (texture == null) {
			return 0L;
		}

		return TextureNames.peek(texture.getGlId());

	}

	public static GpuTextureView view(Texture texture) {
		return MinecraftTextureViews.view(handle(texture));
	}

	public static GpuTextureView blockAtlas() {
		return view(Minecraft.getInstance().getTextureManager().get(TextureAtlas.BLOCKS_LOCATION));
	}

	public static Texture load(Identifier location) {
		TextureManager textures = Minecraft.getInstance().getTextureManager();
		Texture texture = textures.get(location);

		if (texture == null) {
			texture = new SimpleTexture(location);
			textures.register(location, texture);
		}

		return texture;
	}
}
