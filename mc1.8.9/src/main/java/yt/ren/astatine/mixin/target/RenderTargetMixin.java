package yt.ren.astatine.mixin.target;

import java.nio.ByteBuffer;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.Tesselator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.Native;
import yt.ren.astatine.extension.FramebufferHolder;
import yt.ren.astatine.compat.DeferredScreenshot;
import yt.ren.astatine.render.GL;
import yt.ren.astatine.render.TextureBinding;

// luka: this file went missing from the source tree. Recovered on 2026-11-18 from the 2026-11-14 build's sources jar
// (build/libs/astatine-0.1.0+mc1.8.9-sources.jar, remapped to intermediary), with the class names mapped back.
@Mixin(RenderTarget.class)
public abstract class RenderTargetMixin implements FramebufferHolder {
	@Shadow
	public int width;

	@Shadow
	public int height;

	@Shadow
	public boolean useDepth;

	@Shadow
	public int frameBufferId;

	@Shadow
	public int colorTextureId;

	@Shadow
	public int viewWidth;

	@Shadow
	public int viewHeight;

	@Unique
	private boolean astatine$opaqueDraw;

	@Unique
	private int astatine$drawWidth;

	@Unique
	private int astatine$drawHeight;

	@Unique
	private long astatine$framebuffer;

	// luka: inside draw(), before the picture's texture is bound for the full-window quad
	@Unique
	private boolean astatine$inDraw;

	@Unique
	private boolean astatine$blitted;

	@Override
	public long astatine$framebuffer() {
		return this.astatine$framebuffer;
	}

	@Override
	public void astatine$framebuffer(long framebuffer) {
		this.astatine$framebuffer = framebuffer;
	}

	@Redirect(method = "createBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;genFramebuffers()I"))
	private int astatine$create() {
		this.astatine$framebuffer = Native.framebufferCreate(this.width, this.height, this.useDepth);
		// luka: a unique id per target, so mods that save and restore "the bound framebuffer" get the right one back
		return yt.ren.astatine.compat.GLCompat.registerFramebuffer(this.astatine$framebuffer);
	}

	// luka: other mods show a target by binding its colorTextureId (a HUD or chat cache, say). That name came from
	// glGenTextures and never got storage, so it would sample the white fallback: point it at this target's image.
	@Inject(method = "createBuffers", at = @At("TAIL"))
	private void astatine$shareColorTexture(CallbackInfo callback) {
		if (this.colorTextureId > 0 && this.astatine$framebuffer != 0L) {
			yt.ren.astatine.compat.GLCompat.adoptFramebufferTexture(this.colorTextureId, this.astatine$framebuffer);
		}
	}

	@Redirect(method = "createBuffers", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glTexImage2D(IIIIIIIILjava/nio/ByteBuffer;)V"))
	private void astatine$storage(int target, int level, int internalFormat, int width, int height, int border, int format, int type, ByteBuffer pixels) {
	}

	@Redirect(method = "createBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;genRenderbuffers()I"))
	private int astatine$genRenderbuffers() {
		return 1;
	}

	@Redirect(method = "createBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;bindRenderbuffer(II)V"))
	private void astatine$bindRenderbuffer(int target, int renderbuffer) {
	}

	@Redirect(method = "createBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;renderbufferStorage(IIII)V"))
	private void astatine$renderbufferStorage(int target, int format, int width, int height) {
	}

	@Redirect(method = "createBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;framebufferRenderbuffer(IIII)V"))
	private void astatine$framebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer) {
	}

	@Redirect(method = "createBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;framebufferTexture2D(IIIII)V"))
	private void astatine$framebufferTexture(int target, int attachment, int textureTarget, int texture, int level) {
	}

	@Redirect(method = "checkStatus", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;checkFramebufferStatus(I)I"))
	private int astatine$status(int target) {
		return GLX.GL_FRAMEBUFFER_COMPLETE;
	}

	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;bindFramebuffer(II)V"))
	private void astatine$bindFramebuffer(int target, int framebuffer) {
		if (framebuffer == this.frameBufferId && framebuffer > 0 && this.astatine$framebuffer != 0L) {
			GL.bindFramebuffer(this.astatine$framebuffer);
		} else {
			GL.bindFramebuffer(0L);
		}
	}

	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GlStateManager;bindTexture(I)V"))
	private void astatine$bindTexture(int texture) {
		if (texture == this.colorTextureId && texture > 0 && this.astatine$framebuffer != 0L) {
			if (this.astatine$inDraw) {
				// luka: the copy to the window needs no texture. Binding it would count as reading the picture, which
				// stops the renderer from drawing the game straight into the window.
				this.astatine$inDraw = false;
				if (this.astatine$opaqueDraw && !"true".equals(System.getProperty("luka.fxaa"))
					&& Native.framebufferBlit(this.astatine$framebuffer, this.astatine$drawWidth, this.astatine$drawHeight)) {
					this.astatine$blitted = true;
					return;
				}
			}
			TextureBinding.bind(Native.framebufferTexture(this.astatine$framebuffer));
		} else {
			GlStateManager.bindTexture(texture);
		}
	}

	@Inject(method = "draw(IIZ)V", at = @At("HEAD"))
	private void astatine$beginDraw(int width, int height, boolean disableBlend, CallbackInfo callback) {
		this.astatine$opaqueDraw = disableBlend && this.viewWidth == this.width && this.viewHeight == this.height;
		this.astatine$drawWidth = width;
		this.astatine$drawHeight = height;
		if (this.astatine$opaqueDraw) DeferredScreenshot.frameDrawn((RenderTarget) (Object) this);
		this.astatine$blitted = false;
		this.astatine$inDraw = true;
	}

	@Inject(method = "draw(IIZ)V", at = @At("RETURN"))
	private void astatine$endDraw(int width, int height, boolean disableBlend, CallbackInfo callback) {
		this.astatine$inDraw = false;
		this.astatine$blitted = false;
	}

	@Redirect(method = "draw(IIZ)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/vertex/Tesselator;end()V"))
	private void astatine$blit(Tesselator tesselator) {
		if (this.astatine$blitted) {
			this.astatine$blitted = false;
			BufferBuilder builder = tesselator.getBuffer();
			builder.end();
			builder.clear();
			return;
		}
		if (this.astatine$opaqueDraw && this.astatine$framebuffer != 0L && "true".equals(System.getProperty("luka.fxaa"))) {
			// the plain copy cannot filter, so this frame goes to the screen through the shader
			GL.program(3);
			GL.programParameters(7.0F, this.viewWidth, this.viewHeight);
			tesselator.end();
			GL.program(0);
			return;
		}
		if (this.astatine$opaqueDraw && this.astatine$framebuffer != 0L
			&& Native.framebufferBlit(this.astatine$framebuffer, this.astatine$drawWidth, this.astatine$drawHeight)) {
			BufferBuilder builder = tesselator.getBuffer();
			builder.end();
			builder.clear();
			return;
		}
		tesselator.end();
	}

	@Redirect(method = "destroyBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;deleteRenderbuffers(I)V"))
	private void astatine$deleteRenderbuffers(int renderbuffer) {
	}

	@Redirect(method = "destroyBuffers", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/GLX;deleteFramebuffers(I)V"))
	private void astatine$deleteFramebuffers(int framebuffer) {
		if (this.astatine$framebuffer != 0L) {
			yt.ren.astatine.compat.GLCompat.framebufferReleased(this.astatine$framebuffer);
			yt.ren.astatine.backend.MainTarget.released(this.astatine$framebuffer);
			Native.framebufferRelease(this.astatine$framebuffer);
			this.astatine$framebuffer = 0L;
		}
	}
}
