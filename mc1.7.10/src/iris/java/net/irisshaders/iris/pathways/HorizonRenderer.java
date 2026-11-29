package net.irisshaders.iris.pathways;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.vertex.Tesselator;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;

/**
 * Renders the sky horizon. Vanilla Minecraft simply uses the "clear color" for its horizon, and then draws a plane
 * above the player. This class extends the sky rendering so that an inverted octagonal cone is drawn around the player instead,
 * allowing shaders to perform more advanced sky rendering.
 * <p>
 * However, the horizon rendering is designed so that when sky shaders are not being used, it looks almost exactly the
 * same as vanilla sky rendering, except a few almost entirely imperceptible differences where the walls
 * of the inverted octagonal cone intersect the top plane.
 */
public class HorizonRenderer {
	/**
	 * The Y coordinate of the top skybox plane. Acts as the upper bound for the horizon cone, since the cone lies
	 * between the bottom and top skybox planes.
	 */
	private static final float TOP = 16.0F;

	/**
	 * The Y coordinate of the bottom skybox plane. Acts as the lower bound for the horizon cone, since the cone lies
	 * between the bottom and top skybox planes.
	 */
	private static final float BOTTOM = -16.0F;

	private int currentRenderDistance;

	public HorizonRenderer() {
		currentRenderDistance = Minecraft.getInstance().options.viewDistance;
	}

	// luka (1.7.10): the Tesselator takes the vertices directly (no BufferBuilder / vertex formats)
	private void buildHorizon(int radius, Tesselator consumer) {
		if (radius > 256) {
			// Prevent the cone from getting too large, this causes issues on some shader packs that modify the vanilla
			// sky if we don't do this.
			radius = 256;
		}

		consumer.vertex(0.0F, BOTTOM, 0.0F);

		for (int i = 0; i <= 8; i++) {
			float angle = (float) (-i * Math.PI / 4.0);
			float x = (float) (radius * Math.cos(angle));
			float z = (float) (radius * Math.sin(angle));
			consumer.vertex(x, TOP, z);
		}
	}

	public void renderHorizon(Vector4f fogColor) {
		if (currentRenderDistance != Minecraft.getInstance().options.viewDistance) {
			currentRenderDistance = Minecraft.getInstance().options.viewDistance;
		}

		GL11.glDisable(GL11.GL_TEXTURE_2D);
		GL11.glDepthMask(false);
		GL11.glColor4f(fogColor.x(), fogColor.y(), fogColor.z(), fogColor.w());

		Tesselator tesselator = Tesselator.INSTANCE;
		tesselator.begin(GL11.GL_TRIANGLE_FAN);
		buildHorizon(currentRenderDistance * 16, tesselator);
		tesselator.end();

		GL11.glDepthMask(true);
		GL11.glEnable(GL11.GL_TEXTURE_2D);
	}

	public void destroy() {
	}
}
