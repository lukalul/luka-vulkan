package yt.ren.astatine.mixin.entity;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.block.entity.SkullRenderer;
import net.minecraft.client.resource.skin.SkinManager;
import net.minecraft.resource.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import yt.ren.astatine.compat.IdentityCache;
import yt.ren.astatine.compat.RigFlags;

/**
 * luka (2026-12-03, profile 131741: a lobby of armor stands wearing player heads, WornSkullLayer 8.9 % of the game
 * thread): for every head, every frame, vanilla looks the profile's textures up in SkinManager's Guava cache (and decodes
 * them again whenever its 15 s expiry has passed) and builds a new "skins/<hash>" Identifier (the hash cut out of the
 * URL each time) to find the texture by. Both answers are kept per GameProfile / texture object here; a profile without
 * a skin yet is never kept, so a skin that arrives later is still seen. RigFlags.SKULL_CACHE switches it.
 */
@Mixin(SkullRenderer.class)
public abstract class SkullCacheMixin {
	@Unique
	private static final IdentityCache<GameProfile, Map<MinecraftProfileTexture.Type, MinecraftProfileTexture>> astatine$textures = new IdentityCache<>(2048);

	@Unique
	private static final IdentityCache<MinecraftProfileTexture, Identifier> astatine$skins = new IdentityCache<>(2048);

	@Redirect(method = "render(FFFLnet/minecraft/util/math/Direction;FILcom/mojang/authlib/GameProfile;I)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/resource/skin/SkinManager;getTextures(Lcom/mojang/authlib/GameProfile;)Ljava/util/Map;"))
	private Map<MinecraftProfileTexture.Type, MinecraftProfileTexture> astatine$textures(SkinManager skins, GameProfile profile) {
		if (!RigFlags.SKULL_CACHE) return skins.getTextures(profile);
		Map<MinecraftProfileTexture.Type, MinecraftProfileTexture> known = astatine$textures.get(profile);
		if (known != null) return known;
		Map<MinecraftProfileTexture.Type, MinecraftProfileTexture> textures = skins.getTextures(profile);
		if (textures.containsKey(MinecraftProfileTexture.Type.SKIN)) astatine$textures.put(profile, textures);
		return textures;
	}

	@Redirect(method = "render(FFFLnet/minecraft/util/math/Direction;FILcom/mojang/authlib/GameProfile;I)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/resource/skin/SkinManager;register(Lcom/mojang/authlib/minecraft/MinecraftProfileTexture;Lcom/mojang/authlib/minecraft/MinecraftProfileTexture$Type;)Lnet/minecraft/resource/Identifier;"))
	private Identifier astatine$skin(SkinManager skins, MinecraftProfileTexture texture, MinecraftProfileTexture.Type type) {
		if (!RigFlags.SKULL_CACHE) return skins.register(texture, type);
		Identifier known = astatine$skins.get(texture);
		// still registered (a resource reload keeps the texture manager's entries, but be sure)
		if (known != null && Minecraft.getInstance().getTextureManager().get(known) != null) return known;
		Identifier id = skins.register(texture, type);
		astatine$skins.put(texture, id);
		return id;
	}
}
