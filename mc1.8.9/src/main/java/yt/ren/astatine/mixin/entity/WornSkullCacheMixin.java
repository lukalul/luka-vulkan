package yt.ren.astatine.mixin.entity;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.render.entity.layer.WornSkullLayer;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtUtils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import yt.ren.astatine.compat.IdentityCache;
import yt.ren.astatine.compat.RigFlags;

/**
 * luka (2026-12-03, profile 131741, see SkullCacheMixin): a worn player head read its owner from the item's NBT every
 * frame (NbtUtils.readProfile: UUID parsing, a new GameProfile and property map with the texture strings). The profile is
 * kept per SkullOwner compound object: a changed head comes as a new item stack with new NBT. Keeping the same profile
 * object also lets SkullCacheMixin's per-profile cache hit.
 */
@Mixin(WornSkullLayer.class)
public abstract class WornSkullCacheMixin {
	@Unique
	private static final IdentityCache<NbtCompound, GameProfile> astatine$profiles = new IdentityCache<>(2048);

	@Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/nbt/NbtUtils;readProfile(Lnet/minecraft/nbt/NbtCompound;)Lcom/mojang/authlib/GameProfile;"))
	private GameProfile astatine$profile(NbtCompound owner) {
		if (!RigFlags.SKULL_CACHE) return NbtUtils.readProfile(owner);
		GameProfile known = astatine$profiles.get(owner);
		if (known != null) return known;
		GameProfile profile = NbtUtils.readProfile(owner);
		if (profile != null) astatine$profiles.put(owner, profile);
		return profile;
	}
}
