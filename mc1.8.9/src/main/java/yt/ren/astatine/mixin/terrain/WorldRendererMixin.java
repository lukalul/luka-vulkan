package yt.ren.astatine.mixin.terrain;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.irisshaders.iris.pipeline.WorldRenderingPhase;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.Culler;
import net.minecraft.client.render.block.BlockLayer;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.platform.Lighting;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.client.render.world.WorldRenderer;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.projectile.WitherSkullEntity;
import net.minecraft.util.TypeInstanceMultiMap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.HitResult;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.Native;
import yt.ren.astatine.shaderpack.WorldDraws;
import yt.ren.astatine.memory.Memory;
import yt.ren.astatine.render.geometry.Poses;
import yt.ren.astatine.shaderpack.Shaderpacks;
import yt.ren.astatine.terrain.TerrainRenderer;

@Mixin(WorldRenderer.class)
public abstract class WorldRendererMixin {
	@Shadow
	@Final
	private Minecraft minecraft;

	@Shadow
	private ClientWorld world;

	@Shadow
	@Final
	private Set<BlockEntity> globalBlockEntities;

	@Shadow
	private int lastViewDistance;

	@Shadow
	private int entityRenderCooldown;

	@Shadow
	private boolean viewChanged;

	@Shadow
	@Final
	private EntityRenderDispatcher entityRenderDispatcher;

	@Shadow
	private int renderedEntityCount;

	@Unique
	private WorldChunk[] astatine$columns;

	/*
	 * luka (2026-12-03, profile 213248, distance 20, 2,300 FPS): the entity and block entity passes walked every
	 * visible section (2,000-3,000) every frame, opening each one's entity list (AbstractCollection.isEmpty 13.7 % of the
	 * game thread, cold memory per section) and looking each up in the block entity map (5.6 %), for 11 entities and 15
	 * block entities. When the world has fewer of them than there are visible sections, the passes walk those instead and
	 * keep the ones whose section is visible: a grid of the visible sections, stamped per frame. Same draws, same culling.
	 */
	@Unique private int[] astatine$marks;
	@Unique private int astatine$markStamp;
	@Unique private int astatine$markSpan, astatine$markX, astatine$markZ;
	@Unique private int[] astatine$beCoords; // made on first use: field initialisers did not run on this class (rig, 2026-12-03)
	@Unique private List<BlockEntity>[] astatine$beLists;

	/** Marks the visible sections in a grid around the camera; afterwards astatine$visible answers per section. */
	@Unique
	private void astatine$markVisible(int count, long address, int originX, int originZ, int span) {
		int size = span * span * 16;
		if (this.astatine$marks == null || this.astatine$marks.length < size) this.astatine$marks = new int[size];
		if (++this.astatine$markStamp == 0) {
			Arrays.fill(this.astatine$marks, 0);
			this.astatine$markStamp = 1;
		}
		this.astatine$markSpan = span;
		this.astatine$markX = originX;
		this.astatine$markZ = originZ;
		int[] marks = this.astatine$marks;
		int stamp = this.astatine$markStamp;
		for (int i = 0; i < count; i++) {
			long at = address + i * 12L;
			int x = Memory.INSTANCE.getInt(at) - originX, y = Memory.INSTANCE.getInt(at + 4), z = Memory.INSTANCE.getInt(at + 8) - originZ;
			if (x < 0 || z < 0 || x >= span || z >= span || y < 0 || y > 15) continue;
			marks[(z * span + x) * 16 + y] = stamp;
		}
	}

	@Unique
	private boolean astatine$visible(int sectionX, int sectionY, int sectionZ) {
		int span = this.astatine$markSpan;
		int x = sectionX - this.astatine$markX, z = sectionZ - this.astatine$markZ;
		if (x < 0 || z < 0 || x >= span || z >= span || sectionY < 0 || sectionY > 15) return false;
		return this.astatine$marks[(z * span + x) * 16 + sectionY] == this.astatine$markStamp;
	}

	@Unique
	private void astatine$renderOne(Entity entity, Culler culler, double d, double e, double f, Entity view, boolean sleeping, float tickDelta) {
		boolean visible = this.entityRenderDispatcher.shouldRender(entity, culler, d, e, f) || entity.rider == this.minecraft.player;
		if (visible) {
			if (entity == view && this.minecraft.options.perspective == 0 && !sleeping
				|| entity.y >= 0.0 && entity.y < 256.0 && !this.world.isChunkLoaded(new BlockPos(entity))) {
				return;
			}
			this.renderedEntityCount++;
			this.entityRenderDispatcher.render(entity, tickDelta);
		}
		if (!visible && entity instanceof WitherSkullEntity) {
			this.minecraft.getEntityRenderDispatcher().renderNameTag(entity, tickDelta);
		}
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	public void reload() {
		if (this.world == null) {
			return;
		}
		this.viewChanged = true;
		Blocks.LEAVES.setCulling(this.minecraft.options.fancyGraphics);
		Blocks.LEAVES2.setCulling(this.minecraft.options.fancyGraphics);
		this.lastViewDistance = this.minecraft.options.viewDistance;
		synchronized (this.globalBlockEntities) {
			this.globalBlockEntities.clear();
		}
		TerrainRenderer.reload((WorldRenderer) (Object) this, this.world, this.lastViewDistance);
		this.entityRenderCooldown = 2;
	}

	@Inject(method = "setWorld", at = @At("HEAD"))
	private void astatine$forget(ClientWorld world, CallbackInfo callback) {
		if (this.world != null && world != this.world) {
			TerrainRenderer.clear();
			Poses.clear();
		}
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	public void resetDirtyChunks() {
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	public void setupRender(Entity camera, double tickDelta, Culler culler, int frame, boolean loadChunks) {
		if (this.minecraft.options.viewDistance != this.lastViewDistance) {
			this.reload();
		}
		double x = camera.prevX + (camera.x - camera.prevX) * tickDelta;
		double y = camera.prevY + (camera.y - camera.prevY) * tickDelta;
		double z = camera.prevZ + (camera.z - camera.prevZ) * tickDelta;
		TerrainRenderer.setup(camera, x, y, z, tickDelta, frame, loadChunks);
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	public int render(BlockLayer layer, double tickDelta, int anaglyphRenderPass, Entity camera) {
		Lighting.turnOff();
		if (layer == BlockLayer.TRANSLUCENT) {
			Shaderpacks.beginTranslucent();
			TerrainRenderer.sortTranslucent();
		}
		if (layer != BlockLayer.TRANSLUCENT && Shaderpacks.skipAllRendering()) {
			return 0;
		}
		this.minecraft.gameRenderer.enableLightMap();
		int drawn = WorldDraws.terrain(layer);
		this.minecraft.gameRenderer.disableLightMap();
		return drawn;
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	public void compileChunksUntil(long time) {
		TerrainRenderer.accept();
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	public String getChunkDebugInfo() {
		return TerrainRenderer.debug();
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	private void markDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		TerrainRenderer.markDirty(minX, minY, minZ, maxX, maxY, maxZ, false);
	}

	/**
	 * @author Ren
	 * @reason Astatine terrain
	 */
	@Overwrite
	public void notifyBlockChanged(BlockPos pos) {
		int x = pos.getX();
		int y = pos.getY();
		int z = pos.getZ();
		TerrainRenderer.markDirty(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1, true);
		TerrainRenderer.markImportant(x, y, z);
	}

	@Inject(method = "renderEntities", at = @At("HEAD"), cancellable = true)
	private void astatine$beginEntities(Entity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		if (Shaderpacks.skipAllRendering()) {
			callback.cancel();
			return;
		}
		Shaderpacks.phase(WorldRenderingPhase.ENTITIES);
		yt.ren.astatine.render.geometry.ItemMeshes.entityPass = true;
		Native.beginCapture();
		Poses.begin(yt.ren.astatine.compat.RigFlags.POSES && !Shaderpacks.isWorldActive());
	}

	@Inject(method = "renderEntities", at = @At("RETURN"))
	private void astatine$endEntities(Entity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		Poses.end();
		Native.endCapture();
		yt.ren.astatine.render.geometry.ItemMeshes.entityPass = false;
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(
		method = "renderEntities",
		at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiler/Profiler;swap(Ljava/lang/String;)V", args = "ldc=blockentities")
	)
	private void astatine$renderEntities(Entity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		double d = camera.lastX + (camera.x - camera.lastX) * tickDelta;
		double e = camera.lastY + (camera.y - camera.lastY) * tickDelta;
		double f = camera.lastZ + (camera.z - camera.lastZ) * tickDelta;
		Entity view = this.minecraft.getCamera();
		boolean sleeping = view instanceof LivingEntity && ((LivingEntity) view).isSleeping();
		int count = TerrainRenderer.visibleCount();
		long address = TerrainRenderer.visibleAddress();
		int radius = this.lastViewDistance + 1;
		int span = radius * 2 + 1;
		if (this.astatine$columns == null || this.astatine$columns.length != span * span) {
			this.astatine$columns = new WorldChunk[span * span];
		} else {
			Arrays.fill(this.astatine$columns, null);
		}
		WorldChunk[] columns = this.astatine$columns;
		int originX = ((int) Math.floor(d) >> 4) - radius;
		int originZ = ((int) Math.floor(f) >> 4) - radius;
		// few entities: walk them, keep those in a visible section (2026-12-03, see astatine$marks)
		List<Entity> all = this.world.entities;
		if (all.size() * 2 < count) {
			this.astatine$markVisible(count, address, originX, originZ, span);
			for (int i = 0, n = all.size(); i < n && i < all.size(); i++) {
				Entity entity = all.get(i);
				if (!entity.inChunk || !this.astatine$visible(entity.chunkX, entity.chunkY, entity.chunkZ)) continue;
				this.astatine$renderOne(entity, culler, d, e, f, view, sleeping, tickDelta);
			}
			return;
		}
		for (int i = 0; i < count; i++) {
			long at = address + i * 12L;
			int sectionX = Memory.INSTANCE.getInt(at);
			int sectionY = Memory.INSTANCE.getInt(at + 4);
			int sectionZ = Memory.INSTANCE.getInt(at + 8);
			int columnX = sectionX - originX;
			int columnZ = sectionZ - originZ;
			WorldChunk chunk;
			if (columnX >= 0 && columnZ >= 0 && columnX < span && columnZ < span) {
				int column = columnZ * span + columnX;
				chunk = columns[column];
				if (chunk == null) {
					chunk = this.world.getChunkAt(sectionX, sectionZ);
					columns[column] = chunk;
				}
			} else {
				chunk = this.world.getChunkAt(sectionX, sectionZ);
			}
			TypeInstanceMultiMap<Entity> entities = chunk.getEntities()[sectionY];
			if (entities.isEmpty()) {
				continue;
			}
			for (Entity entity : entities) {
				boolean visible = this.entityRenderDispatcher.shouldRender(entity, culler, d, e, f) || entity.rider == this.minecraft.player;
				if (visible) {
					if (entity == view && this.minecraft.options.perspective == 0 && !sleeping
						|| entity.y >= 0.0 && entity.y < 256.0 && !this.world.isChunkLoaded(new BlockPos(entity))) {
						continue;
					}
					this.renderedEntityCount++;
					this.entityRenderDispatcher.render(entity, tickDelta);
				}
				if (!visible && entity instanceof WitherSkullEntity) {
					this.minecraft.getEntityRenderDispatcher().renderNameTag(entity, tickDelta);
				}
			}
		}
	}

	@Inject(
		method = "renderEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/Lighting;turnOn()V", ordinal = 1, shift = At.Shift.AFTER)
	)
	private void astatine$renderBlockEntities(Entity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.BLOCK_ENTITIES);
		int count = TerrainRenderer.visibleCount();
		long address = TerrainRenderer.visibleAddress();
		net.minecraft.client.render.FrustumCuller frustum = culler != null && culler.getClass() == net.minecraft.client.render.FrustumCuller.class
			? (net.minecraft.client.render.FrustumCuller) culler : null;
		if (frustum != null) this.astatine$readPlanes(tickDelta);
		// few sections with block entities: walk those, keep the visible ones (2026-12-03, see astatine$marks)
		int sections = TerrainRenderer.blockEntitySectionCount();
		if (this.astatine$beLists == null) {
			this.astatine$beCoords = new int[3 * 1024];
			@SuppressWarnings("unchecked") List<BlockEntity>[] lists = new List[1024];
			this.astatine$beLists = lists;
		}
		if (sections * 2 < count && sections <= this.astatine$beLists.length) {
			Entity cam = this.minecraft.getCamera();
			double cx = cam.lastX + (cam.x - cam.lastX) * tickDelta, cz = cam.lastZ + (cam.z - cam.lastZ) * tickDelta;
			int radius = this.lastViewDistance + 1;
			this.astatine$markVisible(count, address, ((int) Math.floor(cx) >> 4) - radius, ((int) Math.floor(cz) >> 4) - radius, radius * 2 + 1);
			int n = TerrainRenderer.collectBlockEntitySections(this.astatine$beCoords, this.astatine$beLists);
			for (int s = 0; s < n; s++) {
				List<BlockEntity> blockEntities = this.astatine$beLists[s];
				this.astatine$beLists[s] = null;
				if (!this.astatine$visible(this.astatine$beCoords[s * 3], this.astatine$beCoords[s * 3 + 1], this.astatine$beCoords[s * 3 + 2])) continue;
				for (BlockEntity blockEntity : blockEntities) {
					if (!astatine$hasRenderer(blockEntity)) continue;
					if (frustum != null && !(blockEntity instanceof net.minecraft.block.entity.BeaconBlockEntity) && !this.astatine$inView(blockEntity.getPos())) continue;
					BlockEntityRenderDispatcher.INSTANCE.render(blockEntity, tickDelta, -1);
				}
			}
			yt.ren.astatine.terrain.PistonGhosts.render();
			return;
		}
		for (int i = 0; i < count; i++) {
			long at = address + i * 12L;
			List<BlockEntity> blockEntities = TerrainRenderer.blockEntities(Memory.INSTANCE.getInt(at), Memory.INSTANCE.getInt(at + 4), Memory.INSTANCE.getInt(at + 8));
			if (blockEntities == null) {
				continue;
			}
			for (BlockEntity blockEntity : blockEntities) {
				if (!astatine$hasRenderer(blockEntity)) continue;
				if (frustum != null && !(blockEntity instanceof net.minecraft.block.entity.BeaconBlockEntity) && !this.astatine$inView(blockEntity.getPos())) continue;
				BlockEntityRenderDispatcher.INSTANCE.render(blockEntity, tickDelta, -1);
			}
		}
		yt.ren.astatine.terrain.PistonGhosts.render();
	}

	/*
	 * luka (2026-12-01, a lobby profile: block entities 26 % of the game thread). Vanilla hands every block entity of
	 * a visible section to the dispatcher, which looks up its light and sets the colour before finding that hoppers, flower
	 * pots, note blocks, dispensers and furnaces have nothing to draw, and walks the class chain again each time (a missing
	 * renderer is not remembered). Those are skipped by class now. The rest are also tested against the view: a section
	 * beside the camera is always visible, so a sign floor around the player was drawn behind them too. The box is a block
	 * larger on every side for moving pistons and banners; beacons always draw (their beam). Only the plain view frustum
	 * is used, a shader pack's shadow pass culls on its own.
	 */
	// The game asks each view plane about all eight corners of the box. The box is always three blocks wide, so its middle
	// and one number per plane (how far its farthest corner reaches towards that plane) say the same.
	@Unique private static final float[] astatine$planes = new float[24];

	@Unique
	private void astatine$readPlanes(float tickDelta) {
		Entity cam = this.minecraft.getCamera();
		double cx = cam.lastX + (cam.x - cam.lastX) * tickDelta, cy = cam.lastY + (cam.y - cam.lastY) * tickDelta, cz = cam.lastZ + (cam.z - cam.lastZ) * tickDelta;
		this.astatine$eyeX = cx - 0.5;
		this.astatine$eyeY = cy - 0.5;
		this.astatine$eyeZ = cz - 0.5;
		float[][] planes = yt.ren.astatine.mixin.client.FrustumAccessor.astatine$current().frustum;
		for (int i = 0; i < 6; i++) {
			float[] p = planes[i];
			astatine$planes[i * 4] = p[0];
			astatine$planes[i * 4 + 1] = p[1];
			astatine$planes[i * 4 + 2] = p[2];
			astatine$planes[i * 4 + 3] = p[3] + 1.5F * (Math.abs(p[0]) + Math.abs(p[1]) + Math.abs(p[2]));
		}
	}

	@Unique private double astatine$eyeX, astatine$eyeY, astatine$eyeZ;

	@Unique
	private boolean astatine$inView(BlockPos pos) {
		float x = (float) (pos.getX() - this.astatine$eyeX), y = (float) (pos.getY() - this.astatine$eyeY), z = (float) (pos.getZ() - this.astatine$eyeZ);
		float[] p = astatine$planes;
		for (int i = 0; i < 24; i += 4) {
			if (p[i] * x + p[i + 1] * y + p[i + 2] * z + p[i + 3] <= 0.0F) return false;
		}
		return true;
	}

	@Unique private static final java.util.Map<Class<?>, Boolean> astatine$renders = new java.util.IdentityHashMap<>();

	@Unique
	private static boolean astatine$hasRenderer(BlockEntity blockEntity) {
		Class<? extends BlockEntity> type = blockEntity.getClass();
		Boolean renders = astatine$renders.get(type);
		if (renders == null) {
			renders = BlockEntityRenderDispatcher.INSTANCE.getRenderer(type) != null;
			astatine$renders.put(type, renders);
		}
		return renders;
	}

	@Inject(method = "renderSky", at = @At("HEAD"))
	private void astatine$beginSky(float tickDelta, int anaglyphRenderPass, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.SKY);
	}

	@Inject(method = "renderSky", at = @At("RETURN"))
	private void astatine$endSky(float tickDelta, int anaglyphRenderPass, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(method = "renderBlockOutline", at = @At("HEAD"))
	private void astatine$beginOutline(PlayerEntity camera, HitResult hit, int mode, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.OUTLINE);
	}

	@Inject(method = "renderBlockOutline", at = @At("RETURN"))
	private void astatine$endOutline(PlayerEntity camera, HitResult hit, int mode, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(method = "renderMiningProgress", at = @At("HEAD"))
	private void astatine$beginDestroy(Tesselator tesselator, BufferBuilder bufferBuilder, Entity camera, float tickDelta,
		CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.DESTROY);
	}

	@Inject(method = "renderMiningProgress", at = @At("RETURN"))
	private void astatine$endDestroy(Tesselator tesselator, BufferBuilder bufferBuilder, Entity camera, float tickDelta,
		CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(method = "renderWorldBorder", at = @At("HEAD"))
	private void astatine$beginBorder(Entity camera, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.WORLD_BORDER);
	}

	@Inject(method = "renderWorldBorder", at = @At("RETURN"))
	private void astatine$endBorder(Entity camera, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}
}
