package yt.ren.astatine.shaderpack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import yt.ren.astatine.backend.MainTarget;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * luka: name tags are not drawn through the shader pack. While a pack renders the world they are only recorded, and
 * after the pack's final pass they are drawn as without a pack (vanilla colours, the faint see-through pass and the
 * normal pass), into the game framebuffer whose depth was filled from the pack's depth. So they keep vanilla's depth
 * behaviour and no pack pass (lighting, TAA) touches the text. Other mods' see-through drawings can go the same way
 * ({@link ShaderpackApi#afterPack}): packs drop faint pixels.
 */
public final class NameTags {
	private static final List<Tag> TAGS = new ArrayList<>(), OVERLAYS = new ArrayList<>();
	private static final FloatBuffer MATRIX = BufferUtils.createFloatBuffer(16);
	private static boolean replaying;

	private record Tag(Runnable draw, Entity entity, float[] modelView, float[] projection) {
	}

	private NameTags() {
	}

	/**
	 * Called at the head of a name tag draw. True when the draw is taken over (recorded, or dropped in the shadow pass).
	 */
	public static boolean defer(Entity entity, Runnable draw) {
		if (replaying || !Shaderpacks.isWorldActive()) {
			return false;
		}

		if (Shaderpacks.isRenderingShadows()) {
			return true;
		}

		TAGS.add(new Tag(draw, entity, matrix(GL11.GL_MODELVIEW_MATRIX), matrix(GL11.GL_PROJECTION_MATRIX)));
		return true;
	}

	/** The same for anything a mod draws into the world. True when the draw is taken over. */
	static boolean defer(Runnable draw) {
		if (replaying || !Shaderpacks.isWorldActive()) {
			return false;
		}

		if (!Shaderpacks.isRenderingShadows()) {
			OVERLAYS.add(new Tag(draw, null, matrix(GL11.GL_MODELVIEW_MATRIX), matrix(GL11.GL_PROJECTION_MATRIX)));
		}

		return true;
	}

	private static float[] matrix(int name) {
		MATRIX.clear();
		GlStateManager.getFloat(name, MATRIX);
		float[] values = new float[16];
		MATRIX.get(values);
		return values;
	}

	private static void load(float[] values) {
		MATRIX.clear();
		MATRIX.put(values).flip();
		GlStateManager.loadIdentity();
		GlStateManager.multMatrix(MATRIX);
	}

	/**
	 * Called after the pack's final pass, outside it.
	 */
	public static void drawRecorded(float tickDelta) {
		if (TAGS.isEmpty() && OVERLAYS.isEmpty()) {
			return;
		}

		if (!MainTarget.copyDepthToGame()) {
			// no world depth to test against: drop them rather than show every tag through walls
			clear();
			return;
		}

		Minecraft minecraft = Minecraft.getInstance();
		replaying = true;

		try {
			GlStateManager.disableFog();
			GlStateManager.enableDepthTest();
			GlStateManager.depthFunc(GL11.GL_LEQUAL);
			GlStateManager.enableAlphaTest();
			GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1f);
			minecraft.gameRenderer.enableLightMap();
			GlStateManager.matrixMode(GL11.GL_PROJECTION);
			GlStateManager.pushMatrix();
			GlStateManager.matrixMode(GL11.GL_MODELVIEW);
			GlStateManager.pushMatrix();

			for (Tag tag : TAGS) {
				GlStateManager.matrixMode(GL11.GL_PROJECTION);
				load(tag.projection);
				GlStateManager.matrixMode(GL11.GL_MODELVIEW);
				load(tag.modelView);
				int light = tag.entity.isOnFire() ? 15728880 : tag.entity.getLightLevel(tickDelta);
				GLX.multiTexCoord2f(GLX.GL_TEXTURE1, light % 65536, light / 65536);
				GlStateManager.color4f(1.0f, 1.0f, 1.0f, 1.0f);
				tag.draw.run();
			}

			minecraft.gameRenderer.disableLightMap();
			// the game's own tag drawing ends with lighting on, for the entity after it; here the overlay comes next
			GlStateManager.disableLighting();

			for (Tag overlay : OVERLAYS) {
				GlStateManager.matrixMode(GL11.GL_PROJECTION);
				load(overlay.projection);
				GlStateManager.matrixMode(GL11.GL_MODELVIEW);
				load(overlay.modelView);
				GlStateManager.color4f(1.0f, 1.0f, 1.0f, 1.0f);
				overlay.draw.run();
				// a drawing made for the middle of the world may leave these on, and the hotbar would be dark
				minecraft.gameRenderer.disableLightMap();
				GlStateManager.disableLighting();
			}

			GlStateManager.matrixMode(GL11.GL_PROJECTION);
			GlStateManager.popMatrix();
			GlStateManager.matrixMode(GL11.GL_MODELVIEW);
			GlStateManager.popMatrix();
		} finally {
			replaying = false;
			clear();
		}
	}

	public static void clear() {
		TAGS.clear();
		OVERLAYS.clear();
	}
}
