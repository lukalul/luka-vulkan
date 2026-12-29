package yt.ren.astatine.compat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * luka: a mod's own GLSL program. There is no OpenGL driver under this renderer, so {@link GLCompat} hands the
 * program's OpenGL GLSL (versions 110 to 130, the compatibility built-ins included) to {@link #translate}, which
 * rewrites it as Vulkan GLSL for the native side to compile with glslang (native/src/render/custom_programs.cpp).
 *
 * <p>What the rewrite does:
 * <ul>
 * <li>Uniforms become ordinary globals, filled at the start of {@code main} from 16-byte slots the renderer writes
 * behind the draw's environment block (one slot per scalar or vector, one per matrix column, per array element).
 * {@link #words} holds those slots on the Java side; {@code glUniform*} writes them.</li>
 * <li>{@code sampler2D} uniforms hold a texture unit (0 to 5) and read the bindless texture bound there.</li>
 * <li>Varyings get matching locations in both stages; {@code gl_Vertex}, {@code gl_MultiTexCoord0/1},
 * {@code gl_Color}, {@code gl_Normal}, the matrices, {@code ftransform()}, {@code gl_TexCoord},
 * {@code gl_FrontColor}, {@code gl_FragColor}, {@code gl_FragData[0]} and {@code gl_FragCoord} are provided with
 * OpenGL's meaning, and {@code gl_Position} is turned into Vulkan's clip space after the mod's {@code main}.</li>
 * </ul>
 * Not supported, so the link fails with a reason as a driver's would: other sampler types (vertex attributes are mapped to the draw's fixed inputs or extra slots)
 * (3D, cube, array, shadow), and more than ten varying locations.
 */
final class CustomProgram {
	/** Slot layout behind the environment block; must match Renderer::writeProgramData. */
	private static final int HEADER_SLOTS = 5;
	private static final int ENVIRONMENT_SLOTS = 29;
	private static final int UNITS = 6;
	private static final int MAX_VARYING_LOCATIONS = 10;

	private static final int ATTRIBUTE_LOCATIONS = 16;

	/** The native program's id. */
	final int id;
	/** Uniform words, four per slot, followed by one slot per extra generic attribute. */
	final int[] words;
	/** Name, including "name[i]" for each array element, to the uniform's first slot. */
	private final Map<String, Integer> locations;
	/** Number of uniform slots. */
	final int uniformSlots;
	/** Generic vertex attributes other than position, colour and texture coordinate. */
	final int extraCount;
	/** Attribute name to role: 0 position, 1 colour, 2 texture coordinate, 3+ extra attribute slot. */
	private final Map<String, Integer> attributeRoles;
	private final List<String> attributeOrder;
	private final int[] roleByLocation = new int[ATTRIBUTE_LOCATIONS];

	private CustomProgram(int id, int slots, Map<String, Integer> locations, Map<String, Integer> attributeRoles,
			List<String> attributeOrder, int extraCount, Map<String, Integer> explicitBindings) {
		this.id = id;
		this.uniformSlots = slots;
		this.extraCount = extraCount;
		this.words = new int[(slots + extraCount) * 4];
		this.locations = locations;
		this.attributeRoles = attributeRoles;
		this.attributeOrder = attributeOrder;
		java.util.Arrays.fill(roleByLocation, -1);
		for (int i = 0; i < attributeOrder.size() && i < ATTRIBUTE_LOCATIONS; i++) {
			roleByLocation[i] = attributeRoles.getOrDefault(attributeOrder.get(i), -1);
		}
		if (explicitBindings != null) {
			for (Map.Entry<String, Integer> binding : explicitBindings.entrySet()) {
				bindAttribLocation(binding.getKey(), binding.getValue());
			}
		}
		for (int extra = 0; extra < extraCount; extra++) setExtra(extra, 0f, 0f, 0f, 1f);
	}

	/** Applies a glBindAttribLocation binding: the draw path reads the attribute from this location. */
	void bindAttribLocation(String name, int location) {
		if (name == null || location < 0 || location >= ATTRIBUTE_LOCATIONS) return;
		Integer role = attributeRoles.get(name);
		if (role == null) return;
		for (int i = 0; i < roleByLocation.length; i++) {
			if (roleByLocation[i] == role) roleByLocation[i] = -1;
		}
		roleByLocation[location] = role;
	}

	/** Role bound at a vertex attribute location, or -1. */
	int roleAt(int location) {
		return location >= 0 && location < roleByLocation.length ? roleByLocation[location] : -1;
	}

	int defaultLocation(String name) {
		int index = attributeOrder.indexOf(name);
		return index >= 0 && index < ATTRIBUTE_LOCATIONS ? index : -1;
	}

	String attributeSummary() {
		StringBuilder out = new StringBuilder();
		for (Map.Entry<String, Integer> entry : attributeRoles.entrySet()) {
			out.append(entry.getKey()).append('=').append(entry.getValue()).append(' ');
		}
		out.append("locs:");
		for (int i = 0; i < roleByLocation.length; i++) {
			if (roleByLocation[i] >= 0) out.append(' ').append(i).append("->").append(roleByLocation[i]);
		}
		return out.toString();
	}

	void setExtra(int attribute, float x, float y, float z, float w) {
		int at = (uniformSlots + attribute) * 4;
		if (at < 0 || at + 4 > words.length) return;
		words[at] = Float.floatToRawIntBits(x);
		words[at + 1] = Float.floatToRawIntBits(y);
		words[at + 2] = Float.floatToRawIntBits(z);
		words[at + 3] = Float.floatToRawIntBits(w);
	}

	/** Fills the extra attribute slots from the current generic attribute values. */
	void setExtrasFrom(float[][] current) {
		for (int extra = 0; extra < extraCount; extra++) setExtra(extra, 0f, 0f, 0f, 1f);
		for (int loc = 0; loc < roleByLocation.length; loc++) {
			int role = roleByLocation[loc];
			if (role >= 3 && current != null && loc < current.length) {
				float[] value = current[loc];
				setExtra(role - 3, value[0], value[1], value[2], value[3]);
			}
		}
	}

	int location(String name) {
		Integer slot = locations.get(name);
		return slot == null ? -1 : slot;
	}

	/** The uniforms' names, for the log. */
	String uniformNames() {
		StringBuilder names = new StringBuilder();
		for (String name : locations.keySet()) {
			if (name.indexOf('[') >= 0) continue;
			if (names.length() > 0) names.append(' ');
			names.append(name);
		}
		return names.toString();
	}

	boolean owns(int location) {
		return location >= 0 && location * 4 < words.length;
	}

	/** Thrown with the reason a driver's link log would give. */
	static final class LinkException extends Exception {
		LinkException(String reason) {
			super(reason);
		}
	}

	/** Translates and compiles; the native side returns 0 with a log when glslang rejects the result. */
	static CustomProgram link(List<String> vertexSources, List<String> fragmentSources) throws LinkException {
		return link(vertexSources, fragmentSources, null);
	}

	private static boolean shaderDumpStarted;

	private static synchronized void dumpShaders(String vertex, String fragment) {
		try {
			if (!shaderDumpStarted) {
				shaderDumpStarted = true;
				java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-shaders.txt"), "");
			}
			java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-shaders.txt"),
					"===== RAW VERTEX =====\n" + vertex + "\n===== RAW FRAGMENT =====\n" + fragment + "\n",
					java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		} catch (Throwable ignored) {
		}
	}

	static CustomProgram link(List<String> vertexSources, List<String> fragmentSources,
			Map<String, Integer> attribLocations) throws LinkException {
		String rawVertex = String.join("\n", vertexSources);
		String rawFragment = String.join("\n", fragmentSources);
		Translation translation = translate(rawVertex, rawFragment);
		dumpShaders(rawVertex, rawFragment);
		int id;
		try {
			id = yt.ren.astatine.Native.programCreate(translation.vertex, translation.fragment);
		} catch (UnsatisfiedLinkError olderLibrary) {
			// a native library built before GLSL programs (the Linux one until it is rebuilt)
			throw new LinkException("this renderer's native library cannot compile GLSL programs");
		}
		if (id == 0) throw new LinkException(yt.ren.astatine.Native.programLog());
		return new CustomProgram(id, translation.slots, translation.locations, translation.attributeRoles,
				translation.attributeOrder, translation.extraCount, attribLocations);
	}

	// ---- translation ----

	static final class Translation {
		String vertex, fragment;
		int slots;
		final Map<String, Integer> locations = new LinkedHashMap<>();
		final Map<String, Integer> attributeRoles = new LinkedHashMap<>();
		final List<String> attributeOrder = new ArrayList<>();
		int extraCount;
	}

	private static final Pattern VERSION = Pattern.compile("^\\s*#\\s*version\\b.*$", Pattern.MULTILINE);
	private static final Pattern EXTENSION = Pattern.compile("^\\s*#\\s*extension\\b.*$", Pattern.MULTILINE);
	private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(void)?\\s*\\)");
	private static final Pattern DECLARATOR = Pattern.compile("^\\s*(\\w+)\\s*(?:\\[\\s*(\\d+)\\s*\\])?\\s*(?:=.*)?$",
			Pattern.DOTALL);
	private static final String[] QUALIFIERS = {"uniform", "varying", "attribute", "in", "out"};
	private static final String[] INTERPOLATION = {"flat", "smooth", "noperspective", "centroid", "invariant",
			"highp", "mediump", "lowp"};

	/** One top-level declaration with a storage qualifier, as found in the source. */
	private static final class Declaration {
		int start, end; // the statement, ';' included
		String storage;
		String interpolation = "";
		String type;
		final List<String> names = new ArrayList<>();
		final List<Integer> counts = new ArrayList<>(); // 0 for no array
	}

	private static final class Uniform {
		String type;
		int count; // 0 for no array
		int slot;
		int slotsPerElement;
		boolean sampler;
	}

	static Translation translate(String vertexSource, String fragmentSource) throws LinkException {
		String vertex = renameSamplerParameters(clean(vertexSource));
		String fragment = renameSamplerParameters(clean(fragmentSource));
		List<Declaration> vertexDeclarations = declarations(vertex);
		List<Declaration> fragmentDeclarations = declarations(fragment);

		Translation result = new Translation();
		// Uniforms are shared by name between the stages, as OpenGL links them
		Map<String, Uniform> uniforms = new LinkedHashMap<>();
		int[] nextSlot = {0};
		for (List<Declaration> declarations : List.of(vertexDeclarations, fragmentDeclarations)) {
			for (Declaration declaration : declarations) {
				if (!declaration.storage.equals("uniform")) continue;
				for (int i = 0; i < declaration.names.size(); i++) {
					String name = declaration.names.get(i);
					if (uniforms.containsKey(name)) continue;
					Uniform uniform = new Uniform();
					uniform.type = declaration.type;
					uniform.count = declaration.counts.get(i);
					uniform.sampler = declaration.type.startsWith("sampler") || declaration.type.startsWith("isampler")
							|| declaration.type.startsWith("usampler");
					if (uniform.sampler && !declaration.type.equals("sampler2D")) {
						throw new LinkException("this renderer has no " + declaration.type + " textures");
					}
					uniform.slotsPerElement = uniform.sampler ? 1 : slotsOf(declaration.type);
					uniform.slot = nextSlot[0];
					nextSlot[0] += uniform.slotsPerElement * Math.max(1, uniform.count);
					uniforms.put(name, uniform);
					result.locations.put(name, uniform.slot);
					for (int element = 0; element < uniform.count; element++) {
						result.locations.put(name + "[" + element + "]", uniform.slot + element * uniform.slotsPerElement);
					}
				}
			}
		}
		result.slots = nextSlot[0];

		// Vertex attributes: position, colour and the first texture coordinate read the draw's fixed vertex; every
		// other attribute takes one constant slot behind the uniforms.
		for (Declaration declaration : vertexDeclarations) {
			if (!declaration.storage.equals("attribute") && !declaration.storage.equals("in")) continue;
			for (String name : declaration.names) {
				if (!declaration.type.equals("float") && !declaration.type.equals("vec2")
						&& !declaration.type.equals("vec3") && !declaration.type.equals("vec4")) {
					throw new LinkException("vertex attribute " + name + " of type " + declaration.type + " is not supported");
				}
				int role = attributeRole(name);
				if (role < 0) role = 3 + result.extraCount++;
				result.attributeRoles.put(name, role);
				result.attributeOrder.add(name);
			}
		}

		// Varyings: the same location in both stages, by name
		Map<String, String[]> varyings = new TreeMap<>();
		for (Declaration declaration : vertexDeclarations) {
			if (declaration.storage.equals("attribute") || declaration.storage.equals("in")) continue;
			if (isVarying(declaration, true)) collectVaryings(declaration, varyings);
		}
		for (Declaration declaration : fragmentDeclarations) {
			if (isVarying(declaration, false)) collectVaryings(declaration, varyings);
		}
		Map<String, Integer> varyingLocations = new HashMap<>();
		int nextLocation = 0;
		for (Map.Entry<String, String[]> varying : varyings.entrySet()) {
			varyingLocations.put(varying.getKey(), nextLocation);
			int count = Math.max(1, Integer.parseInt(varying.getValue()[1]));
			nextLocation += locationsOf(varying.getValue()[0]) * count;
		}
		if (nextLocation > MAX_VARYING_LOCATIONS) {
			throw new LinkException("the program passes more than " + MAX_VARYING_LOCATIONS + " varying vectors");
		}

		StringBuilder attributeLoads = new StringBuilder();
		result.vertex = emit(vertex, vertexDeclarations, uniforms, varyingLocations, true, result.slots,
				result.attributeRoles, result.extraCount, attributeLoads);
		result.fragment = emit(fragment, fragmentDeclarations, uniforms, varyingLocations, false, result.slots,
				result.attributeRoles, 0, new StringBuilder());
		return result;
	}

	private static int attributeRole(String name) {
		String lower = name.toLowerCase(java.util.Locale.ROOT);
		if (lower.contains("position") || lower.contains("vertex") || lower.equals("pos") || lower.equals("a_pos")) return 0;
		if (lower.contains("color") || lower.contains("colour")) return 1;
		if (lower.contains("texcoord") || lower.contains("tex_coord") || lower.equals("uv") || lower.startsWith("uv")) return 2;
		return -1;
	}

	private static final Pattern FUNCTION_HEADER = Pattern.compile("\\b\\w+\\s+\\w+\\s*\\(([^()]*)\\)\\s*([{;])");
	private static final Pattern SAMPLER_PARAMETER = Pattern.compile("\\b(sampler\\w*)\\s+(\\w+)");

	/**
	 * luka (2026-12-04, the Loam overlay's text font drew as plain boxes): a function may take a texture as a parameter
	 * ({@code float sdf(sampler2D msdf, vec2 p)}), often named like the uniform it is called with. Sampler uniforms
	 * become a {@code #define} of their name, which also rewrote such a parameter into an array element and glslang
	 * refused the whole program. Those parameters are renamed to {@code at_p_<name>} in the header and the function body.
	 */
	static String renameSamplerParameters(String source) {
		StringBuilder out = new StringBuilder(source.length() + 32);
		Matcher header = FUNCTION_HEADER.matcher(source);
		int copied = 0;
		while (header.find(copied)) {
			String parameters = header.group(1);
			if (!parameters.contains("sampler")) {
				out.append(source, copied, header.end());
				copied = header.end();
				continue;
			}
			List<String> names = new ArrayList<>();
			Matcher parameter = SAMPLER_PARAMETER.matcher(parameters);
			while (parameter.find()) names.add(parameter.group(2));
			// the function's text: its header, and its body up to the matching brace when it has one
			int end = header.end();
			if (header.group(2).equals("{")) {
				int depth = 1;
				while (end < source.length() && depth > 0) {
					char c = source.charAt(end++);
					if (c == '{') depth++;
					else if (c == '}') depth--;
				}
			}
			String function = source.substring(header.start(), end);
			for (String name : names) {
				function = function.replaceAll("\\b" + Pattern.quote(name) + "\\b", Matcher.quoteReplacement("at_p_" + name));
			}
			out.append(source, copied, header.start()).append(function);
			copied = end;
		}
		out.append(source, copied, source.length());
		return out.toString();
	}

	private static boolean isVarying(Declaration declaration, boolean vertexStage) {
		return declaration.storage.equals("varying")
				|| declaration.storage.equals(vertexStage ? "out" : "in");
	}

	private static void collectVaryings(Declaration declaration, Map<String, String[]> varyings) {
		for (int i = 0; i < declaration.names.size(); i++) {
			varyings.putIfAbsent(declaration.names.get(i),
					new String[]{declaration.type, String.valueOf(declaration.counts.get(i))});
		}
	}

	/** Comments out, line endings unified, #version and #extension dropped (the header adds its own). */
	private static String clean(String source) {
		String text = source.replace("\r\n", "\n").replace('\r', '\n');
		StringBuilder out = new StringBuilder(text.length());
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
				while (i < text.length() && text.charAt(i) != '\n') i++;
				if (i < text.length()) out.append('\n');
			} else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
				i += 2;
				while (i + 1 < text.length() && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
					if (text.charAt(i) == '\n') out.append('\n');
					i++;
				}
				i++;
				out.append(' ');
			} else {
				out.append(c);
			}
		}
		text = VERSION.matcher(out).replaceAll("");
		return EXTENSION.matcher(text).replaceAll("");
	}

	/** Top-level statements that start with a storage qualifier (after layout, interpolation and precision words). */
	private static List<Declaration> declarations(String source) throws LinkException {
		List<Declaration> found = new ArrayList<>();
		int depth = 0;
		int statementStart = 0;
		boolean lineStart = true;
		for (int i = 0; i < source.length(); i++) {
			char c = source.charAt(i);
			if (lineStart && depth == 0) {
				int j = i;
				while (j < source.length() && (source.charAt(j) == ' ' || source.charAt(j) == '\t')) j++;
				if (j < source.length() && source.charAt(j) == '#') {
					// a preprocessor line: skip it, continuations included
					while (i < source.length() && !(source.charAt(i) == '\n' && source.charAt(i - 1) != '\\')) i++;
					statementStart = i + 1;
					lineStart = true;
					continue;
				}
			}
			lineStart = c == '\n';
			if (c == '{') {
				depth++;
			} else if (c == '}') {
				depth--;
				if (depth == 0) statementStart = i + 1;
			} else if (c == ';' && depth == 0) {
				Declaration declaration = parse(source.substring(statementStart, i));
				if (declaration != null) {
					declaration.start = statementStart;
					declaration.end = i + 1;
					found.add(declaration);
				}
				statementStart = i + 1;
			}
		}
		return found;
	}

	private static Declaration parse(String statement) throws LinkException {
		String text = statement.trim();
		if (text.isEmpty()) return null;
		Declaration declaration = new Declaration();
		// layout(...) is dropped: the locations and bindings are this renderer's
		if (text.startsWith("layout")) {
			int close = text.indexOf(')');
			if (close < 0) return null;
			text = text.substring(close + 1).trim();
		}
		StringBuilder interpolation = new StringBuilder();
		String[] words = text.split("\\s+", -1);
		int at = 0;
		String storage = null;
		while (at < words.length) {
			String word = words[at];
			if (contains(INTERPOLATION, word)) {
				if (!word.endsWith("p")) interpolation.append(word).append(' '); // precision words are dropped
				at++;
			} else if (contains(QUALIFIERS, word) && storage == null) {
				storage = word;
				at++;
			} else if (word.equals("const") || word.equals("struct") || word.contains("(")) {
				return null;
			} else {
				break;
			}
		}
		if (storage == null || at >= words.length) return null;
		declaration.storage = storage;
		declaration.interpolation = interpolation.toString();
		declaration.type = words[at];
		String rest = String.join(" ", java.util.Arrays.copyOfRange(words, at + 1, words.length));
		// the array size can follow the type: "vec4[4] Weights"
		if (declaration.type.contains("[")) throw new LinkException("arrays declared on the type are not supported");
		for (String part : splitTopLevel(rest)) {
			Matcher matcher = DECLARATOR.matcher(part);
			if (!matcher.matches()) throw new LinkException("cannot read the declaration '" + statement.trim() + "'");
			declaration.names.add(matcher.group(1));
			declaration.counts.add(matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2)));
		}
		return declaration;
	}

	private static List<String> splitTopLevel(String text) {
		List<String> parts = new ArrayList<>();
		int depth = 0, start = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '(' || c == '[') depth++;
			else if (c == ')' || c == ']') depth--;
			else if (c == ',' && depth == 0) {
				parts.add(text.substring(start, i));
				start = i + 1;
			}
		}
		parts.add(text.substring(start));
		return parts;
	}

	private static boolean contains(String[] values, String value) {
		for (String candidate : values) if (candidate.equals(value)) return true;
		return false;
	}

	private static int slotsOf(String type) throws LinkException {
		switch (type) {
			case "float": case "int": case "uint": case "bool":
			case "vec2": case "vec3": case "vec4":
			case "ivec2": case "ivec3": case "ivec4":
			case "uvec2": case "uvec3": case "uvec4":
			case "bvec2": case "bvec3": case "bvec4":
				return 1;
			case "mat2": return 2;
			case "mat3": return 3;
			case "mat4": return 4;
			default: throw new LinkException("uniforms of type " + type + " are not supported");
		}
	}

	private static int locationsOf(String type) {
		switch (type) {
			case "mat2": return 2;
			case "mat3": return 3;
			case "mat4": return 4;
			default: return 1;
		}
	}

	/** GLSL that reads uniform slot {@code slot} (relative to the first uniform) as {@code type}. */
	private static String load(String type, String slot) {
		String word = "AT_W(" + slot + ")";
		switch (type) {
			case "float": return "uintBitsToFloat(" + word + ".x)";
			case "vec2": return "uintBitsToFloat(" + word + ".xy)";
			case "vec3": return "uintBitsToFloat(" + word + ".xyz)";
			case "vec4": return "uintBitsToFloat(" + word + ")";
			case "int": return "int(" + word + ".x)";
			case "ivec2": return "ivec2(" + word + ".xy)";
			case "ivec3": return "ivec3(" + word + ".xyz)";
			case "ivec4": return "ivec4(" + word + ")";
			case "uint": return word + ".x";
			case "uvec2": return word + ".xy";
			case "uvec3": return word + ".xyz";
			case "uvec4": return word;
			case "bool": return "(" + word + ".x != 0u)";
			case "bvec2": return "notEqual(" + word + ".xy, uvec2(0u))";
			case "bvec3": return "notEqual(" + word + ".xyz, uvec3(0u))";
			case "bvec4": return "notEqual(" + word + ", uvec4(0u))";
			case "mat2": return "mat2(" + load("vec2", slot) + ", " + load("vec2", slot + " + 1") + ")";
			case "mat3": return "mat3(" + load("vec3", slot) + ", " + load("vec3", slot + " + 1") + ", "
					+ load("vec3", slot + " + 2") + ")";
			default: return "mat4(" + load("vec4", slot) + ", " + load("vec4", slot + " + 1") + ", "
					+ load("vec4", slot + " + 2") + ", " + load("vec4", slot + " + 3") + ")";
		}
	}

	private static final String COMMON = ""
			+ "#version 450\n"
			+ "#extension GL_EXT_nonuniform_qualifier : require\n"
			+ "layout(constant_id = 0) const int TEXTURE_CAPACITY = 1024;\n"
			+ "layout(set = 1, binding = 0) uniform sampler2D at_textures[TEXTURE_CAPACITY];\n"
			+ "layout(set = 0, binding = 0, std430) readonly buffer AtProgramData { uvec4 at_words[]; };\n"
			+ "int at_base;\n"
			+ "#define AT_W(slot) at_words[at_base + " + HEADER_SLOTS + " + (slot)]\n";

	private static final String VERTEX_HEADER = ""
			+ "struct AtDraw { mat4 modelView; vec4 normalMatrix[3]; vec4 color; vec4 normal; vec4 texCoord0;"
			+ " vec4 texCoord1; ivec4 textures; ivec4 ids; ivec4 pbr; ivec4 blend; };\n"
			+ "layout(set = 0, binding = 1, std430) readonly buffer AtDraws { AtDraw at_draws[]; };\n"
			+ "layout(location = 0) in vec3 at_inPosition;\n"
			+ "#ifdef HAS_COLOR\nlayout(location = 1) in vec4 at_inColor;\n#endif\n"
			+ "#ifdef HAS_UV0\nlayout(location = 2) in vec2 at_inTexCoord0;\n#endif\n"
			+ "#ifdef HAS_UV1\nlayout(location = 3) in ivec2 at_inTexCoord1;\n#endif\n"
			+ "#ifdef HAS_NORMAL\nlayout(location = 4) in vec3 at_inNormal;\n#endif\n"
			+ "layout(location = 10) out vec4 at_TexCoord[2];\n"
			+ "layout(location = 12) out vec4 at_FrontColor;\n"
			+ "layout(location = 13) flat out ivec4 at_units0;\n"
			+ "layout(location = 14) flat out ivec4 at_units1;\n"
			+ "vec4 at_Vertex, at_Color, at_MultiTexCoord0, at_MultiTexCoord1;\n"
			+ "vec3 at_Normal;\n"
			+ "mat4 at_ModelView, at_Projection;\n"
			+ "mat3 at_NormalMatrix;\n"
			+ "const mat4 at_TextureMatrix[2] = mat4[2](mat4(1.0), mat4(1.0));\n"
			+ "int at_unit(uint unit) { unit = min(unit, 5u); return unit < 4u ? at_units0[unit] : at_units1[unit - 4u]; }\n";

	private static final String FRAGMENT_HEADER = ""
			+ "layout(location = 10) in vec4 at_TexCoord[2];\n"
			+ "layout(location = 12) in vec4 at_FrontColor;\n"
			+ "layout(location = 13) flat in ivec4 at_units0;\n"
			+ "layout(location = 14) flat in ivec4 at_units1;\n"
			+ "vec4 at_FragCoord;\n"
			+ "int at_unit(uint unit) { unit = min(unit, 5u); return unit < 4u ? at_units0[unit] : at_units1[unit - 4u]; }\n";

	private static final String VERTEX_MAIN = ""
			+ "void main() {\n"
			+ "    AtDraw d = at_draws[gl_InstanceIndex];\n"
			+ "    at_base = (d.textures.w + 1) * " + ENVIRONMENT_SLOTS + ";\n"
			+ "    at_units0 = ivec4(d.textures.x, d.textures.y, d.pbr.x, d.pbr.y);\n"
			+ "    at_units1 = ivec4(d.pbr.z, d.pbr.w, d.textures.w, 0);\n"
			+ "    at_ModelView = d.modelView;\n"
			+ "    at_Projection = mat4(uintBitsToFloat(at_words[at_base]), uintBitsToFloat(at_words[at_base + 1]),"
			+ " uintBitsToFloat(at_words[at_base + 2]), uintBitsToFloat(at_words[at_base + 3]));\n"
			+ "    at_NormalMatrix = mat3(d.normalMatrix[0].xyz, d.normalMatrix[1].xyz, d.normalMatrix[2].xyz);\n"
			+ "    at_Vertex = vec4(at_inPosition, 1.0);\n"
			+ "#ifdef HAS_COLOR\n    at_Color = at_inColor;\n#else\n    at_Color = d.color;\n#endif\n"
			+ "#ifdef HAS_UV0\n    at_MultiTexCoord0 = vec4(at_inTexCoord0, 0.0, 1.0);\n#else\n"
			+ "    at_MultiTexCoord0 = d.texCoord0;\n#endif\n"
			+ "#ifdef HAS_UV1\n    at_MultiTexCoord1 = vec4(vec2(at_inTexCoord1), 0.0, 1.0);\n#else\n"
			+ "    at_MultiTexCoord1 = d.texCoord1;\n#endif\n"
			+ "#ifdef HAS_NORMAL\n    at_Normal = at_inNormal;\n#else\n    at_Normal = d.normal.xyz;\n#endif\n"
			+ "    at_FrontColor = at_Color;\n"
			+ "    at_TexCoord[0] = vec4(0.0);\n"
			+ "    at_TexCoord[1] = vec4(0.0);\n"
			+ "    gl_PointSize = 1.0;\n"
			+ "    at_loadUniforms();\n"
			+ "    at_main();\n"
			+ "    // OpenGL clip space to Vulkan's: y flipped where the target is stored top down, depth from [-w, w]\n"
			+ "    if (uintBitsToFloat(at_words[at_base + 4].x) != 0.0) gl_Position.y = -gl_Position.y;\n"
			+ "    gl_Position.z = 0.5 * (gl_Position.z + gl_Position.w);\n"
			+ "}\n";

	private static final String FRAGMENT_MAIN = ""
			+ "void main() {\n"
			+ "    at_base = (at_units1.z + 1) * " + ENVIRONMENT_SLOTS + ";\n"
			+ "    vec4 header = uintBitsToFloat(at_words[at_base + 4]);\n"
			+ "    // OpenGL counts rows from the bottom; the window's image is stored top down\n"
			+ "    at_FragCoord = header.x != 0.0 ? vec4(gl_FragCoord.x, header.y - gl_FragCoord.y, gl_FragCoord.zw)"
			+ " : gl_FragCoord;\n"
			+ "    at_loadUniforms();\n"
			+ "    at_main();\n"
			+ "}\n";

	private static String emit(String source, List<Declaration> declarations, Map<String, Uniform> uniforms,
			Map<String, Integer> varyingLocations, boolean vertexStage, int uniformSlots,
			Map<String, Integer> attributeRoles, int extraCount, StringBuilder attributeLoads) throws LinkException {
		StringBuilder body = new StringBuilder();
		StringBuilder loads = new StringBuilder("void at_loadUniforms() {\n");
		boolean fragmentOutput = false;
		int cursor = 0;
		for (Declaration declaration : declarations) {
			body.append(source, cursor, declaration.start);
			cursor = declaration.end;
			StringBuilder replacement = new StringBuilder();
			for (int i = 0; i < declaration.names.size(); i++) {
				String name = declaration.names.get(i);
				int count = declaration.counts.get(i);
				String array = count > 0 ? "[" + count + "]" : "";
				if (vertexStage && (declaration.storage.equals("attribute") || declaration.storage.equals("in"))) {
					if (count > 0) throw new LinkException("array vertex attributes are not supported");
					int role = attributeRoles.getOrDefault(name, 3);
					replacement.append(declaration.type).append(' ').append(name).append(";\n");
					attributeLoads.append("    ").append(name).append(" = ")
							.append(attributeSource(declaration.type, role, uniformSlots)).append(";\n");
					continue;
				}
				switch (declaration.storage) {
					case "uniform": {
						Uniform uniform = uniforms.get(name);
						if (uniform.sampler) {
							if (count > 0) throw new LinkException("sampler arrays are not supported");
							replacement.append("\n#define ").append(name)
									.append(" at_textures[nonuniformEXT(at_unit(AT_W(").append(uniform.slot)
									.append(").x))]\n");
						} else {
							replacement.append(declaration.type).append(' ').append(name).append(array).append(";\n");
							if (count == 0) {
								loads.append("    ").append(name).append(" = ")
										.append(load(declaration.type, String.valueOf(uniform.slot))).append(";\n");
							} else {
								for (int element = 0; element < count; element++) {
									loads.append("    ").append(name).append('[').append(element).append("] = ")
											.append(load(declaration.type,
													String.valueOf(uniform.slot + element * uniform.slotsPerElement)))
											.append(";\n");
								}
							}
						}
						break;
					}
					case "out":
						if (!vertexStage) {
							if (fragmentOutput) throw new LinkException("only one fragment output is supported");
							fragmentOutput = true;
							replacement.append("layout(location = 0) out ").append(declaration.type).append(' ')
									.append(name).append(array).append(";\n");
							break;
						}
						// fall through: a vertex output is a varying
					default: {
						Integer location = varyingLocations.get(name);
						if (location == null) throw new LinkException("varying " + name + " has no location");
						replacement.append("layout(location = ").append(location).append(") ")
								.append(declaration.interpolation)
								.append(vertexStage ? "out " : "in ").append(declaration.type).append(' ')
								.append(name).append(array).append(";\n");
						break;
					}
				}
			}
			body.append(replacement);
		}
		body.append(source.substring(cursor));
		loads.append("}\n");

		String code = builtIns(body.toString(), vertexStage);
		if (!MAIN.matcher(code).find()) throw new LinkException("the " + (vertexStage ? "vertex" : "fragment")
				+ " shader has no main function");
		code = MAIN.matcher(code).replaceFirst("void at_main()");
		// the uniforms' loader goes right before the mod's main, after every global it fills
		Matcher main = Pattern.compile("\\bvoid\\s+at_main\\s*\\(\\s*\\)").matcher(code);
		main.find();
		StringBuilder out = new StringBuilder(COMMON).append(vertexStage ? VERTEX_HEADER : FRAGMENT_HEADER);
		if (!vertexStage && !fragmentOutput) out.append("layout(location = 0) out vec4 at_FragColor;\n");
		out.append("void at_main();\n");
		out.append(code, 0, main.start()).append(loads);
		String tail = code.substring(main.start());
		if (vertexStage && attributeLoads.length() > 0) {
			int brace = code.indexOf('{', main.end());
			if (brace >= 0) {
				tail = code.substring(main.start(), brace + 1) + "\n" + attributeLoads + code.substring(brace + 1);
			}
		}
		out.append(tail);
		out.append(vertexStage ? VERTEX_MAIN : FRAGMENT_MAIN);
		return out.toString();
	}

	/** GLSL the mod's attribute variable is filled with: a fixed vertex input, or its constant slot. */
	private static String attributeSource(String type, int role, int uniformSlots) {
		if (role == 0) {
			switch (type) {
				case "float": return "at_Vertex.x";
				case "vec2": return "at_Vertex.xy";
				case "vec3": return "at_Vertex.xyz";
				default: return "at_Vertex";
			}
		}
		if (role == 1) {
			switch (type) {
				case "float": return "at_Color.r";
				case "vec2": return "at_Color.rg";
				case "vec3": return "at_Color.rgb";
				default: return "at_Color";
			}
		}
		if (role == 2) {
			switch (type) {
				case "float": return "at_MultiTexCoord0.x";
				case "vec2": return "at_MultiTexCoord0.xy";
				case "vec3": return "at_MultiTexCoord0.xyz";
				default: return "at_MultiTexCoord0";
			}
		}
		int slot = uniformSlots + Math.max(0, role - 3);
		String word = "at_words[at_base + " + HEADER_SLOTS + " + " + slot + "]";
		switch (type) {
			case "float": return "uintBitsToFloat(" + word + ".x)";
			case "vec2": return "vec2(uintBitsToFloat(" + word + ".x), uintBitsToFloat(" + word + ".y))";
			case "vec3": return "vec3(uintBitsToFloat(" + word + ".x), uintBitsToFloat(" + word + ".y), uintBitsToFloat(" + word + ".z))";
			default: return "vec4(uintBitsToFloat(" + word + ".x), uintBitsToFloat(" + word + ".y), uintBitsToFloat(" + word + ".z), uintBitsToFloat(" + word + ".w))";
		}
	}

	private static final Map<String, String> VERTEX_NAMES = new LinkedHashMap<>();
	private static final Map<String, String> FRAGMENT_NAMES = new LinkedHashMap<>();
	private static final Map<String, String> SHARED_NAMES = new LinkedHashMap<>();

	static {
		SHARED_NAMES.put("texture2DLod", "textureLod");
		SHARED_NAMES.put("texture2DProjLod", "textureProjLod");
		SHARED_NAMES.put("texture2DProj", "textureProj");
		SHARED_NAMES.put("texture2D", "texture");
		VERTEX_NAMES.put("gl_ModelViewProjectionMatrix", "(at_Projection * at_ModelView)");
		VERTEX_NAMES.put("gl_ModelViewMatrix", "at_ModelView");
		VERTEX_NAMES.put("gl_ProjectionMatrix", "at_Projection");
		VERTEX_NAMES.put("gl_NormalMatrix", "at_NormalMatrix");
		VERTEX_NAMES.put("gl_TextureMatrix", "at_TextureMatrix");
		VERTEX_NAMES.put("gl_Vertex", "at_Vertex");
		VERTEX_NAMES.put("gl_Color", "at_Color");
		VERTEX_NAMES.put("gl_MultiTexCoord0", "at_MultiTexCoord0");
		VERTEX_NAMES.put("gl_MultiTexCoord1", "at_MultiTexCoord1");
		VERTEX_NAMES.put("gl_Normal", "at_Normal");
		VERTEX_NAMES.put("gl_FrontColor", "at_FrontColor");
		VERTEX_NAMES.put("gl_TexCoord", "at_TexCoord");
		FRAGMENT_NAMES.put("gl_FragColor", "at_FragColor");
		FRAGMENT_NAMES.put("gl_Color", "at_FrontColor");
		FRAGMENT_NAMES.put("gl_TexCoord", "at_TexCoord");
		FRAGMENT_NAMES.put("gl_FragCoord", "at_FragCoord");
	}

	private static String builtIns(String code, boolean vertexStage) {
		String out = code.replaceAll("\\bftransform\\s*\\(\\s*\\)", "(at_Projection * at_ModelView * at_Vertex)");
		if (!vertexStage) out = out.replaceAll("\\bgl_FragData\\s*\\[\\s*0\\s*\\]", "at_FragColor");
		for (Map.Entry<String, String> name : SHARED_NAMES.entrySet()) out = replaceWord(out, name);
		for (Map.Entry<String, String> name : (vertexStage ? VERTEX_NAMES : FRAGMENT_NAMES).entrySet()) {
			out = replaceWord(out, name);
		}
		return out;
	}

	private static String replaceWord(String code, Map.Entry<String, String> name) {
		return code.replaceAll("\\b" + name.getKey() + "\\b", Matcher.quoteReplacement(name.getValue()));
	}

	// ---- uniform values ----

	void setFloats(int location, int components, float... values) {
		setFloats(location, components, values, 0, values.length / components);
	}

	void setFloats(int location, int components, float[] values, int offset, int elements) {
		for (int element = 0; element < elements; element++) {
			int at = (location + element) * 4;
			if (location < 0 || at + 4 > words.length) return;
			for (int i = 0; i < components; i++) words[at + i] = Float.floatToRawIntBits(values[offset + element * components + i]);
		}
	}

	void setInts(int location, int components, int[] values, int offset, int elements) {
		for (int element = 0; element < elements; element++) {
			int at = (location + element) * 4;
			if (location < 0 || at + 4 > words.length) return;
			System.arraycopy(values, offset + element * components, words, at, components);
		}
	}

	/** Column-major matrices of {@code size} columns, one slot per column. */
	void setMatrices(int location, int size, boolean transpose, float[] values, int count) {
		for (int matrix = 0; matrix < count; matrix++) {
			for (int column = 0; column < size; column++) {
				int at = (location + matrix * size + column) * 4;
				if (location < 0 || at + 4 > words.length) return;
				for (int row = 0; row < size; row++) {
					int index = matrix * size * size + (transpose ? row * size + column : column * size + row);
					words[at + row] = Float.floatToRawIntBits(values[index]);
				}
			}
		}
	}
}
