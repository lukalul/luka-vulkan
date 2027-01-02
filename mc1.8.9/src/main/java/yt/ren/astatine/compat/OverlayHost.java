package yt.ren.astatine.compat;

import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import net.minecraft.client.render.vertex.Tesselator;
import yt.ren.astatine.Native;
import yt.ren.astatine.render.GL;

/**
 * luka: lays the picture an OpenGL overlay program drew over the game. The native side owns the OpenGL context and the
 * shared images; this only draws the full-window quad that samples the newest one.
 */
public final class OverlayHost {
	private static final int CURRENT_BIT = 0x1;
	private static final int POLYGON_BIT = 0x8;
	private static final int DEPTH_BUFFER_BIT = 0x100;
	private static final int VIEWPORT_BIT = 0x800;
	private static final int COLOR_BUFFER_BIT = 0x4000;
	private static final int TEXTURE_BIT = 0x40000;
	private static final int MASK = CURRENT_BIT | POLYGON_BIT | DEPTH_BUFFER_BIT | VIEWPORT_BIT | COLOR_BUFFER_BIT | TEXTURE_BIT;

	private static final int GL_DEPTH_TEST = 0x0B71;
	private static final int GL_LIGHTING = 0x0B50;
	private static final int GL_ALPHA_TEST = 0x3000;
	private static final int GL_FOG = 0x0B60;
	private static final int GL_CULL_FACE = 0x0B44;
	private static final int GL_BLEND = 0x0BE2;
	private static final int GL_TEXTURE_2D = 0x0DE1;
	private static final int GL_ONE = 1;
	private static final int GL_ONE_MINUS_SRC_ALPHA = 0x0303;
	private static final int GL_PROJECTION = 0x1701;
	private static final int GL_MODELVIEW = 0x1700;
	private static final int GL_QUADS = 7;
	private static final int GL_TEXTURE_MIN_FILTER = 0x2801;
	private static final int GL_TEXTURE_MAG_FILTER = 0x2800;
	private static final int GL_NEAREST = 0x2600;


	private OverlayHost() {
	}

	/** Called from swapBuffers before Native.present, on the game thread. */
	public static void frame(long window, int width, int height) {
		backdrop(width, height);
		int index = Native.overlayFrame(window, width, height);
		if (index < 0) return;
		long texture = Native.overlayTexture(index);
		if (texture == 0L) return;
		draw(texture, width, height);
	}

	/** While the program's menu covers the window: the game's picture, for what the menu blurs behind itself. */
	private static void backdrop(int width, int height) {
		long texture = Native.overlayBackdrop(width, height);
		if (texture != 0L) copyWindow(texture, width, height);
	}

	/** What the window holds so far, into a texture of its size. */
	private static void copyWindow(long texture, int width, int height) {
		long savedFramebuffer = GL.framebufferValue();
		GL.pushAttributes(TEXTURE_BIT);
		GL.bindFramebuffer(0L);
		GL.activeTexture(0);
		GL.bindTexture(texture);
		Native.copyFromTarget(0, 0, 0, 0, 0, width, height);
		GL.bindFramebuffer(savedFramebuffer);
		GL.popAttributes();
	}

	/** For tests (-Dastatine.overlayShot=file): one picture of the window with the overlay on it. */
	private static void save(String file, int width, int height) {
		long texture = Native.textureCreate();
		try {
			Native.textureAllocate(texture, width, height);
			copyWindow(texture, width, height);
			java.nio.ByteBuffer pixels = java.nio.ByteBuffer.allocateDirect(width * height * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
			Native.readTexture(texture, yt.ren.astatine.memory.Memory.INSTANCE.address(pixels));
			java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
			for (int y = 0; y < height; y++)
				for (int x = 0; x < width; x++) image.setRGB(x, height - 1 - y, pixels.getInt((y * width + x) * 4));
			javax.imageio.ImageIO.write(image, "png", new java.io.File(file));
		} catch (Exception e) {
			System.out.println("[overlay] shot not saved: " + e);
		} finally {
			Native.textureDetach(texture);
		}
	}

	private static void draw(long texture, int width, int height) {
		int savedMatrixMode = GL.matrixModeValue();
		long savedFramebuffer = GL.framebufferValue();
		GL.pushAttributes(MASK);
		GL.matrixMode(GL_PROJECTION);
		GL.pushMatrix();
		GL.matrixMode(GL_MODELVIEW);
		GL.pushMatrix();

		GL.bindFramebuffer(0L);
		drawQuad(texture, width, height);

		String shot = System.getProperty("astatine.overlayShot");
		if (shot != null) {
			System.clearProperty("astatine.overlayShot");
			save(shot, width, height);
		}

		GL.bindFramebuffer(savedFramebuffer);
		GL.matrixMode(GL_PROJECTION);
		GL.popMatrix();
		GL.matrixMode(GL_MODELVIEW);
		GL.popMatrix();
		GL.matrixMode(savedMatrixMode);
		GL.popAttributes();
	}

	private static void drawQuad(long texture, int width, int height) {
		GL.colorMask(true, true, true, true);
		GL.disable(GL_DEPTH_TEST);
		GL.depthMask(false);
		GL.matrixMode(GL_PROJECTION);
		GL.loadIdentity();
		GL.ortho(0f, width, height, 0f, 1000f, 3000f);
		GL.matrixMode(GL_MODELVIEW);
		GL.loadIdentity();
		GL.translate(0f, 0f, -2000f);
		GL.viewport(0, 0, width, height);
		GL.enable(GL_TEXTURE_2D);
		GL.disable(GL_LIGHTING);
		GL.disable(GL_ALPHA_TEST);
		GL.disable(GL_FOG);
		GL.disable(GL_CULL_FACE);
		GL.enable(GL_BLEND);
		GL.blendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
		GL.color(1f, 1f, 1f, 1f);
		GL.activeTexture(0);
		GL.bindTexture(texture);
		GL.textureParameter(GL_TEXTURE_MIN_FILTER, GL_NEAREST);
		GL.textureParameter(GL_TEXTURE_MAG_FILTER, GL_NEAREST);
		BufferBuilder buffer = Tesselator.getInstance().getBuffer();
		buffer.begin(GL_QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
		buffer.vertex(0, height, 0).texture(0, 0).color(255, 255, 255, 255).nextVertex();
		buffer.vertex(width, height, 0).texture(1, 0).color(255, 255, 255, 255).nextVertex();
		buffer.vertex(width, 0, 0).texture(1, 1).color(255, 255, 255, 255).nextVertex();
		buffer.vertex(0, 0, 0).texture(0, 1).color(255, 255, 255, 255).nextVertex();
		Tesselator.getInstance().end();
	}
}
