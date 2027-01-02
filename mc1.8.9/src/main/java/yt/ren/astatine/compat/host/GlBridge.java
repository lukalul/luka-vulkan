package yt.ren.astatine.compat.host;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;
import yt.ren.astatine.compat.GLCompat;

/**
 * Host-side OpenGL entry points for native overlay renderers (the opengl32 proxy calls in here). Fixed-function work is
 * forwarded to the renderer's GLCompat; GL3 shader/VAO/VBO work renders through GLCompat's immediate-mode path
 * (NanoVG-style overlays), other programs are accepted but not executed.
 */
public final class GlBridge {
	private GlBridge() {
	}

	private static final int GL_ARRAY_BUFFER = 0x8892, GL_ELEMENT_ARRAY_BUFFER = 0x8893, GL_UNIFORM_BUFFER = 0x8A11;
	private static final int GL_TRIANGLES = 0x0004, GL_TRIANGLE_FAN = 0x0006, GL_TRIANGLE_STRIP = 0x0005;
	private static final int GL_UNSIGNED_BYTE = 0x1401, GL_UNSIGNED_SHORT = 0x1403, GL_UNSIGNED_INT = 0x1405;
	private static final int GL_FLOAT = 0x1406, GL_BYTE = 0x1400, GL_SHORT = 0x1402, GL_INT = 0x1404;
	private static final int GL_COMPILE_STATUS = 0x8B81, GL_LINK_STATUS = 0x8B82, GL_INFO_LOG_LENGTH = 0x8B84;

	private static final class Buffer {
		byte[] data = new byte[0];
	}

	private static final class Attrib {
		int size = 2, type = GL_FLOAT, stride = 0;
		boolean normalized;
		long offset;
		boolean enabled;
		int buffer;
	}

	private static final class Vao {
		final Map<Integer, Attrib> attribs = new HashMap<>();
	}

	private static final class Program {
		int kind = 0; // 1 = NanoVG-style overlay program
		int viewSizeLoc = -1, viewW, viewH;
		int fragLoc = -1;
		float[] fragUniforms;
	}

	private static final Map<Integer, Buffer> BUFFERS = new HashMap<>();
	private static final Map<Integer, Vao> VAOS = new HashMap<>();
	private static final Map<Integer, String> SHADERS = new HashMap<>();
	private static final Map<Integer, Program> PROGRAMS = new HashMap<>();
	private static final Map<String, Integer> UNIFORM_LOCS = new HashMap<>();
	private static int nextBuffer = 1, nextVao = 1, nextShader = 1;
	private static int boundArrayBuffer, boundElementBuffer, boundUniformBuffer, uniformOffset, uniformSize, boundVao, boundProgram;
	private static boolean uniformRangeSet;
	private static boolean colorMaskR = true, colorMaskG = true, colorMaskB = true, colorMaskA = true;
	private static int errorCount;

	private static float f(long bits) {
		return Float.intBitsToFloat((int) bits);
	}

	private static int i(long v) {
		return (int) v;
	}

	private static void putFloat(byte[] data, int offset, float value) {
		ByteBuffer.wrap(data, offset, 4).order(ByteOrder.nativeOrder()).putFloat(value);
	}

	private static void putInt(byte[] data, int offset, int value) {
		ByteBuffer.wrap(data, offset, 4).order(ByteOrder.nativeOrder()).putInt(value);
	}

	private static float readFloat(byte[] data, int offset) {
		return Float.intBitsToFloat((data[offset] & 255) | ((data[offset + 1] & 255) << 8) | ((data[offset + 2] & 255) << 16) | ((data[offset + 3] & 255) << 24));
	}

	private static int readInt(byte[] data, int offset) {
		return (data[offset] & 255) | ((data[offset + 1] & 255) << 8) | ((data[offset + 2] & 255) << 16) | ((data[offset + 3] & 255) << 24);
	}

	private static Buffer buffer(int id) {
		return BUFFERS.computeIfAbsent(id, k -> new Buffer());
	}

	private static Program program(int id) {
		return PROGRAMS.computeIfAbsent(id, k -> new Program());
	}

	public static long call(int op, long a, long b, long c, long d, long e, long f, long g, long h, byte[] data) {
		try {
			return dispatch(op, a, b, c, d, e, f, g, h, data);
		} catch (Throwable error) {
			errorCount++;
			if (errorCount < 40) System.err.println("[compat] gl op " + op + " failed: " + error);
			return 0;
		}
	}

	/** Reused for the values an overlay reads back: a new direct buffer for every read kept the collector busy. */
	private static final FloatBuffer READ_FLOATS = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
	private static final IntBuffer READ_INTS = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asIntBuffer();

	private static long dispatch(int op, long a, long b, long c, long d, long e, long f, long g, long h, byte[] data) {
		switch (op) {
			case 1: GLCompat.glEnable(i(a)); break;
			case 2: GLCompat.glDisable(i(a)); break;
			case 3: return GLCompat.glIsEnabled(i(a)) ? 1 : 0;
			case 4: GLCompat.glBlendFunc(i(a), i(b)); break;
			case 5: GLCompat.glBlendFuncSeparate(i(a), i(b), i(c), i(d)); break;
			case 6: GLCompat.glDepthMask(a != 0); break;
			case 7: GLCompat.glDepthFunc(i(a)); break;
			case 8: GLCompat.glAlphaFunc(i(a), f(b)); break;
			case 9: GLCompat.glCullFace(i(a)); break;
			case 10: GLCompat.glPolygonOffset(f(a), f(b)); break;
			case 11: GLCompat.glShadeModel(i(a)); break;
			case 12: GLCompat.glViewport(i(a), i(b), i(c), i(d)); break;
			case 13: GLCompat.glScissor(i(a), i(b), i(c), i(d)); break;
			case 14: GLCompat.glLineWidth(f(a)); break;
			case 15: GLCompat.glClear(i(a)); break;
			case 16: GLCompat.glClearColor(f(a), f(b), f(c), f(d)); break;
			case 17: GLCompat.glClearDepth(f(a)); break;
			case 18: break;
			case 19: GLCompat.glPushAttrib(i(a)); break;
			case 20: GLCompat.glPopAttrib(); break;
			case 21: GLCompat.glColor4f(f(a), f(b), f(c), f(d)); break;
			case 22: GLCompat.glColor3f(f(a), f(b), f(c)); break;
			case 23: GLCompat.glColor4ub((byte) a, (byte) b, (byte) c, (byte) d); break;
			case 24: GLCompat.glNormal3f(f(a), f(b), f(c)); break;
			case 25: GLCompat.glTexCoord2f(f(a), f(b)); break;
			case 26: GLCompat.glMatrixMode(i(a)); break;
			case 27: GLCompat.glLoadIdentity(); break;
			case 28: GLCompat.glPushMatrix(); break;
			case 29: GLCompat.glPopMatrix(); break;
			case 30: GLCompat.glTranslatef(f(a), f(b), f(c)); break;
			case 31: GLCompat.glScalef(f(a), f(b), f(c)); break;
			case 32: GLCompat.glRotatef(f(a), f(b), f(c), f(d)); break;
			case 33: GLCompat.glOrtho(f(a), f(b), f(c), f(d), f(e), f(f)); break;
			case 34: colorMaskR = a != 0; colorMaskG = b != 0; colorMaskB = c != 0; colorMaskA = d != 0; GLCompat.glColorMask(colorMaskR, colorMaskG, colorMaskB, colorMaskA); break;
			case 35: GLCompat.glBlendEquation(i(a)); break;
			case 36: return integer(i(a));
			case 37: return Float.floatToRawIntBits(GLCompat.glGetFloat(i(a)));
			case 38: return 0;
			case 39: {
				int pname = i(a);
				FloatBuffer out = READ_FLOATS;
				out.clear();
				for (int k = 0; k < 16; k++) out.put(k, 0f);
				GLCompat.glGetFloatv(pname, out);
				out.position(0);
				int count = (pname == 0x0BA6 || pname == 0x0BA7 || pname == 0x0BA8) ? 16
						: (pname == 0x0B00 || pname == 0x0B70) ? 4 : 1;
				for (int k = 0; k < count; k++) putFloat(data, k * 4, out.get(k));
				return count;
			}
			case 41: {
				int pname = i(a);
				IntBuffer out = READ_INTS;
				out.clear();
				for (int k = 0; k < 16; k++) out.put(k, 0);
				GLCompat.glGetIntegerv(pname, out);
				out.position(0);
				int[] values = new int[16];
				for (int k = 0; k < 16; k++) values[k] = out.get(k);
				int fallback = defaultInteger(pname);
				if (fallback != Integer.MIN_VALUE && values[0] == 0) values[0] = fallback;
				int count = (pname == 0x0BA2 || pname == 0x0C10 || pname == 0x0C23) ? 4 : 1;
				for (int k = 0; k < count; k++) putInt(data, k * 4, values[k]);
				return count;
			}
			case 44: GLCompat.glTexParameteri(i(a), i(b), i(c)); break;
			case 45: GLCompat.glTexParameterf(i(a), i(b), f(c)); break;
			case 46: GLCompat.glTexParameteri(i(a), i(b), i(c)); break;
			case 47: GLCompat.glActiveTexture(i(a)); break;
			case 48: GLCompat.glBindTexture(i(a), i(b)); break;
			case 49: return GLCompat.glGenTextures();
			case 50: GLCompat.glDeleteTextures(i(a)); break;
			case 51: GLCompat.glPixelStorei(i(a), i(b)); break;
			case 52: return nextBuffer++;
			case 53:
				if (i(a) == GL_ARRAY_BUFFER) boundArrayBuffer = i(b);
				else if (i(a) == GL_ELEMENT_ARRAY_BUFFER) boundElementBuffer = i(b);
				else if (i(a) == GL_UNIFORM_BUFFER) boundUniformBuffer = i(b);
				break;
			case 54: {
				Buffer buffer;
				if (i(a) == GL_UNIFORM_BUFFER) buffer = buffer(boundUniformBuffer);
				else if (i(a) == GL_ELEMENT_ARRAY_BUFFER) buffer = buffer(boundElementBuffer);
				else buffer = buffer(boundArrayBuffer);
				int size = i(b);
				if (data == null) {
					buffer.data = new byte[size];
				} else {
					buffer.data = java.util.Arrays.copyOf(data, size);
				}
				break;
			}
			case 55: {
				Buffer buffer = i(a) == GL_UNIFORM_BUFFER ? buffer(boundUniformBuffer)
						: (i(a) == GL_ELEMENT_ARRAY_BUFFER ? buffer(boundElementBuffer) : buffer(boundArrayBuffer));
				int offset = i(b), size = i(c);
				if (offset >= 0 && size >= 0 && offset + size <= buffer.data.length && data != null) {
					System.arraycopy(data, 0, buffer.data, offset, Math.min(size, data.length));
				}
				break;
			}
			case 56: BUFFERS.remove(i(a)); break;
			case 57: return nextVao++;
			case 58: boundVao = i(a); break;
			case 59: VAOS.remove(i(a)); break;
			case 60: {
				Vao vao = VAOS.computeIfAbsent(boundVao, k -> new Vao());
				Attrib attrib = vao.attribs.computeIfAbsent(i(a), k -> new Attrib());
				attrib.size = i(b);
				attrib.type = i(c);
				attrib.normalized = d != 0;
				attrib.stride = i(e);
				attrib.offset = f;
				attrib.buffer = boundArrayBuffer;
				break;
			}
			case 61: {
				Vao vao = VAOS.computeIfAbsent(boundVao, k -> new Vao());
				vao.attribs.computeIfAbsent(i(a), k -> new Attrib()).enabled = true;
				break;
			}
			case 62: {
				Vao vao = VAOS.computeIfAbsent(boundVao, k -> new Vao());
				Attrib attrib = vao.attribs.get(i(a));
				if (attrib != null) attrib.enabled = false;
				break;
			}
			case 63: drawElements(i(a), i(b), i(c), false, 0); break;
			case 64: drawElements(i(a), i(b), i(c), true, (int) d); break;
			case 65: {
				int id = nextShader++;
				SHADERS.put(id, "");
				return id;
			}
			case 66: {
				SHADERS.put(i(a), new String(data == null ? new byte[0] : data, java.nio.charset.StandardCharsets.UTF_8));
				break;
			}
			case 67: break;
			case 68: return i(b) == GL_COMPILE_STATUS || i(b) == GL_LINK_STATUS || i(b) == GL_INFO_LOG_LENGTH ? (i(b) == GL_INFO_LOG_LENGTH ? 0 : 1) : 1;
			case 69: {
				int pname = i(b);
				if (pname == GL_LINK_STATUS) return 1;
				if (pname == GL_INFO_LOG_LENGTH) return 0;
				return 1;
			}
			case 70: {
				int id = nextShader++;
				PROGRAMS.put(id, new Program());
				return id;
			}
			case 71: {
				Program p = program(i(a));
				String source = SHADERS.getOrDefault(i(b), "");
				if (source.contains("gl_Position") && (source.contains("viewSize") || source.contains("fpos") || source.contains("vpos") || source.contains("tpos"))) {
					p.kind = 1;
				}
				break;
			}
			case 72: break;
			case 73: break;
			case 74: {
				boundProgram = i(a);
				GLCompat.glUseProgram(0);
				break;
			}
			case 75: {
				String name = data == null ? "" : new String(data, java.nio.charset.StandardCharsets.UTF_8);
				int loc = computeLocation(i(a), name);
				Program p = PROGRAMS.get(i(a));
				if (p != null && (name.equals("viewSize") || name.equals("viewSizePx") || name.equals("uViewSize"))) {
					p.viewSizeLoc = loc;
				}
				if (p != null && name.equals("frag")) p.fragLoc = loc;
				return loc;
			}
			case 76: break;
			case 77: {
				Program p = PROGRAMS.get(boundProgram);
				if (p != null && p.viewSizeLoc == i(a)) {
					p.viewW = (int) Math.round(f(b));
					p.viewH = (int) Math.round(f(c));
				}
				break;
			}
			case 78: break;
			case 79: break;
			case 80: break;
			case 81: {
				String name = data == null ? "" : new String(data, java.nio.charset.StandardCharsets.UTF_8);
				if (name.equals("vertex") || name.equals("aPos")) return 0;
				if (name.equals("tpos") || name.equals("aTexCoord")) return 1;
				if (name.equals("color") || name.equals("aColor")) return 2;
				return 0;
			}
			case 82: GLCompat.glGenerateMipmap(i(a)); break;
			case 83: case 84: case 85: case 86: case 87: break;
			case 88: GLCompat.glBegin(i(a)); break;
			case 130: if (data != null && i(b) > 0) GLCompat.drawPacked(i(a), data, i(b)); break;
			case 89: GLCompat.glEnd(); break;
			case 90: GLCompat.glVertex2f(f(a), f(b)); break;
			case 91: GLCompat.glVertex3f(f(a), f(b), f(c)); break;
			case 92: GLCompat.glTexCoord2d(f(a), f(b)); break;
			case 94: SHADERS.remove(i(a)); break;
			case 95: PROGRAMS.remove(i(a)); break;
			case 96: break;
			case 98: break;
			case 99: GLCompat.glClearColor(f(a), f(b), f(c), f(d)); break;
			case 101: return GLCompat.glGenFramebuffers();
			case 102: GLCompat.glBindFramebuffer(i(a), i(b)); break;
			case 103: GLCompat.glDeleteFramebuffers(i(a)); break;
			case 104: GLCompat.glFramebufferTexture2D(i(a), i(b), i(c), i(d), i(e)); break;
			case 105: return GLCompat.glCheckFramebufferStatus(i(a));
			case 106: return GLCompat.glGenRenderbuffers();
			case 107: GLCompat.glBindRenderbuffer(i(a), i(b)); break;
			case 108: GLCompat.glRenderbufferStorage(i(a), i(b), i(c), i(d)); break;
			case 109: GLCompat.glFramebufferRenderbuffer(i(a), i(b), i(c), i(d)); break;
			case 110: GLCompat.glDeleteRenderbuffers(i(a)); break;
			case 111: {
				Program p = PROGRAMS.get(boundProgram);
				if (p != null && i(a) == p.viewSizeLoc && data != null && data.length >= 8) {
					p.viewW = Math.round(readFloat(data, 0));
					p.viewH = Math.round(readFloat(data, 4));
				}
				break;
			}
			case 112: {
				Program p = PROGRAMS.get(boundProgram);
				if (p != null && i(a) == p.fragLoc && data != null) {
					int count = Math.min(44, data.length / 4);
					if (p.fragUniforms == null) p.fragUniforms = new float[44];
					for (int k = 0; k < count; k++) p.fragUniforms[k] = readFloat(data, k * 4);
				}
				break;
			}
			case 113: return 0;
			case 114: break;
			case 115: {
				if (i(a) == GL_UNIFORM_BUFFER) {
					boundUniformBuffer = i(c);
					uniformOffset = i(d);
					uniformSize = i(e);
					uniformRangeSet = true;
				}
				break;
			}
			default:
				return 0;
		}
		return 0;
	}

	private static int integer(int pname) {
		int value = GLCompat.glGetInteger(pname);
		if (value == 0) {
			int fallback = defaultInteger(pname);
			if (fallback != Integer.MIN_VALUE) return fallback;
		}
		return value;
	}

	private static int defaultInteger(int pname) {
		switch (pname) {
			case 0x8A34: return 256;   // GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT
			case 0x0D33: return 16384; // GL_MAX_TEXTURE_SIZE
			case 0x8869: return 16;    // GL_MAX_VERTEX_ATTRIBS
			case 0x8B4D: return 32;    // GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS
			case 0x8872: return 16;    // GL_MAX_TEXTURE_IMAGE_UNITS
			case 0x8B4A: return 4096;  // GL_MAX_VERTEX_UNIFORM_COMPONENTS
			case 0x8B49: return 4096;  // GL_MAX_FRAGMENT_UNIFORM_COMPONENTS
			case 0x8A2F: return 24;    // GL_MAX_UNIFORM_BUFFER_BINDINGS
			case 0x8A30: return 16384; // GL_MAX_UNIFORM_BLOCK_SIZE
			case 0x8C2B: return 65536; // GL_MAX_TEXTURE_BUFFER_SIZE
			case 0x80E9: return 65536; // GL_MAX_ELEMENTS_INDICES
			case 0x80E8: return 65536; // GL_MAX_ELEMENTS_VERTICES
			case 0x88FF: return 256;   // GL_MAX_ARRAY_TEXTURE_LAYERS
			case 0x8D57: return 1;     // GL_MAX_SAMPLES
			case 0x821B: return 3;     // GL_MAJOR_VERSION
			case 0x821C: return 3;     // GL_MINOR_VERSION
			default: return Integer.MIN_VALUE;
		}
	}

	private static int computeLocation(int prog, String name) {
		String key = prog + ":" + name;
		Integer known = UNIFORM_LOCS.get(key);
		if (known != null) return known;
		int id = UNIFORM_LOCS.size() + 1;
		UNIFORM_LOCS.put(key, id);
		return id;
	}

	private static final class NvgState {
		int type, texType;
		float sa, sb, sc, sd, se, sf;
		float pa, pb, pc, pd, pe, pf;
		float ir, ig, ib, ia, or_, og, ob, oa;
		float sex, sey, ssx, ssy, ex, ey, radius, feather, strokeMult, strokeThr;
	}

	private static float clamp01(float v) {
		return v < 0f ? 0f : (v > 1f ? 1f : v);
	}

	/** One state and one uniform scratch, reused (everything here runs on the game's render thread): a draw allocated both every call. */
	private static final NvgState NVG = new NvgState();
	private static final float[] NVG_UNIFORMS = new float[44];

	private static NvgState decodeNvg(Program p) {
		if (p == null || p.kind != 1) return null;
		float[] s = null;
		if (uniformRangeSet) {
			Buffer buf = BUFFERS.get(boundUniformBuffer);
			if (buf != null && uniformOffset >= 0 && uniformOffset + 176 <= buf.data.length) {
				s = NVG_UNIFORMS;
				for (int k = 0; k < 44; k++) {
					s[k] = (k == 42 || k == 43) ? readInt(buf.data, uniformOffset + k * 4)
							: readFloat(buf.data, uniformOffset + k * 4);
				}
			}
		}
		if (s == null && p.fragUniforms != null) s = p.fragUniforms;
		if (s == null) return null;
		NvgState n = NVG;
		n.sa = s[0]; n.sb = s[1]; n.sc = s[4]; n.sd = s[5]; n.se = s[8]; n.sf = s[9];
		n.pa = s[12]; n.pb = s[13]; n.pc = s[16]; n.pd = s[17]; n.pe = s[20]; n.pf = s[21];
		n.ir = s[24]; n.ig = s[25]; n.ib = s[26]; n.ia = s[27];
		n.or_ = s[28]; n.og = s[29]; n.ob = s[30]; n.oa = s[31];
		n.sex = s[32]; n.sey = s[33]; n.ssx = s[34]; n.ssy = s[35];
		n.ex = s[36]; n.ey = s[37]; n.radius = s[38]; n.feather = s[39];
		n.strokeMult = s[40]; n.strokeThr = s[41]; n.texType = (int) s[42]; n.type = (int) s[43];
		return n;
	}

	private static float boxDistance(float px, float py, NvgState n) {
		float ex = n.ex - n.radius, ey = n.ey - n.radius;
		float dx = Math.abs(px) - ex, dy = Math.abs(py) - ey;
		float sd = Math.min(Math.max(dx, dy), 0f)
				+ (float) Math.hypot(Math.max(dx, 0f), Math.max(dy, 0f)) - n.radius;
		if (n.feather == 0f) return sd <= 0f ? 0f : 1f;
		return clamp01((sd + n.feather * 0.5f) / n.feather);
	}

	private static final float[] STATIONS = new float[4];

	private static final class AttrSlot {
		byte[] data;
		int size, type, stride;
		long offset;
		boolean normalized, enabled;
	}

	private static void fillSlot(Vao vao, int index, AttrSlot slot) {
		Attrib attrib = vao == null ? null : vao.attribs.get(index);
		if (attrib == null || !attrib.enabled) {
			slot.enabled = false;
			return;
		}
		Buffer buffer = buffer(attrib.buffer);
		slot.data = buffer.data;
		slot.size = attrib.size;
		slot.type = attrib.type;
		slot.stride = attrib.stride > 0 ? attrib.stride : attrib.size * sizeOf(attrib.type);
		slot.offset = attrib.offset;
		slot.normalized = attrib.normalized;
		slot.enabled = true;
	}

	private static float readElem(byte[] data, int at, int type, boolean normalized) {
		switch (type) {
			case GL_FLOAT:
				if (at < 0 || at + 4 > data.length) return 0f;
				return Float.intBitsToFloat((data[at] & 255) | ((data[at + 1] & 255) << 8) | ((data[at + 2] & 255) << 16) | ((data[at + 3] & 255) << 24));
			case GL_UNSIGNED_BYTE: {
				if (at < 0 || at >= data.length) return 0f;
				int value = data[at] & 255;
				return normalized ? value / 255f : value;
			}
			case GL_UNSIGNED_SHORT: {
				if (at < 0 || at + 2 > data.length) return 0f;
				int value = (data[at] & 255) | ((data[at + 1] & 255) << 8);
				return normalized ? value / 65535f : value;
			}
			case GL_BYTE:
				if (at < 0 || at >= data.length) return 0f;
				return data[at] / 127f;
			default:
				if (at < 0 || at + 4 > data.length) return 0f;
				return (data[at] & 255) | ((data[at + 1] & 255) << 8) | ((data[at + 2] & 255) << 16) | ((data[at + 3] & 255) << 24);
		}
	}

	/** Scratch arrays and slots for drawElements: every draw used to allocate its index list and three slots. */
	private static int[] orderBuf = new int[0], seqBuf = new int[0];
	private static final AttrSlot SLOT0 = new AttrSlot(), SLOT1 = new AttrSlot(), SLOT2 = new AttrSlot();

	private static int[] orderScratch(int count) {
		if (orderBuf.length < count) orderBuf = new int[Math.max(count, orderBuf.length * 2)];
		return orderBuf;
	}

	private static int[] seqScratch(int count) {
		if (seqBuf.length < count) seqBuf = new int[Math.max(count, seqBuf.length * 2)];
		return seqBuf;
	}

	private static void drawElements(int mode, int first, int count, boolean indexed, int indexOffset) {
		if (!colorMaskR && !colorMaskG && !colorMaskB && !colorMaskA) return;
		Vao vao = VAOS.get(boundVao);
		if (vao == null || vao.attribs.isEmpty()) return;
		int[] order = orderScratch(count);
		if (indexed) {
			Buffer ib = buffer(boundElementBuffer);
			byte[] ind = ib.data;
			for (int k = 0; k < count; k++) {
				int o = indexOffset + k * 2;
				order[k] = (o >= 0 && o + 1 < ind.length) ? ((ind[o] & 0xFF) | ((ind[o + 1] & 0xFF) << 8)) : 0;
			}
		} else {
			for (int k = 0; k < count; k++) order[k] = first + k;
		}
		Program p = PROGRAMS.get(boundProgram);
		int w = p != null && p.viewW > 0 && p.viewH > 0 ? p.viewW : (LegacyDisplay.width > 0 ? LegacyDisplay.width : 1920);
		int h = p != null && p.viewW > 0 && p.viewH > 0 ? p.viewH : (LegacyDisplay.height > 0 ? LegacyDisplay.height : 1080);
		int[] seq;
		// the lists are reused and may be longer than this draw: only the first "used" entries belong to it
		int used = mode == GL_TRIANGLE_FAN || mode == GL_TRIANGLE_STRIP ? Math.max(0, count - 2) * 3 : count;
		if (mode == GL_TRIANGLE_FAN) {
			seq = seqScratch(Math.max(0, count - 2) * 3);
			for (int k = 0; k + 2 < count; k++) {
				seq[k * 3] = order[0];
				seq[k * 3 + 1] = order[k + 1];
				seq[k * 3 + 2] = order[k + 2];
			}
		} else if (mode == GL_TRIANGLE_STRIP) {
			seq = seqScratch(Math.max(0, count - 2) * 3);
			for (int k = 0; k + 2 < count; k++) {
				if ((k & 1) == 0) {
					seq[k * 3] = order[k]; seq[k * 3 + 1] = order[k + 1]; seq[k * 3 + 2] = order[k + 2];
				} else {
					seq[k * 3] = order[k + 1]; seq[k * 3 + 1] = order[k]; seq[k * 3 + 2] = order[k + 2];
				}
			}
		} else {
			seq = order;
		}
		NvgState nvg = decodeNvg(p);
		boolean textured = nvg != null && (nvg.type == 1 || nvg.type == 3);
		boolean wasTex = GLCompat.glIsEnabled(0x0DE1);
		if (nvg != null && textured != wasTex) {
			if (textured) GLCompat.glEnable(0x0DE1); else GLCompat.glDisable(0x0DE1);
		}
		boolean wasCull = GLCompat.glIsEnabled(0x0B44);
		if (wasCull) GLCompat.glDisable(0x0B44);
		GLCompat.glMatrixMode(0x1701);
		GLCompat.glPushMatrix();
		GLCompat.glLoadIdentity();
		GLCompat.glOrtho(0, w, h, 0, -1, 1);
		GLCompat.glMatrixMode(0x1700);
		GLCompat.glPushMatrix();
		GLCompat.glLoadIdentity();
		AttrSlot sp = SLOT0, st = SLOT1, sc = SLOT2;
		fillSlot(vao, 0, sp); fillSlot(vao, 1, st); fillSlot(vao, 2, sc);
		int posStep = sizeOf(sp.type), texStep = sizeOf(st.type), colStep = sizeOf(sc.type);
		GLCompat.glBegin(GL_TRIANGLES);
		// NanoVG strokes (and fill fringes) are triangle strips whose vertex pair spans the ribbon width with
		// texcoords 0..1; the shader turns that into a per-fragment alpha ramp. Fixed-function colour is linear
		// between vertices, so rebuild the ribbon across its width where the ramp changes slope.
		boolean strokeStrip = nvg != null && nvg.type == 0 && mode == GL_TRIANGLE_STRIP && count >= 4 && (count & 1) == 0
				&& st.enabled && st.size > 1 && Math.abs(readAt(st, order[0], 0) - readAt(st, order[1], 0)) > 1e-4f;
		if (strokeStrip) {
			if (nvg.strokeThr <= 0.5f) emitStrokeStrip(nvg, order, count, sp, st);
		} else {
			for (int k = 0; k < used; k++) {
				int index = seq[k];
				float x = 0, y = 0, u = 0, v = 0, r = 1, g = 1, b = 1, a = 1;
				if (sp.enabled) {
					int at = (int) sp.offset + index * sp.stride;
					x = readElem(sp.data, at, sp.type, sp.normalized);
					if (sp.size > 1) y = readElem(sp.data, at + posStep, sp.type, sp.normalized);
				}
				if (st.enabled) {
					int at = (int) st.offset + index * st.stride;
					u = readElem(st.data, at, st.type, st.normalized);
					if (st.size > 1) v = readElem(st.data, at + texStep, st.type, st.normalized);
				}
				if (sc.enabled) {
					int at = (int) sc.offset + index * sc.stride;
					r = readElem(sc.data, at, sc.type, sc.normalized);
					if (sc.size > 1) g = readElem(sc.data, at + colStep, sc.type, sc.normalized);
					if (sc.size > 2) b = readElem(sc.data, at + 2 * colStep, sc.type, sc.normalized);
					if (sc.size > 3) a = readElem(sc.data, at + 3 * colStep, sc.type, sc.normalized);
				}
				if (nvg == null) {
					GLCompat.glColor4f(r, g, b, a);
					GLCompat.glTexCoord2f(u, v);
					GLCompat.glVertex2f(x, y);
				} else {
					emitNvgVertex(nvg, x, y, u, v);
				}
			}
		}
		GLCompat.glEnd();
		GLCompat.glPopMatrix();
		GLCompat.glMatrixMode(0x1701);
		GLCompat.glPopMatrix();
		GLCompat.glMatrixMode(0x1700);
		if (nvg != null && textured != wasTex) {
			if (wasTex) GLCompat.glEnable(0x0DE1); else GLCompat.glDisable(0x0DE1);
		}
		if (wasCull) GLCompat.glEnable(0x0B44);
	}

	private static float readAt(AttrSlot slot, int vertex, int component) {
		if (!slot.enabled || component >= slot.size) return 0f;
		return readElem(slot.data, (int) slot.offset + vertex * slot.stride + component * sizeOf(slot.type), slot.type, slot.normalized);
	}

	private static void emitNvgVertex(NvgState nvg, float x, float y, float u, float v) {
		float scx = nvg.sa * x + nvg.sc * y + nvg.se;
		float scy = nvg.sb * x + nvg.sd * y + nvg.sf;
		float scissor = clamp01(0.5f - (Math.abs(scx) - nvg.sex) * nvg.ssx)
				* clamp01(0.5f - (Math.abs(scy) - nvg.sey) * nvg.ssy);
		float strokeAlpha = Math.min(1f, (1f - Math.abs(u * 2f - 1f)) * nvg.strokeMult) * Math.min(1f, v);
		if (strokeAlpha < nvg.strokeThr) {
			GLCompat.glColor4f(0f, 0f, 0f, 0f);
			GLCompat.glTexCoord2f(u, v);
			GLCompat.glVertex2f(x, y);
			return;
		}
		float ou = u, ov = v, cr, cg, cb, ca;
		if (nvg.type == 0) {
			float px = nvg.pa * x + nvg.pc * y + nvg.pe;
			float py = nvg.pb * x + nvg.pd * y + nvg.pf;
			float d = boxDistance(px, py, nvg);
			float f = strokeAlpha * scissor;
			cr = (nvg.ir + (nvg.or_ - nvg.ir) * d) * f;
			cg = (nvg.ig + (nvg.og - nvg.ig) * d) * f;
			cb = (nvg.ib + (nvg.ob - nvg.ib) * d) * f;
			ca = (nvg.ia + (nvg.oa - nvg.ia) * d) * f;
		} else if (nvg.type == 1) {
			float px = nvg.pa * x + nvg.pc * y + nvg.pe;
			float py = nvg.pb * x + nvg.pd * y + nvg.pf;
			ou = nvg.ex != 0f ? px / nvg.ex : 0f;
			ov = nvg.ey != 0f ? py / nvg.ey : 0f;
			float f = strokeAlpha * scissor;
			cr = nvg.ir * f; cg = nvg.ig * f; cb = nvg.ib * f; ca = nvg.ia * f;
		} else if (nvg.type == 2) {
			cr = 1f; cg = 1f; cb = 1f; ca = 1f;
		} else if (nvg.type == 3) {
			ou = u; ov = v;
			cr = nvg.ir * scissor; cg = nvg.ig * scissor; cb = nvg.ib * scissor; ca = nvg.ia * scissor;
		} else {
			cr = 0f; cg = 0f; cb = 0f; ca = 0f;
		}
		GLCompat.glColor4f(cr, cg, cb, ca);
		GLCompat.glTexCoord2f(ou, ov);
		GLCompat.glVertex2f(x, y);
	}

	private static void emitStrokePoint(NvgState nvg, AttrSlot sp, AttrSlot st, int a, int b, float t, float u) {
		float xa = readAt(sp, a, 0), ya = readAt(sp, a, 1);
		float xb = readAt(sp, b, 0), yb = readAt(sp, b, 1);
		float va = readAt(st, a, 1), vb = readAt(st, b, 1);
		emitNvgVertex(nvg, xa + (xb - xa) * t, ya + (yb - ya) * t, u, va + (vb - va) * t);
	}

	private static void emitStrokeStrip(NvgState nvg, int[] order, int count, AttrSlot sp, AttrSlot st) {
		int pairs = count / 2;
		float[] stations = STATIONS;
		for (int q = 0; q + 1 < pairs; q++) {
			int a0 = order[q * 2], b0 = order[q * 2 + 1], a1 = order[q * 2 + 2], b1 = order[q * 2 + 3];
			float ua = readAt(st, a0, 0), ub = readAt(st, b0, 0);
			float lo = Math.min(ua, ub), hi = Math.max(ua, ub);
			int ns = 0;
			stations[ns++] = lo;
			if (nvg.strokeMult > 1.0001f) {
				float b = 0.5f / nvg.strokeMult, b2 = 1f - b;
				if (b > lo + 1e-4f && b < hi - 1e-4f) stations[ns++] = b;
				if (b2 > lo + 1e-4f && b2 < hi - 1e-4f) stations[ns++] = b2;
			} else if (0.5f > lo + 1e-4f && 0.5f < hi - 1e-4f) {
				stations[ns++] = 0.5f;
			}
			stations[ns++] = hi;
			java.util.Arrays.sort(stations, 0, ns);
			float d0 = ub - ua;
			float ua1 = readAt(st, a1, 0), ub1 = readAt(st, b1, 0);
			float d1 = ub1 - ua1;
			for (int s = 0; s + 1 < ns; s++) {
				float us = stations[s], ue = stations[s + 1];
				float ts = Math.abs(d0) > 1e-5f ? (us - ua) / d0 : 0.5f;
				float te = Math.abs(d0) > 1e-5f ? (ue - ua) / d0 : 0.5f;
				float ts1 = Math.abs(d1) > 1e-5f ? (us - ua1) / d1 : 0.5f;
				float te1 = Math.abs(d1) > 1e-5f ? (ue - ua1) / d1 : 0.5f;
				emitStrokePoint(nvg, sp, st, a0, b0, ts, us);
				emitStrokePoint(nvg, sp, st, a0, b0, te, ue);
				emitStrokePoint(nvg, sp, st, a1, b1, ts1, us);
				emitStrokePoint(nvg, sp, st, a0, b0, te, ue);
				emitStrokePoint(nvg, sp, st, a1, b1, te1, ue);
				emitStrokePoint(nvg, sp, st, a1, b1, ts1, us);
			}
		}
	}

	private static int sizeOf(int type) {
		switch (type) {
			case GL_UNSIGNED_BYTE: case GL_BYTE: return 1;
			case GL_UNSIGNED_SHORT: case GL_SHORT: return 2;
			case GL_UNSIGNED_INT: case GL_INT: case GL_FLOAT: return 4;
			default: return 4;
		}
	}

	public static String callString(int op, long a, long b) {
		try {
			if (op == 200) return GLCompat.glGetString((int) a);
		} catch (Throwable ignored) {
		}
		return "";
	}

	/** glTexImage2D (which=0) / glTexSubImage2D (which=1). */
	public static long texImage(int which, int target, int level, int internalFormat, int width, int height,
			int border, int format, int type, int x, int y, byte[] data) {
		try {
			ByteBuffer pixels = null;
			if (data != null) {
				pixels = ByteBuffer.allocateDirect(data.length).order(ByteOrder.nativeOrder());
				pixels.put(data);
				pixels.position(0);
			}
			if (which == 0) {
				GLCompat.glTexImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
				if (internalFormat == 0x1903 && format == 0x1903) { // GL_RED: NanoVG reads the red channel as alpha
					IntBuffer sw = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder()).asIntBuffer();
					sw.put(0x1903).put(0x1903).put(0x1903).put(0x1903).flip();
					GLCompat.glTexParameteriv(target, 0x8E46, sw);
				}
			} else {
				GLCompat.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
			}
		} catch (Throwable error) {
			errorCount++;
			if (errorCount < 40) System.err.println("[compat] texImage failed: " + error);
		}
		return 0;
	}
}
