package yt.ren.astatine.iris;

import net.minecraft.block.Block;
import net.minecraft.world.World;

/**
 * luka (1.7.10): stands in for 1.8.9's block states, which 1.7.10 does not have. A block and its 4-bit metadata, the
 * same pair 1.8.9 numbers as {@code blockId << 4 | meta} in its state registry, so {@link #stateId()} indexes the same
 * 65,536-entry tables.
 */
public record BlockState(Block block, int meta) {
	public static BlockState of(Block block, int meta) {
		return new BlockState(block, meta & 15);
	}

	public static BlockState at(World world, int x, int y, int z) {
		return of(world.getBlock(x, y, z), world.getBlockMetadata(x, y, z));
	}

	public int stateId() {
		return Block.getId(this.block) << 4 | this.meta;
	}

	public Block getBlock() {
		return this.block;
	}
}
