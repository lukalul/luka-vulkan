package yt.ren.astatine.compat;

/**
 * luka (2026-12-03): a small cache keyed by object identity, for results worked out again every frame from
 * objects that stay the same (a worn head's owner NBT, a skull's GameProfile, a skin texture). Linear probing over
 * PROBES slots; when those are all taken the home slot is replaced. At most the table size of keys is kept alive (a
 * direct-mapped first version missed every frame for colliding keys: 1.5 % of the game thread with 160 heads). Render
 * thread only.
 */
public final class IdentityCache<K, V> {
	private static final int PROBES = 8;

	private final Object[] keys;
	private final Object[] values;
	private final int mask;

	public IdentityCache(int size) {
		int n = Integer.highestOneBit(Math.max(16, size - 1) << 1);
		this.keys = new Object[n];
		this.values = new Object[n];
		this.mask = n - 1;
	}

	private int slot(Object key) {
		int h = System.identityHashCode(key);
		return (h ^ (h >>> 16)) & this.mask;
	}

	@SuppressWarnings("unchecked")
	public V get(K key) {
		int at = this.slot(key);
		for (int i = 0; i < PROBES; i++, at = (at + 1) & this.mask) {
			Object k = this.keys[at];
			if (k == key) return (V) this.values[at];
			if (k == null) return null;
		}
		return null;
	}

	public void put(K key, V value) {
		int first = this.slot(key), at = first;
		for (int i = 0; i < PROBES; i++, at = (at + 1) & this.mask) {
			Object k = this.keys[at];
			if (k == null || k == key) {
				this.keys[at] = key;
				this.values[at] = value;
				return;
			}
		}
		// all PROBES slots taken by other keys: replace the home slot
		this.keys[first] = key;
		this.values[first] = value;
	}

	public void clear() {
		java.util.Arrays.fill(this.keys, null);
		java.util.Arrays.fill(this.values, null);
	}
}
