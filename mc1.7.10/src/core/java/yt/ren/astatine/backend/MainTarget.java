package yt.ren.astatine.backend;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import yt.ren.astatine.compat.GLCompat;

public final class MainTarget {
	private static final RenderTarget TARGET = new RenderTarget();
	private static long framebuffer;
	private static AstatineTextureView colorView;
	private static GpuTexture depth;
	private static GpuTextureView depthView;
	private static boolean general;

	private MainTarget() {
	}

	/**
	 * luka: lets go of the wrapped picture and of the pack's depth picture (a shader pack was switched off); the next
	 * get() makes them again. Closing only hands them to the renderer, which frees them once the GPU is done with the
	 * frames that used them.
	 */
	public static void forget() {
		if (general && framebuffer != 0L) {
			endAccess(); // a pack that failed in the middle of its last pass: the game draws into the picture again
		}

		general = false;
		framebuffer = 0L;

		if (colorView != null) {
			colorView.close();
			colorView = null;
		}

		if (depthView != null) {
			depthView.close();
			depth.close();
			depthView = null;
			depth = null;
		}
	}

	public static RenderTarget get() {
		// 1.7.10: the game's render target reaches the renderer through GLCompat's framebuffer ids
		long current = GLCompat.framebufferHandle(Minecraft.getInstance().getRenderTarget().frameBufferId);

		if (current != framebuffer || colorView == null) {
			framebuffer = current;

			if (colorView != null) {
				colorView.close();
			}

			colorView = AstatineTextureView.wrap(BackendNatives.framebufferColorView(current),
				GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST,
				"Minecraft main color");
			int width = colorView.getWidth(0);
			int height = colorView.getHeight(0);

			if (depthView != null) {
				depthView.close();
				depth.close();
			}

			var device = RenderSystem.getDevice();
			depth = device.createTexture("Iris main depth",
				GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST,
				GpuFormat.D32_FLOAT, width, height, 1, 1);
			depthView = device.createTextureView(depth);
			general = false;
			TARGET.update(width, height, colorView.texture(), colorView, depth, depthView);
		}

		return TARGET;
	}

	/**
	 * luka: the game's framebuffer is about to be freed (a resize). A new one can come back at the same address, so
	 * forget it here or get() would keep handing out views of the freed image.
	 */
	public static void released(long released) {
		if (released != 0L && released == framebuffer) {
			framebuffer = 0L;
		}
	}

	public static GpuTexture colorTexture() {
		return get().getColorTexture();
	}

	/**
	 * luka: copies the pack's depth (depthtex0, written by the world and the hand) into the game framebuffer's depth, so
	 * draws after the pack's final pass (name tags) are hidden behind blocks as without a pack. False when it could not.
	 */
	public static boolean copyDepthToGame() {
		get();
		return depth instanceof AstatineTexture texture && BackendNatives.copyDepthToFramebuffer(texture.handle(), framebuffer);
	}

	public static void beginAccess() {
		get();

		if (!general) {
			BackendNatives.mainTargetAccess(colorView.texture().handle(), true);
			general = true;
		}
	}

	public static void endAccess() {
		if (general) {
			BackendNatives.mainTargetAccess(colorView.texture().handle(), false);
			general = false;
		}
	}
}
