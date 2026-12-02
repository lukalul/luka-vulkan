package yt.ren.astatine.mixin.texture;

import java.util.Map;
import net.minecraft.client.render.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * luka (2026-12-02, as on 1.8.9's TextureManagerMixin): bind() looked its texture up in a HashMap by identifier on every
 * call; the last answer for each identifier object is kept in a small identity table, reset on any register, close or
 * reload. ASTATINE_BIND_CACHE=off looks up every time.
 */
@Mixin(TextureManager.class)
public abstract class TextureBindCacheMixin {
	@Unique private final Object[] astatine$keys = new Object[256];
	@Unique private final Object[] astatine$values = new Object[256];
	@Unique private final int[] astatine$stamps = new int[256];
	@Unique private int astatine$stamp = 1;

	@Redirect(method = "bind", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"))
	private Object astatine$keptTexture(Map<Object, Object> textures, Object id) {
		if (!yt.ren.astatine.compat.RigFlags.BIND_CACHE || id == null) return textures.get(id);
		int slot = System.identityHashCode(id) & 255;
		if (this.astatine$keys[slot] == id && this.astatine$stamps[slot] == this.astatine$stamp) return this.astatine$values[slot];
		Object texture = textures.get(id);
		if (texture != null) {
			this.astatine$keys[slot] = id;
			this.astatine$values[slot] = texture;
			this.astatine$stamps[slot] = this.astatine$stamp;
		}
		return texture;
	}

	@Inject(method = "register(Lnet/minecraft/client/resource/Identifier;Lnet/minecraft/client/render/texture/Texture;)Z", at = @At("HEAD"))
	private void astatine$forgetOnRegister(CallbackInfoReturnable<Boolean> callback) {
		this.astatine$stamp++;
	}

	@Inject(method = {"close", "reload"}, at = @At("HEAD"))
	private void astatine$forget(CallbackInfo callback) {
		this.astatine$stamp++;
	}
}
