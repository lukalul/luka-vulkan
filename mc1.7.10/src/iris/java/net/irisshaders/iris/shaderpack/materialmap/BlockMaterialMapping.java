package net.irisshaders.iris.shaderpack.materialmap;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.platform.IrisPlatformHelpers;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import yt.ren.astatine.iris.BlockLayer;
import yt.ren.astatine.iris.BlockState;

import java.util.List;
import java.util.Map;

/**
 * luka (1.7.10): 1.7.10 has no block states or state properties, only a block and its metadata (0 to 15). An entry
 * names a block by key ({@code stone}, {@code minecraft:stone}) or by legacy number ({@code 1}), optionally followed by
 * metadata values ({@code wool:3}, {@code minecraft:wool:1,2,4-6}); see {@link BlockEntry#parse}. Property filters
 * ({@code key=value}) cannot be checked here and are ignored, so such an entry matches every metadata value.
 */
public class BlockMaterialMapping {
	public static final String METADATA = "metadata";

	public static Object2IntMap<BlockState> createBlockStateIdMap(Int2ObjectLinkedOpenHashMap<List<BlockEntry>> blockPropertiesMap,
		Int2ObjectLinkedOpenHashMap<List<TagEntry>> tagPropertiesMap) {
		Object2IntMap<BlockState> blockStateIds = new Object2IntLinkedOpenHashMap<>();
		blockStateIds.defaultReturnValue(-1);
		blockPropertiesMap.forEach((intId, entries) -> {
			for (BlockEntry entry : entries) {
				addBlockStates(entry, blockStateIds, intId);
			}
		});

		tagPropertiesMap.forEach((intId, entries) -> {
			for (TagEntry entry : entries) {
				addTag(entry, blockStateIds, intId);
			}
		});

		return blockStateIds;
	}

	private static void addTag(TagEntry tagEntry, Object2IntMap<BlockState> idMap, int intId) {
		if (IrisPlatformHelpers.getInstance().isDevelopmentEnvironment()) {
			Iris.logger.warn("Failed to find the tag " + tagEntry.id());
		}
	}

	public static Block resolve(NamespacedId id) {
		String name = id.name();

		if ("minecraft".equals(id.namespace()) && !name.isEmpty() && name.chars().allMatch(Character::isDigit)) {
			try {
				return Block.byId(Integer.parseInt(name));
			} catch (NumberFormatException ignored) {
				return null;
			}
		}

		return Block.byKey(id.namespace() + ":" + name);
	}

	public static Map<Block, BlockRenderType> createBlockTypeMap(Map<NamespacedId, BlockRenderType> blockPropertiesMap) {
		if (blockPropertiesMap.isEmpty())
			return Object2ObjectMaps.emptyMap();

		Map<Block, BlockRenderType> blockTypeIds = new Reference2ReferenceOpenHashMap<>();

		blockPropertiesMap.forEach((id, blockType) -> {
			Block block = resolve(id);

			if (block != null) {
				blockTypeIds.put(block, blockType);
			}
		});

		return blockTypeIds;
	}

	public static BlockLayer convertBlockToRenderType(BlockRenderType type) {
		if (type == null) {
			return null;
		}

		return switch (type) {
			case SOLID -> BlockLayer.SOLID;
			case CUTOUT -> BlockLayer.CUTOUT;
			case CUTOUT_MIPPED -> BlockLayer.CUTOUT_MIPPED;
			case TRANSLUCENT -> BlockLayer.TRANSLUCENT;
		};
	}

	private static void addBlockStates(BlockEntry entry, Object2IntMap<BlockState> idMap, int intId) {
		Block block = resolve(entry.id());

		if (block == null || block == Blocks.AIR) {
			return;
		}

		boolean[] metas = new boolean[16];
		String metadata = entry.propertyPredicates().get(METADATA);

		if (metadata == null) {
			java.util.Arrays.fill(metas, true);
		} else {
			for (String part : metadata.split(",")) {
				try {
					int dash = part.indexOf('-');
					int from = Integer.parseInt(dash < 0 ? part : part.substring(0, dash));
					int to = dash < 0 ? from : Integer.parseInt(part.substring(dash + 1));

					for (int meta = Math.max(from, 0); meta <= Math.min(to, 15); meta++) {
						metas[meta] = true;
					}
				} catch (NumberFormatException exception) {
					Iris.logger.warn("Ignoring metadata \"" + part + "\" in the block ID map entry for block." + intId);
				}
			}
		}

		for (int meta = 0; meta < 16; meta++) {
			if (metas[meta]) {
				// NB: Using putIfAbsent means that the first successful mapping takes precedence
				//     Needed for OptiFine parity:
				//     https://github.com/IrisShaders/Iris/issues/1327
				idMap.putIfAbsent(BlockState.of(block, meta), intId);
			}
		}
	}
}
