package yt.ren.astatine.mixin.texture;

import net.minecraft.client.render.texture.Texture;
import net.minecraft.client.render.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.Unique;
import java.util.Map;
import yt.ren.astatine.Native;
import yt.ren.astatine.extension.TextureHolder;
import yt.ren.astatine.render.TextureBinding;

@Mixin(TextureManager.class)
public abstract class TextureManagerMixin {
	/*
	 * luka (2026-12-02, a minecart world: binding the minecart texture was a fifth of drawing each minecart). bind()
	 * looks the texture up in a HashMap by identifier on every call, and in a modded game that map had bins of identifiers
	 * with equal hashes (tree bins compared through OSL's equals). Callers pass the same identifier objects frame after
	 * frame (entity textures are constants), so the last answer for each object is kept in a small table checked by
	 * identity. Any register, close or reload starts the table over. ASTATINE_BIND_CACHE=off looks up every time.
	 */
	@Unique private final Object[] astatine$keys = new Object[256];
	@Unique private final Object[] astatine$values = new Object[256];
	@Unique private final int[] astatine$stamps = new int[256];
	@Unique private int astatine$stamp = 1;

	/** Asked twice for every item drawn. Other threads may ask too; the kept answers belong to the game thread alone. */
	@Redirect(method = "get", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"), require = 0)
	private Object astatine$keptTextureFor(Map<Object, Object> textures, Object id) {
		return Thread.currentThread() == this.astatine$binder ? this.astatine$keptTexture(textures, id) : textures.get(id);
	}

	@Unique private Thread astatine$binder;

	/** A delete looks the texture up itself and it may be dropped from the map right after. */
	@Inject(method = "close", at = @At("RETURN"))
	private void astatine$forgetClosed(CallbackInfo callback) {
		this.astatine$stamp++;
	}

	@Redirect(method = "bind", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"))
	private Object astatine$keptBinding(Map<Object, Object> textures, Object id) {
		if (this.astatine$binder == null) this.astatine$binder = Thread.currentThread();
		return this.astatine$keptTexture(textures, id);
	}

	@Unique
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

	@Inject(method = "register(Lnet/minecraft/resource/Identifier;Lnet/minecraft/client/render/texture/Texture;)Z", at = @At("HEAD"))
	private void astatine$forgetOnRegister(CallbackInfoReturnable<Boolean> callback) {
		this.astatine$stamp++;
	}

	@Inject(method = {"close", "reload"}, at = @At("HEAD"))
	private void astatine$forget(CallbackInfo callback) {
		this.astatine$stamp++;
	}
	@Redirect(method = "bind", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/texture/Texture;getGlId()I"))
	private int astatine$bind(Texture texture) {
		texture.getGlId();
		TextureBinding.bind(texture instanceof TextureHolder ? ((TextureHolder) texture).astatine$texture() : 0L);
		return TextureBinding.OBJECT;
	}

	@Redirect(method = "close", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/texture/Texture;getGlId()I"))
	private int astatine$close(Texture texture) {
		if (texture instanceof TextureHolder) {
			Native.textureDetach(((TextureHolder) texture).astatine$texture());
		}
		return TextureBinding.OBJECT;
	}
}
