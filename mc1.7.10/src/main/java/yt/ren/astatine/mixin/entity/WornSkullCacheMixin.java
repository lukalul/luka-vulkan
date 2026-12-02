package yt.ren.astatine.mixin.entity;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.render.entity.PlayerRenderer;
import net.minecraft.client.render.entity.UndeadMobRenderer;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.unmapped.C_07353186;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import yt.ren.astatine.compat.IdentityCache;
import yt.ren.astatine.compat.RigFlags;

/**
 * luka (2026-12-03, as on 1.8.9, see SkullCacheMixin): a player or zombie wearing a player head read its owner from the
 * item's NBT every frame (C_07353186.m_90160820 = NBTUtil.readGameProfile). The profile is kept per SkullOwner compound
 * object. A string owner (new GameProfile per frame in vanilla) is left as it is.
 */
@Mixin({PlayerRenderer.class, UndeadMobRenderer.class})
public abstract class WornSkullCacheMixin {
	@Unique
	private static final IdentityCache<NbtCompound, GameProfile> astatine$profiles = new IdentityCache<>(2048);

	@Redirect(method = "renderMore", at = @At(value = "INVOKE", target = "Lnet/minecraft/unmapped/C_07353186;m_90160820(Lnet/minecraft/nbt/NbtCompound;)Lcom/mojang/authlib/GameProfile;"))
	private GameProfile astatine$profile(NbtCompound owner) {
		if (!RigFlags.SKULL_CACHE) return C_07353186.m_90160820(owner);
		GameProfile known = astatine$profiles.get(owner);
		if (known != null) return known;
		GameProfile profile = C_07353186.m_90160820(owner);
		if (profile != null) astatine$profiles.put(owner, profile);
		return profile;
	}
}
