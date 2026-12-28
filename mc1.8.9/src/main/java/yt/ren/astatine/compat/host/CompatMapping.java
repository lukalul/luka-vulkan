package yt.ren.astatine.compat.host;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Legacy-name tables for the compat host. Minecraft 1.8.9 has three namespaces:
 * official (obfuscated), intermediary (what Fabric/Ornithe loads at runtime) and named (MCP/Feather).
 * Overlay code is usually written against official or named names; the host translates lookups for it.
 */
public final class CompatMapping {
	public static final int OFFICIAL = 0;
	public static final int NAMED = 1;
	public static final int SRG = 2;

	/** Namespace an overlay addon uses (CompatMapping.NAMED by default). */
	public static volatile int variant = NAMED;

	private static volatile boolean loaded;
	private static ClassLoader runtimeLoader;

	private static final Map<String, String> off2int = new HashMap<>();
	private static final Map<String, String> int2off = new HashMap<>();
	private static final Map<String, String> named2int = new HashMap<>();
	private static final Map<String, String> int2named = new HashMap<>();

	// per intermediary class: "legacyName:intermDesc" -> intermName
	private static final Map<String, Map<String, String>> offMembers = new HashMap<>();
	private static final Map<String, Map<String, String>> namedMembers = new HashMap<>();
	private static final Map<String, Map<String, String>> srgMembers = new HashMap<>();
	// per intermediary class: "intermName:intermDesc" -> {officialName, namedName}
	private static final Map<String, Map<String, String[]>> intMembers = new HashMap<>();
	// fallback when a call site names a subclass that does not declare the member (inherited from a superclass)
	private static final Map<String, String[]> intMembersGlobal = new HashMap<>();
	private static final Map<String, String[]> hierarchyCache = new HashMap<>();
	private static final Map<String, String> offMembersGlobal = new HashMap<>();
	private static final Map<String, String> namedMembersGlobal = new HashMap<>();
	private static final Map<String, String> srgMembersGlobal = new HashMap<>();

	private CompatMapping() {
	}

	public static synchronized void init(ClassLoader loader) {
		runtimeLoader = loader;
		if (loaded) return;
		loaded = true;
		try (InputStream in = CompatMapping.class.getResourceAsStream("/astatine/compat/mapping-1.8.9.tsv")) {
			if (in == null) {
				System.err.println("[compat] mapping-1.8.9.tsv missing");
				return;
			}
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					if (line.isEmpty() || line.charAt(0) == '#') continue;
					String[] p = line.split("\t", -1);
					if (p[0].equals("C") && p.length >= 4) {
						String off = p[1], in_ = p[2], named = p[3];
						off2int.put(off, in_);
						int2off.put(in_, off);
						named2int.put(named, in_);
						int2named.put(in_, named);
					} else if ((p[0].equals("F") || p[0].equals("M")) && p.length >= 8) {
						boolean method = p[0].equals("M");
						String owner = p[1], offName = p[2], intName = p[3], namedName = p[4];
						String intDesc = p[6];
						String keyInt = intName + ":" + intDesc;
						offMembers.computeIfAbsent(owner, k -> new HashMap<>()).put(offName + ":" + intDesc, intName);
						namedMembers.computeIfAbsent(owner, k -> new HashMap<>()).put(namedName + ":" + intDesc, intName);
						String[] names = new String[]{offName, namedName, p.length >= 9 ? p[8] : "-"};
						intMembers.computeIfAbsent(owner, k -> new HashMap<>()).putIfAbsent(keyInt, names);
						intMembersGlobal.putIfAbsent(keyInt, names);
						namedMembersGlobal.putIfAbsent(namedName + ":" + intDesc, intName);
						offMembersGlobal.putIfAbsent(offName + ":" + intDesc, intName);
						if (p.length >= 9 && !p[8].equals("-")) {
							srgMembers.computeIfAbsent(owner, k -> new HashMap<>()).put(p[8] + ":" + intDesc, intName);
							srgMembersGlobal.putIfAbsent(p[8] + ":" + intDesc, intName);
						}
					}
				}
			}
		} catch (Throwable error) {
			System.err.println("[compat] mapping load failed: " + error);
		}
	}

	// ---- class names ----

	/** Legacy (dot or slash) class name -> runtime intermediary internal name, or null. Records the namespace seen. */
	public static String jniResolveClass(String name) {
		if (name == null) return null;
		String slash = name.replace('.', '/');
		String hit = named2int.get(slash);
		boolean isNamed = hit != null;
		if (!isNamed) hit = off2int.get(slash);
		if (hit == null) return null;
		boolean alsoOther = isNamed ? off2int.containsKey(slash) : named2int.containsKey(slash);
		if (!alsoOther && !(isNamed && variant == SRG)) variant = isNamed ? NAMED : OFFICIAL;
		return hit;
	}

	public static String classToLegacy(String internal, int v) {
		String s = v == OFFICIAL ? int2off.get(internal) : int2named.get(internal);
		return s != null ? s : internal;
	}

	public static String classFromLegacyForAsm(String legacy) {
		String hit = named2int.get(legacy);
		if (hit != null) return hit;
		hit = off2int.get(legacy);
		return hit != null ? hit : legacy;
	}

	public static boolean isRuntimeClass(String internal) {
		return int2off.containsKey(internal) || int2named.containsKey(internal);
	}

	/** Direct supertypes of a runtime class, read from the class resource (never loads the class). */
	private static String[] hierarchyEdges(String internal) {
		String[] cached = hierarchyCache.get(internal);
		if (cached != null) return cached;
		String[] edges = new String[]{null};
		try (InputStream in = runtimeLoader != null ? runtimeLoader.getResourceAsStream(internal + ".class") : null) {
			if (in != null) {
				org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(in);
				String sup = reader.getSuperName();
				String[] itfs = reader.getInterfaces();
				edges = new String[1 + (itfs == null ? 0 : itfs.length)];
				edges[0] = sup;
				if (itfs != null) System.arraycopy(itfs, 0, edges, 1, itfs.length);
			}
		} catch (Throwable ignored) {
		}
		hierarchyCache.put(internal, edges);
		return edges;
	}

	public static String legacyFromRuntime(String internal, String legacy) {
		return internal;
	}

	// ---- descriptors ----

	private static String translateDesc(String desc, Map<String, String> classMap) {
		StringBuilder out = null;
		int i = 0, n = desc.length();
		while (i < n) {
			char c = desc.charAt(i);
			if (c == 'L') {
				int end = desc.indexOf(';', i);
				if (end < 0) break;
				String name = desc.substring(i + 1, end);
				String mapped = classMap.get(name);
				if (mapped != null && !mapped.equals(name)) {
					if (out == null) {
						out = new StringBuilder(n + 16);
						out.append(desc, 0, i);
					}
					out.append('L').append(mapped).append(';');
				} else if (out != null) {
					out.append('L').append(name).append(';');
				}
				i = end + 1;
			} else {
				if (out != null) out.append(c);
				i++;
			}
		}
		return out == null ? desc : out.toString();
	}

	public static String descLegacyToRuntime(String desc, int v) {
		return translateDesc(desc, v == OFFICIAL ? off2int : named2int);
	}

	public static String descRuntimeToLegacy(String desc, int v) {
		return translateDesc(desc, v == OFFICIAL ? int2off : int2named);
	}

	// ---- class hierarchy ----

	public static List<String> runtimeChain(String intermediarName) {
		// no Class.forName here: this runs inside the JVMTI class-file hook, where loading classes can deadlock.
		// Walk the supertype graph from the class file itself so inherited members resolve on the class that declares them.
		List<String> chain = new ArrayList<>(4);
		if (intermediarName == null) return chain;
		Set<String> seen = new HashSet<>();
		ArrayDeque<String> todo = new ArrayDeque<>();
		todo.add(intermediarName);
		while (!todo.isEmpty() && chain.size() < 64) {
			String c = todo.poll();
			if (c == null || !seen.add(c)) continue;
			chain.add(c);
			for (String parent : hierarchyEdges(c)) {
				if (parent != null && !seen.contains(parent)) todo.add(parent);
			}
		}
		return chain;
	}

	private static List<String> jniChain(Class<?> owner) {
		List<String> chain = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		ArrayDeque<Class<?>> todo = new ArrayDeque<>();
		todo.add(owner);
		while (!todo.isEmpty()) {
			Class<?> c = todo.poll();
			if (c == null) continue;
			String n = c.getName().replace('.', '/');
			if (!seen.add(n)) continue;
			chain.add(n);
			if (c.getSuperclass() != null) todo.add(c.getSuperclass());
			for (Class<?> itf : c.getInterfaces()) todo.add(itf);
		}
		return chain;
	}

	// ---- members ----

	/** Called from the native JNI lookup fallback. Returns {runtimeName, runtimeDescriptor} or null. */
	public static String[] jniResolveMember(Class<?> owner, String name, String desc, boolean method) {
		if (owner == null || name == null || desc == null) return null;
		List<String> chain = jniChain(owner);
		// try the named/MCP namespace first, then official
		String[] result = resolveMemberInChain(chain, name, desc, namedMembers, named2int);
		if (result != null) {
			variant = NAMED;
			logHit(owner, name, desc, result, NAMED);
			return result;
		}
		result = resolveMemberInChain(chain, name, desc, srgMembers, named2int);
		if (result != null) {
			variant = SRG;
			logHit(owner, name, desc, result, SRG);
			return result;
		}
		result = resolveMemberInChain(chain, name, desc, offMembers, off2int);
		if (result != null) {
			variant = OFFICIAL;
			logHit(owner, name, desc, result, OFFICIAL);
			return result;
		}
		// constructors and synthetic/added members are not renamed: keep the name and only translate the descriptor
		String dNamed = translateDesc(desc, named2int);
		if (!dNamed.equals(desc)) {
			variant = NAMED;
			return new String[]{name, dNamed};
		}
		String dOff = translateDesc(desc, off2int);
		if (!dOff.equals(desc)) {
			variant = OFFICIAL;
			return new String[]{name, dOff};
		}
		if (missLogs++ < 60) {
			System.err.println("[compat] member miss: " + owner.getName() + "." + name + desc + (method ? " (method)" : " (field)"));
		}
		return null;
	}

	private static int missLogs;
	private static int hitLogs;

	private static synchronized void logHit(Class<?> owner, String name, String desc, String[] result, int ns) {
		if (hitLogs++ < 80) {
			String label = ns == OFFICIAL ? "OBF" : ns == SRG ? "SRG" : "MCP";
			System.err.println("[compat] hit " + label + ": " + owner.getName() + "." + name + desc
					+ " -> " + result[0] + result[1]);
		}
	}

	private static String[] resolveMemberInChain(List<String> chain, String name, String desc,
			Map<String, Map<String, String>> tables, Map<String, String> classMap) {
		String runtimeDesc = translateDesc(desc, classMap);
		String key = name + ":" + runtimeDesc;
		for (String owner : chain) {
			Map<String, String> table = tables.get(owner);
			if (table == null) continue;
			String hit = table.get(key);
			if (hit != null) return new String[]{hit, runtimeDesc};
		}
		return null;
	}

	/** Intermediary member -> legacy name (ASM remap to legacy). */
	public static String memberToLegacy(String ownerInterm, String name, String descInterm, int v) {
		String key = name + ":" + descInterm;
		for (String owner : runtimeChain(ownerInterm)) {
			Map<String, String[]> table = intMembers.get(owner);
			if (table == null) continue;
			String[] names = table.get(key);
			if (names != null) {
				if (v == OFFICIAL) return names[0];
				if (v == SRG && names.length > 2 && names[2] != null && !names[2].equals("-")) return names[2];
				return names[1];
			}
		}
		if (isRuntimeClass(ownerInterm)) {
			String[] names = intMembersGlobal.get(key);
			if (names != null) {
				if (v == OFFICIAL) return names[0];
				if (v == SRG && names.length > 2 && names[2] != null && !names[2].equals("-")) return names[2];
				return names[1];
			}
		}
		return name;
	}

	/** Legacy member -> intermediary name (ASM remap back to runtime). */
	public static String memberToRuntime(String ownerLegacy, String name, String descLegacy, int v) {
		String ownerInterm = classFromLegacyForAsm(ownerLegacy);
		String runtimeDesc = translateDesc(descLegacy, v == OFFICIAL ? off2int : named2int);
		String key = name + ":" + runtimeDesc;
		Map<String, Map<String, String>> tables = v == OFFICIAL ? offMembers : v == SRG ? srgMembers : namedMembers;
		for (String owner : runtimeChain(ownerInterm)) {
			Map<String, String> table = tables.get(owner);
			if (table == null) continue;
			String hit = table.get(key);
			if (hit != null) return hit;
		}
		if (v == SRG) {
			// member may be renamed in MCP but the source used the readable name
			for (String owner : runtimeChain(ownerInterm)) {
				Map<String, String> table = namedMembers.get(owner);
				if (table == null) continue;
				String hit = table.get(key);
				if (hit != null) return hit;
			}
		}
		// the owner may not have been found under the chosen namespace; try the other one
		Map<String, Map<String, String>> otherTables = v == OFFICIAL ? namedMembers : offMembers;
		String otherDesc = translateDesc(descLegacy, v == OFFICIAL ? named2int : off2int);
		String otherKey = name + ":" + otherDesc;
		for (String owner : runtimeChain(ownerInterm)) {
			Map<String, String> table = otherTables.get(owner);
			if (table == null) continue;
			String hit = table.get(otherKey);
			if (hit != null) return hit;
		}
		if (isRuntimeClass(ownerInterm)) {
			Map<String, String> global = v == OFFICIAL ? offMembersGlobal : v == SRG ? srgMembersGlobal : namedMembersGlobal;
			String hit = global.get(key);
			if (hit != null) return hit;
			if (v == SRG) {
				hit = namedMembersGlobal.get(key);
				if (hit != null) return hit;
			}
			Map<String, String> otherGlobal = v == OFFICIAL ? namedMembersGlobal : offMembersGlobal;
			hit = otherGlobal.get(otherKey);
			if (hit != null) return hit;
		}
		return name;
	}
}
