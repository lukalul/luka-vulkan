package yt.ren.astatine.mixin.shaderpack;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.minecraft.client.render.entity.ItemRenderer;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.shaderpack.DrawIds;
import yt.ren.astatine.shaderpack.Shaderpacks;

/**
 * The item id of dropped items (1.7.10's entity item renderer, also item frames).
 *
 * <p>luka: the glint of a dropped flat item is inline in the private render(ItemEntity, Sprite, ...) (once per copy in
 * the stack, fancy graphics only). It draws with gbuffers_armor_glint: begun where the glint texture is read, ended at
 * the block's closing glDepthFunc(GL_LEQUAL), before the next copy, and again when the item ends. The GUI glint
 * (renderGuiItemWithEnchantmentGlint) is drawn outside the world pass and needs nothing.
 */
@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
	private static final String RENDER_SPRITE =
		"render(Lnet/minecraft/entity/ItemEntity;Lnet/minecraft/client/render/texture/Sprite;IFFFF)V";

	@Inject(method = "render(Lnet/minecraft/entity/ItemEntity;DDDFF)V", at = @At("HEAD"))
	private void astatine$beginItem(ItemEntity entity, double x, double y, double z, float yaw, float tickDelta, CallbackInfo callback) {
		if (Shaderpacks.isWorldActive()) {
			DrawIds.setItem(DrawIds.itemId(entity.getItem()));
		}
	}

	@Inject(
		method = RENDER_SPRITE,
		at = @At(value = "FIELD", opcode = Opcodes.GETSTATIC,
			target = "Lnet/minecraft/client/render/entity/ItemRenderer;ENCHANTMENT_GLINT_LOCATION:Lnet/minecraft/client/resource/Identifier;")
	)
	private void astatine$beginGlint(CallbackInfo callback) {
		Shaderpacks.beginGlint();
	}

	@WrapOperation(method = RENDER_SPRITE, at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glDepthFunc(I)V"))
	private void astatine$endGlint(int func, Operation<Void> original) {
		original.call(func);

		if (func == 515) { // GL_LEQUAL: the end of the glint block
			Shaderpacks.endSpecial(ProgramId.ArmorGlint);
		}
	}

	@Inject(method = "render(Lnet/minecraft/entity/ItemEntity;DDDFF)V", at = @At("RETURN"))
	private void astatine$endItem(ItemEntity entity, double x, double y, double z, float yaw, float tickDelta, CallbackInfo callback) {
		Shaderpacks.endSpecial(ProgramId.ArmorGlint);

		if (Shaderpacks.isWorldActive()) {
			DrawIds.setItem(-1);
		}
	}

	/** luka: no glint in the shadow map (Shaderpacks.skipInShadow). */
	@WrapOperation(method = RENDER_SPRITE, at = @At(value = "INVOKE", target = "Lnet/minecraft/item/ItemStack;hasEnchantmentGlint()Z"))
	private boolean astatine$noShadowGlint(ItemStack stack, Operation<Boolean> original) {
		return !Shaderpacks.skipInShadow() && original.call(stack);
	}
}
