package yt.ren.astatine.mixin.geometry;

import java.util.List;
import net.minecraft.client.render.block.BlockModelRenderer;
import net.minecraft.client.render.model.block.BakedModel;
import net.minecraft.client.render.model.block.BakedQuad;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3i;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.Native;
import yt.ren.astatine.compat.GLCompat;
import yt.ren.astatine.memory.Memory;
import yt.ren.astatine.render.geometry.BlockMeshes;
import yt.ren.astatine.render.geometry.ItemMeshes;
import yt.ren.astatine.render.geometry.VertexLayouts;
import yt.ren.astatine.shaderpack.WorldDraws;

/** luka (2026-12-02): a block drawn with an entity is one kept mesh instead of one draw per quad (see BlockMeshes). */
@Mixin(BlockModelRenderer.class)
public abstract class BlockModelRendererMeshMixin {
	@Inject(method = "render(Lnet/minecraft/client/render/model/block/BakedModel;FFFF)V", at = @At("HEAD"), cancellable = true)
	private void astatine$drawMesh(BakedModel model, float brightness, float r, float g, float b, CallbackInfo callback) {
		if (!yt.ren.astatine.compat.RigFlags.ITEM_MESHES || GLCompat.isCompiling()) return;
		long mesh = BlockMeshes.find(model, brightness, r, g, b);
		if (mesh == ItemMeshes.NONE) {
			BufferBuilder builder = ItemMeshes.builder;
			builder.begin(GL11.GL_QUADS, DefaultVertexFormat.BLOCK_NORMALS);
			for (Direction direction : Direction.values()) astatine$quads(builder, model.getQuads(direction), brightness, r, g, b);
			astatine$quads(builder, model.getQuads(), brightness, r, g, b);
			builder.end();
			if (builder.getVertexCount() == 0) {
				builder.clear();
				callback.cancel();
				return;
			}
			mesh = Native.uploadMesh(VertexLayouts.of(builder.getFormat()), Memory.INSTANCE.address(builder.getBuffer()), builder.getVertexCount());
			builder.clear();
			BlockMeshes.store(model, brightness, r, g, b, mesh);
		}
		WorldDraws.drawMesh(mesh, GL11.GL_QUADS);
		callback.cancel();
	}

	/** As vanilla's renderQuads, but into one buffer: each quad's colour and normal go on its own four vertices. */
	private static void astatine$quads(BufferBuilder builder, List<BakedQuad> quads, float brightness, float r, float g, float b) {
		for (BakedQuad quad : quads) {
			builder.vertices(quad.getVertices());
			if (quad.hasTint()) builder.setQuadColor(r * brightness, g * brightness, b * brightness);
			else builder.setQuadColor(brightness, brightness, brightness);
			Vec3i normal = quad.getFace().getNormal();
			builder.postNormal(normal.getX(), normal.getY(), normal.getZ());
		}
	}
}
