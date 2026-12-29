package yt.ren.astatine.terrain

import net.minecraft.block.Block
import net.minecraft.block.LiquidBlock
import net.minecraft.block.entity.BlockEntity
import net.minecraft.block.state.BlockState
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Direction
import net.minecraft.world.gen.WorldGeneratorType
import yt.ren.astatine.Native
import yt.ren.astatine.memory.Memory

class SectionBuild(
    val x: Int,
    val y: Int,
    val z: Int,
    val version: Int,
    val generation: Int,
    private val slice: WorldSlice,
) {
    val blockEntities = ArrayList<BlockEntity>()

    /** luka: when the snapshot was taken (it is filled on the main thread just before this is made); see PistonGhosts. */
    val created = System.nanoTime()
    val globalBlockEntities = ArrayList<BlockEntity>()

    /** luka: block entity blocks with no block entity yet. The game makes these on demand; only the main thread may do that here. */
    var missing: ArrayList<BlockPos>? = null

    fun run() {
        val snapshot = slice.snapshot
        try {
            Native.terrainSnapshotCopyClones(snapshot)
            resolve(snapshot)
        } catch (throwable: Throwable) {
            Native.terrainRelease(snapshot)
            throw throwable
        }
        Native.terrainBuild(snapshot)
    }

    /**
     * luka: LiquidBlock.getFlowAngle without the dozen positions and vectors it makes for every block. The part of the
     * game's rule for falling liquid only tilts the flow downwards, which the angle does not show.
     */
    private fun flowAngle(liquid: LiquidBlock, state: BlockState, pos: BlockPos, at: BlockPos.Mutable): Float {
        val own = state.get(LiquidBlock.LEVEL).let { if (it >= 8) 0 else it }
        var dx = 0
        var dz = 0
        for (direction in DIRECTIONS) {
            if (direction.offsetY != 0) continue
            at.set(pos.x + direction.offsetX, pos.y, pos.z + direction.offsetZ)
            val beside = slice.getBlockState(at)
            var level = level(liquid, beside)
            var step = level - own
            if (level < 0) {
                if (beside.block.material.blocksMovement()) continue
                at.set(at.x, pos.y - 1, at.z)
                level = level(liquid, slice.getBlockState(at))
                if (level < 0) continue
                step = level - (own - 8)
            }
            dx += direction.offsetX * step
            dz += direction.offsetZ * step
        }
        if (dx == 0 && dz == 0) return -1000f
        return (kotlin.math.atan2(dz.toDouble(), dx.toDouble()) - Math.PI / 2).toFloat()
    }

    private fun level(liquid: LiquidBlock, state: BlockState): Int {
        if (state.block.material !== liquid.material) return -1
        return state.get(LiquidBlock.LEVEL).let { if (it >= 8) 0 else it }
    }

    private fun resolve(snapshot: Long) {
        val flags = TerrainTables.javaFlags
        val models = TerrainTables.stateModels
        val tableModels = TerrainTables.tableModels
        val pos = BlockPos.Mutable()
        val neighbor = BlockPos.Mutable()
        val directions = DIRECTIONS
        val debug = slice.getGeneratorType() == WorldGeneratorType.DEBUG_ALL_BLOCK_STATES
        val originX = x shl 4
        val originY = y shl 4
        val originZ = z shl 4
        val states = snapshot + Snapshots.STATES + 13 * 8192L
        val present = Memory.getInt(snapshot + Snapshots.PRESENT_MASK) and (1 shl 13) != 0
        if (!present) return
        val baked = BakedBlockEntities.Result()
        val text = TEXT.get().also { it.clear() }
        val borders = BlockBorders.pairs
        val sides = CharArray(6)
        for (index in 0 until 4096) {
            val raw = Memory.getChar(states + index * 2L).code
            val java = flags[raw].toInt()
            if (java == 0) continue
            val state = Block.STATE_REGISTRY.get(raw) ?: continue
            val block = state.block
            pos.set(originX + (index and 15), originY + (index shr 8), originZ + ((index shr 4) and 15))
            var overrides = 0
            var resolved = state

            if (java and TerrainTables.ENTITY != 0) {
                val blockEntity = slice.getBlockEntity(pos)
                if (blockEntity != null) {
                    // luka: warm the block entity's cached block; a baked one skips the renderer that usually fills it,
                    // and mods read the field directly (chest ESP looked at closed chests as having no block).
                    blockEntity.block
                    BakedBlockEntities.resolve(slice, pos, state, blockEntity, baked)
                    if (baked.model >= 0) {
                        Memory.putInt(snapshot + Snapshots.MODELS + index * 4L, baked.model)
                        overrides = overrides or Snapshots.OVERRIDE_MODEL
                        if (blockEntity is net.minecraft.block.entity.SignBlockEntity) BakedBlockEntities.signText(blockEntity, state, index, text)
                    }
                    val renderer = if (baked.dynamic) BlockEntityRenderDispatcher.INSTANCE.getRenderer<BlockEntity>(blockEntity) else null
                    if (renderer != null) {
                        blockEntities += blockEntity
                        if (renderer.shouldRenderOffScreen()) globalBlockEntities += blockEntity
                    }
                } else {
                    val list = missing ?: ArrayList<BlockPos>().also { missing = it }
                    list += BlockPos(pos.x, pos.y, pos.z)
                }
            }

            if (java and TerrainTables.LIQUID != 0) {
                val liquid = block as LiquidBlock
                liquid.updateShape(slice, pos)
                var faces = 0
                for (direction in directions) {
                    neighbor.set(pos.x + direction.offsetX, pos.y + direction.offsetY, pos.z + direction.offsetZ)
                    if (liquid.shouldRenderFace(slice, neighbor, direction)) faces = faces or (1 shl direction.id)
                }
                neighbor.set(pos.x, pos.y + 1, pos.z)
                if (faces and (1 shl 1) != 0 && liquid.isNeighboringGap(slice, neighbor)) faces = faces or (1 shl 6)
                Memory.putByte(snapshot + Snapshots.FACES + index, faces.toByte())
                // luka: inside a body of water nothing is drawn, and only a visible top uses the flow
                if (faces != 0) {
                    val flow = if (faces and (1 shl 1) != 0) flowAngle(liquid, state, pos, neighbor) else -1000f
                    Memory.putFloat(snapshot + Snapshots.FLOWS + index * 4L, flow)
                    Memory.putInt(snapshot + Snapshots.TINTS + index * 4L, liquid.getColorTint(slice, pos))
                }
                overrides = Snapshots.OVERRIDE_FACES or Snapshots.OVERRIDE_FLOW or Snapshots.OVERRIDE_TINT
            } else {
                if (java and TerrainTables.VIRTUAL != 0) {
                    var actual = state
                    if (!debug) {
                        try {
                            actual = block.resolveVirtualProperties(state, slice, pos)
                        } catch (_: Exception) {
                        }
                    }
                    resolved = actual
                    Memory.putInt(snapshot + Snapshots.MODELS + index * 4L, models[actual] ?: tableModels[raw])
                    overrides = 0 or Snapshots.OVERRIDE_MODEL
                }
                if (java and TerrainTables.FACES != 0) {
                    block.updateShape(slice, pos)
                    var faces = 0
                    for (direction in directions) {
                        neighbor.set(pos.x + direction.offsetX, pos.y + direction.offsetY, pos.z + direction.offsetZ)
                        if (block.shouldRenderFace(slice, neighbor, direction)) faces = faces or (1 shl direction.id)
                    }
                    Memory.putByte(snapshot + Snapshots.FACES + index, faces.toByte())
                    overrides = overrides or Snapshots.OVERRIDE_FACES
                }
                if (java and TerrainTables.TINT != 0) {
                    Memory.putInt(snapshot + Snapshots.TINTS + index * 4L, block.getColorTint(slice, pos, 0))
                    overrides = overrides or Snapshots.OVERRIDE_TINT
                }
                if (java and TerrainTables.CTM != 0) {
                    val entry = TerrainTables.ctmActual[resolved] ?: TerrainTables.ctmStates[raw]
                    val at = snapshot + Snapshots.CTM + index * 12L
                    if (entry != null) {
                        Ctm.fill(slice, entry, raw, pos.x, pos.y, pos.z, at)
                        overrides = overrides or Snapshots.OVERRIDE_CTM
                    }
                    if (borders != null && BlockBorders.has(borders, raw)) {
                        sides.fill('\u0000')
                        BlockBorders.fill(slice, pos, raw, sides)
                        for (face in 0 until 6) {
                            if (sides[face] != '\u0000') Memory.putChar(at + face * 2L, sides[face])
                            else if (entry == null) Memory.putChar(at + face * 2L, '\u0000')
                        }
                        overrides = overrides or Snapshots.OVERRIDE_CTM
                    }
                }
            }
            if (overrides != 0) Memory.putByte(snapshot + Snapshots.OVERRIDES + index, overrides.toByte())
        }
        if (text.count > 0) Native.terrainSnapshotExtras(snapshot, text.data, text.count)
    }

    private companion object {
        /** luka (2026-12-02): sign text quads of the section being resolved, one buffer per builder thread. */
        val TEXT: ThreadLocal<TextQuads> = ThreadLocal.withInitial { TextQuads() }
        val DIRECTIONS: Array<Direction> = Direction.entries.toTypedArray()
    }
}
