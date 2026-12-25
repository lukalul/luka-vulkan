package yt.ren.astatine.terrain;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldView;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * luka: borders of a chosen colour around glass, wool and the like. The pictures and the settings belong to the client mod,
 * which is asked by name; without it, or with its card off, {@link #pairs} is null and nothing changes.
 */
public final class BlockBorders {
	private static final String OWNER = "dev.cbui.feature.borders.BlockBorders";
	private static final MethodHandle PAIRS = find("pairs", MethodType.methodType(byte[].class));
	private static final MethodHandle RECTS = find("rects", MethodType.methodType(float[].class));
	private static final MethodHandle THICKNESS = find("thickness", MethodType.methodType(float.class));
	private static final MethodHandle FILL = find("fill", MethodType.methodType(void.class, WorldView.class, BlockPos.class, int.class, char[].class));

	/** Read with the block tables: per state and side the number of its pictures, 0 for none. */
	public static byte[] pairs;
	/** 12 numbers per picture: inside, border and the block's own place on the atlas. */
	public static float[] rects = new float[0];
	public static float thickness;

	private BlockBorders() {
	}

	private static MethodHandle find(String name, MethodType type) {
		try {
			return MethodHandles.publicLookup().findStatic(Class.forName(OWNER), name, type);
		} catch (ReflectiveOperationException | LinkageError missing) {
			return null;
		}
	}

	public static void read() {
		pairs = null;
		if (PAIRS == null || RECTS == null || THICKNESS == null || FILL == null) return;
		try {
			byte[] states = (byte[]) PAIRS.invokeExact();
			float[] places = (float[]) RECTS.invokeExact();
			if (states == null || places == null || states.length != TerrainTables.STATES * 6) return;
			rects = places;
			thickness = (float) THICKNESS.invokeExact();
			pairs = states;
		} catch (Throwable broken) {
			pairs = null;
		}
	}

	static boolean has(byte[] states, int raw) {
		int at = raw * 6;
		return (states[at] | states[at + 1] | states[at + 2] | states[at + 3] | states[at + 4] | states[at + 5]) != 0;
	}

	/** Writes 0x8000 | picture << 8 | joined sides and corners for every side with a border. */
	static void fill(WorldView world, BlockPos pos, int raw, char[] out) {
		try {
			FILL.invokeExact(world, pos, raw, out);
		} catch (RuntimeException | Error thrown) {
			throw thrown;
		} catch (Throwable thrown) {
			throw new IllegalStateException(thrown);
		}
	}
}
