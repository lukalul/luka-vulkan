package yt.ren.astatine.compat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.system.MemoryUtil;
import yt.ren.astatine.Native;
import yt.ren.astatine.render.GL;
import yt.ren.astatine.render.GLCapabilities;
import yt.ren.astatine.render.GLState;
import yt.ren.astatine.shaderpack.WorldDraws;

/**
 * OpenGL entry points for mods that call LWJGL directly. There is no OpenGL context under this renderer, so
 * {@link GLCompatPlugin} rewrites LWJGL's GL classes: a public static method here with the same name and descriptor
 * as a GL method replaces it, and every other GL method becomes a no-op returning zero, so no call can reach a missing
 * driver and abort the JVM. Custom GLSL shaders and raw framebuffers are therefore inert, not translated.
 *
 * <p>Everything here runs on the game thread, the same thread that writes the renderer's command stream.
 */
public final class GLCompat {
	// luka: per-call and per-vertex trace strings are diagnostics only; off in release
	private static final boolean TRACE = false;
	private static final int STRIDE = 28;

	// Rolling trace of the last 500 lines of the generic vertex path (D:/Temp/astatine-gltrace.log).
	private static boolean uniTraceStarted;
	private static int uniTraceLines;

	private static final java.util.HashSet<String> UNI_SEEN = new java.util.HashSet<>();

	private static synchronized void uniTrace(String line) {
		try {
			if (!uniTraceStarted) {
				uniTraceStarted = true;
				java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-uni.log"), "");
			}
			if (uniTraceLines >= 800) return;
			if (!UNI_SEEN.add(line)) return;
			uniTraceLines++;
			java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-uni.log"), line + "\n",
					java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		} catch (Throwable ignored) {
		}
	}

	private static boolean fboTraceStarted;

	private static synchronized void fboTrace(String line) {
		try {
			if (!fboTraceStarted) {
				fboTraceStarted = true;
				java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-fbo.log"), "");
			}
			java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-fbo.log"), line + "\n",
					java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		} catch (Throwable ignored) {
		}
	}

	private static final int GL_TRACE_MAX = 1200;
	private static final java.util.ArrayList<String> GL_TRACE = new java.util.ArrayList<>();
	private static long glTraceFlushed;
	private static boolean glTraceHooked;
	private static int lastScissorX, lastScissorY, lastScissorW = -1, lastScissorH;

	private static synchronized void glTrace(String line) {
		try {
			if (!(line.startsWith("draw ") || line.startsWith("mat ") || line.startsWith("elem[")
					|| line.startsWith("getUni") || line.startsWith("link ") || line.startsWith("viewport ")
					|| line.startsWith("fbo ") || line.startsWith("scissor ") || line.startsWith("clear "))) return;
			if (!glTraceHooked) {
				glTraceHooked = true;
				Runtime.getRuntime().addShutdownHook(new Thread(GLCompat::flushTrace, "astatine-gl-trace"));
				flushTrace();
			}
			if (GL_TRACE.size() >= GL_TRACE_MAX) GL_TRACE.remove(0);
			GL_TRACE.add(line);
			long now = System.currentTimeMillis();
			if (now - glTraceFlushed > 1000) flushTrace();
		} catch (Throwable ignored) {
		}
	}

	private static synchronized void flushTrace() {
		try {
			glTraceFlushed = System.currentTimeMillis();
			StringBuilder out = new StringBuilder(GL_TRACE.size() * 200);
			for (String line : GL_TRACE) out.append(line).append('\n');
			java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-gltrace.log"), out.toString());
		} catch (Throwable ignored) {
		}
	}

	private GLCompat() {
	}

	// ---- capabilities and fixed state ----

	private static final Map<Integer, Boolean> TRACE_CAPS = new HashMap<>();

	private static void traceCap(int capability, boolean on) {
		if (capability != 0x0BE2 && capability != 0x0B71 && capability != 0x0C11 && capability != 0x0B90
				&& capability != 0x0B44 && capability != 0x0BC0) return;
		Boolean was = TRACE_CAPS.put(capability, on);
		if (was == null || was != on) if (TRACE) glTrace("cap " + capability + "=" + on);
	}

	public static void glEnable(int capability) {
		traceCap(capability, true);
		GL.enable(capability);
	}

	public static void glDisable(int capability) {
		traceCap(capability, false);
		GL.disable(capability);
	}

	public static boolean glIsEnabled(int capability) {
		return GL.isEnabled(capability);
	}

	public static void glBlendEquation(int mode) {
		GL.blendEquation(mode == 0x8008); // GL_MAX; other equations are treated as add
	}


	private static boolean stateTraceStarted;
	private static final java.util.HashSet<String> STATE_SEEN = new java.util.HashSet<>();

	private static synchronized void stateTrace(String line) {
		try {
			if (STATE_SEEN.size() >= 400) return;
			StackTraceElement[] st = Thread.currentThread().getStackTrace();
			String vape = null;
			StringBuilder frames = new StringBuilder();
			for (StackTraceElement e : st) {
				String c = e.getClassName();
				if (!c.startsWith("a.")) continue;
				if (vape == null) vape = c + "." + e.getMethodName() + ":" + e.getLineNumber();
				frames.append(" <- ").append(c).append('.').append(e.getMethodName()).append(':').append(e.getLineNumber());
				if (frames.length() > 260) break;
			}
			if (vape == null) return;
			String key = line + " @ " + vape;
			if (!STATE_SEEN.add(key)) return;
			if (!stateTraceStarted) {
				stateTraceStarted = true;
				java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-state.log"), "");
			}
			java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-state.log"),
					line + frames + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		} catch (Throwable ignored) {
		}
	}

	public static void glBlendFunc(int source, int destination) {
		if (TRACE) stateTrace("blendFunc " + source + "," + destination);
		GL.blendFunc(source, destination, source, destination);
	}

	public static void glBlendFuncSeparate(int sourceColor, int destinationColor, int sourceAlpha, int destinationAlpha) {
		if (TRACE) stateTrace("blendFuncSeparate " + sourceColor + "," + destinationColor + "," + sourceAlpha + "," + destinationAlpha);
		GL.blendFunc(sourceColor, destinationColor, sourceAlpha, destinationAlpha);
	}

	public static void glAlphaFunc(int function, float reference) {
		GL.alphaFunc(function, reference);
	}

	public static void glDepthMask(boolean mask) {
		if (!mask) if (TRACE) stateTrace("depthMask false");
		GL.depthMask(mask);
	}

	public static void glDepthFunc(int function) {
		GL.depthFunc(function);
	}

	private static boolean colorMaskR = true, colorMaskG = true, colorMaskB = true, colorMaskA = true;

	public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
		if (TRACE) stateTrace("colorMask " + red + "," + green + "," + blue + "," + alpha);
		colorMaskR = red;
		colorMaskG = green;
		colorMaskB = blue;
		colorMaskA = alpha;
		GL.colorMask(red, green, blue, alpha);
	}

	public static void glCullFace(int face) {
		GL.cullFace(face);
	}

	public static void glPolygonOffset(float factor, float units) {
		GL.polygonOffset(factor, units);
	}

	public static void glShadeModel(int mode) {
		GL.shadeModel(mode);
	}

	private static int lastViewportX, lastViewportY, lastViewportW = -1, lastViewportH;

	public static void glViewport(int x, int y, int width, int height) {
		if (x != lastViewportX || y != lastViewportY || width != lastViewportW || height != lastViewportH) {
			lastViewportX = x;
			lastViewportY = y;
			lastViewportW = width;
			lastViewportH = height;
			if (TRACE) glTrace("viewport " + x + "," + y + "," + width + "," + height);
		}
		GL.viewport(x, y, width, height);
	}

	public static void glScissor(int x, int y, int width, int height) {
		if (x != lastScissorX || y != lastScissorY || width != lastScissorW || height != lastScissorH) {
			lastScissorX = x;
			lastScissorY = y;
			lastScissorW = width;
			lastScissorH = height;
			if (TRACE) glTrace("scissor " + x + "," + y + "," + width + "," + height);
		}
		GL.scissor(x, y, width, height);
	}

	public static void glLineWidth(float width) {
		GL.lineWidth(width);
	}

	private static int lastFboTarget = -1, lastFboId = -1;

	public static void glClear(int mask) {
		if (TRACE) glTrace("clear mask=" + mask + " fbo=" + idOf(boundFbo));
		GL.clear(mask);
	}

	public static void glClearColor(float red, float green, float blue, float alpha) {
		GL.clearColor(red, green, blue, alpha);
	}

	public static void glClearDepth(double depth) {
		GL.clearDepth((float) depth);
	}

	public static void glPushAttrib(int mask) {
		GL.pushAttributes(mask);
	}

	public static void glPopAttrib() {
		GL.popAttributes();
	}

	// ---- current vertex attributes ----

	public static void glColor4f(float red, float green, float blue, float alpha) {
		if (red != 1f || green != 1f || blue != 1f || alpha != 1f) if (TRACE) stateTrace("color4f " + red + "," + green + "," + blue + "," + alpha);
		GL.color(red, green, blue, alpha);
	}

	public static void glColor3f(float red, float green, float blue) {
		if (red != 1f || green != 1f || blue != 1f) if (TRACE) stateTrace("color3f " + red + "," + green + "," + blue);
		GL.color(red, green, blue, 1f);
	}

	public static void glColor4d(double red, double green, double blue, double alpha) {
		if (red != 1.0 || green != 1.0 || blue != 1.0 || alpha != 1.0) if (TRACE) stateTrace("color4d " + red + "," + green + "," + blue + "," + alpha);
		GL.color((float) red, (float) green, (float) blue, (float) alpha);
	}

	public static void glColor3d(double red, double green, double blue) {
		if (red != 1.0 || green != 1.0 || blue != 1.0) if (TRACE) stateTrace("color3d " + red + "," + green + "," + blue);
		GL.color((float) red, (float) green, (float) blue, 1f);
	}

	public static void glColor4ub(byte red, byte green, byte blue, byte alpha) {
		if (TRACE) stateTrace("color4ub " + (red & 0xFF) + "," + (green & 0xFF) + "," + (blue & 0xFF) + "," + (alpha & 0xFF));
		GL.color((red & 255) / 255f, (green & 255) / 255f, (blue & 255) / 255f, (alpha & 255) / 255f);
	}

	public static void glNormal3f(float x, float y, float z) {
		GL.normal(x, y, z);
	}

	public static void glTexCoord2f(float s, float t) {
		currentS = s;
		currentT = t;
		if (!inBegin) GL.texCoord(0, s, t);
	}

	public static void glTexCoord2d(double s, double t) {
		glTexCoord2f((float) s, (float) t);
	}

	public static void glMultiTexCoord2f(int unit, float s, float t) {
		GL.texCoord(unit & 7, s, t);
	}

	// ---- matrices ----

	public static void glMatrixMode(int mode) {
		if (TRACE) uniTrace("matrixMode " + mode);
		GL.matrixMode(mode);
	}

	public static void glLoadIdentity() {
		if (TRACE) uniTrace("loadIdentity");
		GL.loadIdentity();
	}

	public static void glPushMatrix() {
		if (TRACE) uniTrace("pushMatrix");
		GL.pushMatrix();
	}

	public static void glPopMatrix() {
		if (TRACE) uniTrace("popMatrix");
		GL.popMatrix();
	}

	public static void glTranslatef(float x, float y, float z) {
		if (TRACE) uniTrace("translate " + fmt(x) + "," + fmt(y) + "," + fmt(z));
		GL.translate(x, y, z);
	}

	public static void glTranslated(double x, double y, double z) {
		if (TRACE) uniTrace("translate " + fmt((float) x) + "," + fmt((float) y) + "," + fmt((float) z));
		GL.translate((float) x, (float) y, (float) z);
	}

	public static void glScalef(float x, float y, float z) {
		if (TRACE) uniTrace("scale " + fmt(x) + "," + fmt(y) + "," + fmt(z));
		GL.scale(x, y, z);
	}

	public static void glScaled(double x, double y, double z) {
		if (TRACE) uniTrace("scale " + fmt((float) x) + "," + fmt((float) y) + "," + fmt((float) z));
		GL.scale((float) x, (float) y, (float) z);
	}

	public static void glRotatef(float angle, float x, float y, float z) {
		GL.rotate(angle, x, y, z);
	}

	public static void glRotated(double angle, double x, double y, double z) {
		GL.rotate((float) angle, (float) x, (float) y, (float) z);
	}

	public static void glOrtho(double left, double right, double bottom, double top, double near, double far) {
		if (TRACE) uniTrace("ortho " + fmt((float) left) + "," + fmt((float) right) + "," + fmt((float) bottom) + "," + fmt((float) top));
		GL.ortho((float) left, (float) right, (float) bottom, (float) top, (float) near, (float) far);
	}

	public static void glMultMatrix(FloatBuffer matrix) {
		FloatBuffer m = matrix.duplicate();
		if (m.remaining() >= 16) if (TRACE) uniTrace("multMatrix " + fmt(m.get(m.position())) + "," + fmt(m.get(m.position() + 5)) + ","
				+ fmt(m.get(m.position() + 12)) + "," + fmt(m.get(m.position() + 13)));
		GL.multMatrix(MemoryUtil.memAddress(matrix));
	}

	public static void glMultMatrixf(FloatBuffer matrix) {
		glMultMatrix(matrix);
	}

	// ---- textures ----

	public static void glActiveTexture(int unit) {
		GL.activeTexture(unit - 0x84C0); // the renderer takes a plain unit index, GL passes GL_TEXTURE0 + index
	}

	public static void glBindTexture(int target, int name) {
		TextureNames.ensure(name); // luka: a name with no texture yet gets one, as OpenGL does on first bind
		GL.bindTexture(TextureNames.handle(name));
	}

	public static void glTexParameteri(int target, int name, int value) {
		if (name >= 0x8E42 && name <= 0x8E45) { // luka: GL_TEXTURE_SWIZZLE_R..A, applied to the picture's pixels here
			swizzle(name, value);
			return;
		}
		glTexParameterf(target, name, value);
	}

	public static void glTexParameterf(int target, int name, float value) {
		TEXTURES.computeIfAbsent(TextureNames.current(), key -> new Tex()).parameters.put(name, value);
		GL.textureParameter(name, value);
	}

	public static void glCopyTexSubImage2D(int target, int level, int destinationX, int destinationY, int x, int y, int width, int height) {
		// luka: OpenGL copies from the read framebuffer; the renderer copies from the target it draws into
		long draw = GL.framebufferValue(), read = GL.readFramebufferValue();
		if (read != draw) GL.bindDrawFramebuffer(read);
		Native.copyFromTarget(level, destinationX, destinationY, x, y, width, height);
		if (read != draw) {
			GL.bindDrawFramebuffer(draw);
			GL.bindReadFramebuffer(read);
		}
	}

	// luka: what a texture holds, for mods that check an allocation (GL_TEXTURE_WIDTH and so on)
	public static int glGetTexLevelParameteri(int target, int level, int name) {
		int texture = TextureNames.current();
		Tex tex = TEXTURES.get(texture);
		switch (name) {
			case 0x1000: // GL_TEXTURE_WIDTH
				if (tex != null && tex.width > 0) return tex.width >> level;
				return TextureNames.has(texture) ? Native.textureWidth(TextureNames.handle(texture)) >> level : 0;
			case 0x1001: // GL_TEXTURE_HEIGHT
				if (tex != null && tex.height > 0) return tex.height >> level;
				return TextureNames.has(texture) ? Native.textureHeight(TextureNames.handle(texture)) >> level : 0;
			case 0x8071: // GL_TEXTURE_DEPTH
				return 1;
			case 0x1003: // GL_TEXTURE_INTERNAL_FORMAT
				return tex != null && tex.floating ? 0x881A : 0x8058; // GL_RGBA16F, GL_RGBA8
			default:
				return 0;
		}
	}

	public static void glGetTexLevelParameteriv(int target, int level, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetTexLevelParameteri(target, level, name));
	}

	public static void glGetTexLevelParameter(int target, int level, int name, IntBuffer destination) {
		glGetTexLevelParameteriv(target, level, name, destination);
	}

	// ---- queries ----

	public static int glGetError() {
		return 0;
	}

	public static String glGetString(int name) {
		return GLCapabilities.string(name);
	}

	public static int glGetInteger(int name) {
		int result = glGetIntegerRaw(name);
		if (TRACE) uniTrace("getInt 0x" + Integer.toHexString(name) + " -> " + result);
		return result;
	}

	private static int glGetIntegerRaw(int name) {
		switch (name) {
			case 0x8CA6: // GL_FRAMEBUFFER_BINDING / GL_DRAW_FRAMEBUFFER_BINDING
				return currentFramebufferId();
			case 0x8CAA: // GL_READ_FRAMEBUFFER_BINDING
				return framebufferId(GL.readFramebufferValue());
			// luka: the window is the back buffer, a framebuffer draws into its first colour attachment
			case 0x0C01: // GL_DRAW_BUFFER
				return GL.framebufferValue() == 0L ? 0x0405 : 0x8CE0;
			case 0x0C02: // GL_READ_BUFFER
				return GL.readFramebufferValue() == 0L ? 0x0405 : 0x8CE0;
			case 0x8CA7: // GL_RENDERBUFFER_BINDING
				return boundRenderbuffer;
			case 0x8B8D: // GL_CURRENT_PROGRAM
				return currentProgram;
			case 0x8069: // GL_TEXTURE_BINDING_2D
				return TextureNames.current();
			case 0x0BA0: // GL_MATRIX_MODE
				return GL.matrixModeValue();
			case 0x84E0: // GL_ACTIVE_TEXTURE
				return 0x84C0 + GL.activeUnit();
			case 0x0D33: // GL_MAX_TEXTURE_SIZE
				return 16384;
			// luka: mods read these to put state back afterwards, so answering 0 would restore a broken state
			case 0x80C9: // GL_BLEND_SRC_RGB
			case 0x0BE1: // GL_BLEND_SRC
				return GL.blendValue(0);
			case 0x80C8: // GL_BLEND_DST_RGB
			case 0x0BE0: // GL_BLEND_DST
				return GL.blendValue(1);
			case 0x80CB: // GL_BLEND_SRC_ALPHA
				return GL.blendValue(2);
			case 0x80CA: // GL_BLEND_DST_ALPHA
				return GL.blendValue(3);
			case 0x0BC1: // GL_ALPHA_TEST_FUNC
				return GL.alphaFunctionValue();
			case 0x0B74: // GL_DEPTH_FUNC
				return GL.depthFunctionValue();
			case 0x0B72: // GL_DEPTH_WRITEMASK
				return GL.depthMaskValue() ? 1 : 0;
			case 0x0C23: // GL_COLOR_WRITEMASK (red channel for the scalar form)
				return colorMaskR ? 1 : 0;
			case 0x0B45: // GL_CULL_FACE_MODE
				return GL.cullFaceValue();
			default:
				return 0;
		}
	}

	public static void glGetInteger(int name, IntBuffer destination) {
		if (name == 0x0BA2) { // GL_VIEWPORT
			GLState.readViewport(MemoryUtil.memAddress(destination));
			int at = destination.position();
			if (TRACE) uniTrace("getViewport " + destination.get(at) + "," + destination.get(at + 1) + "," + destination.get(at + 2)
					+ "," + destination.get(at + 3));
		} else if (name == 0x0C23) { // GL_COLOR_WRITEMASK: four separate booleans
			int at = destination.position();
			int[] mask = {colorMaskR ? 1 : 0, colorMaskG ? 1 : 0, colorMaskB ? 1 : 0, colorMaskA ? 1 : 0};
			for (int i = 0; i < 4 && at + i < destination.limit(); i++) destination.put(at + i, mask[i]);
		} else {
			destination.put(destination.position(), glGetInteger(name));
		}
	}

	public static void glGetIntegerv(int name, IntBuffer destination) {
		glGetInteger(name, destination);
	}

	public static boolean glGetBoolean(int name) {
		switch (name) {
			case 0x0B72: // GL_DEPTH_WRITEMASK
				return GL.depthMaskValue();
			case 0x0C23: // GL_COLOR_WRITEMASK
				return colorMaskR;
			default:
				return false;
		}
	}

	public static void glGetBoolean(int name, ByteBuffer destination) {
		int at = destination.position();
		if (name == 0x0C23) { // GL_COLOR_WRITEMASK
			boolean[] mask = {colorMaskR, colorMaskG, colorMaskB, colorMaskA};
			for (int i = 0; i < 4 && at + i < destination.limit(); i++) destination.put(at + i, (byte) (mask[i] ? 1 : 0));
			return;
		}
		destination.put(at, (byte) (glGetBoolean(name) ? 1 : 0));
	}

	public static float glGetFloat(int name) {
		float result;
		if (name == 0x0BC2) result = GL.alphaReferenceValue(); // GL_ALPHA_TEST_REF
		else result = name == 0x0B21 ? GL.lineWidthValue() : 0f;
		if (TRACE) uniTrace("getFloat 0x" + Integer.toHexString(name) + " -> " + fmt(result));
		return result;
	}

	public static void glGetFloat(int name, FloatBuffer destination) {
		switch (name) {
			case 0x0BA6: // GL_MODELVIEW_MATRIX
			case 0x0BA7: // GL_PROJECTION_MATRIX
			case 0x0BA8: // GL_TEXTURE_MATRIX
				GLState.readMatrix(name, MemoryUtil.memAddress(destination));
				{
					FloatBuffer m = destination.duplicate();
					if (m.remaining() >= 16) if (TRACE) uniTrace("getMatrix 0x" + Integer.toHexString(name) + " " + fmt(m.get(m.position()))
							+ "," + fmt(m.get(m.position() + 5)) + "," + fmt(m.get(m.position() + 12)) + ","
							+ fmt(m.get(m.position() + 13)));
				}
				break;
			case 0x0B00: { // GL_CURRENT_COLOR
				int at = destination.position();
				for (int i = 0; i < 4; i++) destination.put(at + i, GL.currentColor[i]);
				break;
			}
			default:
				destination.put(destination.position(), glGetFloat(name));
				break;
		}
	}

	public static void glGetFloatv(int name, FloatBuffer destination) {
		glGetFloat(name, destination);
	}

	// ---- textures and framebuffers created by mods ----

	private static final class Tex {
		int width, height;
		boolean floating;
		boolean ownedByFramebuffer;
		final Map<Integer, Float> parameters = new HashMap<>();
		/** luka: the internal format given to glTexImage2D (alpha / luminance / red pictures are shown differently). */
		int internalFormat = 0x1908;
		/** luka: GL_TEXTURE_SWIZZLE_R/G/B/A, as GL source names (identity by default). */
		final int[] swizzle = {0x1903, 0x1904, 0x1905, 0x1906};
		/** luka: RGBA copy of a one- or two-component picture, so a swizzle set after the upload can be applied. */
		byte[] copy;
	}

	// luka: unpack layout for glTexImage2D / glTexSubImage2D (glPixelStorei)
	private static int unpackAlignment = 4, unpackRowLength, unpackSkipRows, unpackSkipPixels;

	private static final class Fbo {
		long handle;
		int color;
		int colorRenderbuffer; // luka: a renderbuffer as the colour attachment instead of a texture
		boolean depth;
		/** luka: the renderer could not make it (out of memory, too large); tried again once the attachments change. */
		boolean failed;
	}

	private static boolean framebufferFailurePrinted;

	// luka: renderbuffers are storage sizes; the renderer's framebuffer holds the image
	private record Renderbuffer(int width, int height, int format) {
	}

	private static final Map<Integer, Renderbuffer> RENDERBUFFERS = new HashMap<>();
	private static int boundRenderbuffer;
	/** luka: the framebuffer bound for reading when it is not the one drawn into (GL_READ_FRAMEBUFFER). */
	private static Fbo readFbo;

	private static final Map<Integer, Tex> TEXTURES = new HashMap<>();
	private static final Map<Integer, Fbo> FRAMEBUFFERS = new HashMap<>();
	private static final Map<Long, Integer> FRAMEBUFFER_IDS = new HashMap<>();
	private static int nextFramebuffer = 1;
	private static int nextRenderbuffer = 1;
	private static Fbo boundFbo;
	private static long mainFramebuffer;

	/** Gives a renderer framebuffer an OpenGL-style id so mods can save and restore it. */
	public static int registerFramebuffer(long handle) {
		Integer known = FRAMEBUFFER_IDS.get(handle);
		if (known != null) return known;
		if (mainFramebuffer == 0L) mainFramebuffer = handle; // the game creates its main render target first
		int id = nextFramebuffer++;
		Fbo fbo = new Fbo();
		fbo.handle = handle;
		FRAMEBUFFERS.put(id, fbo);
		FRAMEBUFFER_IDS.put(handle, id);
		return id;
	}

	/**
	 * luka: a render target's renderer framebuffer is about to be freed (the game resizes or goes fullscreen and makes a
	 * new one). Forget its id, and stop using it as the main framebuffer: a read of framebuffer 0 would otherwise copy
	 * from freed memory. The next target the game creates, its new main one, takes over.
	 */
	public static void framebufferReleased(long handle) {
		if (handle == 0L) return;
		Integer id = FRAMEBUFFER_IDS.remove(handle);
		if (id != null) {
			Fbo fbo = FRAMEBUFFERS.remove(id);
			if (fbo != null && fbo == boundFbo) boundFbo = null;
			if (fbo != null && fbo == readFbo) readFbo = null;
			// the name given to its picture must not outlive it (a mod may have kept the name)
			Tex color = fbo == null || fbo.color == 0 ? null : TEXTURES.get(fbo.color);
			if (color != null && color.ownedByFramebuffer) {
				TEXTURES.remove(fbo.color);
				TextureNames.remove(fbo.color);
			}
		}
		if (handle == mainFramebuffer) mainFramebuffer = 0L;
	}

	private static int currentFramebufferId() {
		return framebufferId(GL.framebufferValue());
	}

	private static int framebufferId(long handle) {
		return handle == 0L ? 0 : registerFramebuffer(handle);
	}

	public static int glGenTextures() {
		int name = TextureNames.allocate();
		TextureNames.put(name, Native.textureCreate());
		return name;
	}

	public static void glDeleteTextures(int name) {
		Tex tex = TEXTURES.remove(name);
		if (tex == null || !tex.ownedByFramebuffer) {
			if (TextureNames.has(name)) Native.textureDetach(TextureNames.handle(name));
		}
		TextureNames.remove(name);
	}

	public static void glTexImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, ByteBuffer pixels) {
		if (level != 0) return;
		int name = TextureNames.current();
		Tex tex = TEXTURES.computeIfAbsent(name, key -> new Tex());
		tex.width = width;
		tex.height = height;
		tex.internalFormat = internalFormat;
		tex.copy = null;
		tex.floating = internalFormat == 0x881A; // GL_RGBA16F: storage comes with its framebuffer
		if (tex.floating) return;
		if (!TextureNames.has(name)) {
			TextureNames.put(name, Native.textureCreate());
			GL.bindTexture(TextureNames.handle(name));
		}
		long handle = TextureNames.handle(name);
		Native.textureAllocate(handle, width, height);
		if (pixels == null) return;
		upload(tex, handle, 0, 0, width, height, format, type, pixels);
	}

	// luka (2026-12-04, overlays such as Loam drew their text as solid boxes): mods upload pictures in every format GL 1-3
	// knows, often one byte per pixel (GL_ALPHA / GL_RED font atlases) and in parts (glTexSubImage2D, which did nothing
	// here). Everything is turned into the renderer's BGRA8 the way OpenGL's fixed pipeline would show it.

	public static void glTexImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, IntBuffer pixels) {
		glTexImage2D(target, level, internalFormat, width, height, border, format, type, pixels == null ? null : bytesOf(pixels));
	}

	public static void glTexImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, long pixels) {
		// a pixel buffer offset (or none): the picture is allocated, its contents are not read
		glTexImage2D(target, level, internalFormat, width, height, border, format, type, (ByteBuffer) null);
	}

	public static void glTexSubImage2D(int target, int level, int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
		if (level != 0 || pixels == null || width <= 0 || height <= 0) return;
		int name = TextureNames.current();
		if (!TextureNames.has(name)) return;
		long handle = TextureNames.handle(name);
		Tex tex = TEXTURES.get(name);
		if (tex == null) { // a picture the game allocated itself (TextureUtil): RGBA, its size from the renderer
			tex = new Tex();
			tex.width = Native.textureWidth(handle);
			tex.height = Native.textureHeight(handle);
			if (tex.width <= 0 || tex.height <= 0) return;
			TEXTURES.put(name, tex);
		}
		if (tex.floating || x < 0 || y < 0 || x + width > tex.width || y + height > tex.height) return;
		upload(tex, handle, x, y, width, height, format, type, pixels);
	}

	public static void glTexSubImage2D(int target, int level, int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
		if (pixels != null) glTexSubImage2D(target, level, x, y, width, height, format, type, bytesOf(pixels));
	}

	public static void glTexParameteriv(int target, int name, IntBuffer values) {
		if (name == 0x8E46 && values != null && values.remaining() >= 4) { // GL_TEXTURE_SWIZZLE_RGBA
			int at = values.position();
			for (int i = 0; i < 4; i++) swizzle(0x8E42 + i, values.get(at + i));
		} else if (values != null && values.hasRemaining()) {
			glTexParameteri(target, name, values.get(values.position()));
		}
	}

	private static ByteBuffer bytesOf(IntBuffer pixels) {
		return MemoryUtil.memByteBuffer(MemoryUtil.memAddress(pixels), pixels.remaining() * 4).order(ByteOrder.nativeOrder());
	}

	/** Components per pixel for a GL pixel format, 0 for one not handled. */
	private static int components(int format) {
		switch (format) {
			case 0x1903: case 0x1904: case 0x1905: case 0x1906: case 0x1909: return 1; // RED GREEN BLUE ALPHA LUMINANCE
			case 0x190A: case 0x8227: return 2; // LUMINANCE_ALPHA, RG
			case 0x1907: case 0x80E0: return 3; // RGB, BGR
			case 0x1908: case 0x80E1: return 4; // RGBA, BGRA
			default: return 0;
		}
	}

	/** The picture's base format as the fixed pipeline sees it: 1 alpha, 2 luminance, 3 luminance+alpha, 4 intensity, 5 red, 6 red+green, 7 rgb, 0 rgba. */
	private static int base(int internalFormat) {
		switch (internalFormat) {
			case 0x1906: case 0x803B: case 0x803C: case 0x803D: case 0x803E: return 1;
			case 1: case 0x1909: case 0x803F: case 0x8040: case 0x8041: case 0x8042: return 2;
			case 2: case 0x190A: case 0x8043: case 0x8044: case 0x8045: case 0x8046: case 0x8047: case 0x8048: return 3;
			case 0x8049: case 0x804A: case 0x804B: case 0x804C: case 0x804D: return 4;
			case 0x1903: case 0x8229: case 0x822A: return 5;
			case 0x8227: case 0x822B: case 0x822C: return 6;
			case 3: case 0x1907: case 0x804F: case 0x8050: case 0x8051: case 0x8052: case 0x8053: case 0x8054: case 0x8C40: case 0x8C41: return 7;
			default: return 0;
		}
	}

	/** Reads width x height pixels from the unpack layout, converts them and sends them to the renderer. */
	private static void upload(Tex tex, long handle, int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
		int components = components(format);
		boolean packed = type == 0x8367 || type == 0x8035; // GL_UNSIGNED_INT_8_8_8_8(_REV)
		if (components == 0 || !(type == 0x1401 || type == 0x1400 || packed && components == 4)) return;
		int pixelBytes = components;
		int rowPixels = unpackRowLength > 0 ? unpackRowLength : width;
		int stride = (rowPixels * pixelBytes + unpackAlignment - 1) / unpackAlignment * unpackAlignment;
		int start = pixels.position() + unpackSkipRows * stride + unpackSkipPixels * pixelBytes;
		if (start < 0 || (long) start + (long) (height - 1) * stride + (long) width * pixelBytes > pixels.limit()) return;
		boolean swap = type == 0x8035 && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN; // 8_8_8_8: first component in the high byte
		int base = base(tex.internalFormat);
		// one- and two-component pictures keep a copy, so a later swizzle (GL_TEXTURE_SWIZZLE_*) can be applied to them
		if (tex.copy == null && (base >= 1 && base <= 6) && (long) tex.width * tex.height <= 4096L * 4096L) tex.copy = new byte[tex.width * tex.height * 4];
		if (base == 0 && format == 0x80E1 && !swap && tex.copy == null && plain(tex.swizzle)) { // already what the renderer stores
			if (stride == width * 4 || height == 1) {
				Native.textureUpload(handle, 0, x, y, width, height, MemoryUtil.memAddress0(pixels) + start);
				return;
			}
			ByteBuffer rows = MemoryUtil.memAlloc(width * height * 4);
			try {
				long from = MemoryUtil.memAddress0(pixels) + start, to = MemoryUtil.memAddress0(rows);
				for (int row = 0; row < height; row++) MemoryUtil.memCopy(from + (long) row * stride, to + (long) row * width * 4, width * 4L);
				Native.textureUpload(handle, 0, x, y, width, height, to);
			} finally {
				MemoryUtil.memFree(rows);
			}
			return;
		}
		// freed at once: an animated texture sends a picture every tick, more than the collector would clear away in time
		ByteBuffer out = MemoryUtil.memAlloc(width * height * 4);
		try {
			convert(tex, x, y, width, height, format, components, pixelBytes, stride, start, swap, base, pixels, out);
			Native.textureUpload(handle, 0, x, y, width, height, MemoryUtil.memAddress0(out));
		} finally {
			MemoryUtil.memFree(out);
		}
	}

	private static boolean plain(int[] swizzle) {
		return swizzle[0] == 0x1903 && swizzle[1] == 0x1904 && swizzle[2] == 0x1905 && swizzle[3] == 0x1906;
	}

	private static void convert(Tex tex, int x, int y, int width, int height, int format, int components, int pixelBytes, int stride, int start, boolean swap, int base, ByteBuffer pixels, ByteBuffer out) {
		int[] rgba = new int[4];
		for (int row = 0; row < height; row++) {
			int at = start + row * stride;
			for (int col = 0; col < width; col++, at += pixelBytes) {
				int c0 = pixels.get(swap ? at + 3 : at) & 255;
				int c1 = components > 1 ? pixels.get(swap ? at + 2 : at + 1) & 255 : 0;
				int c2 = components > 2 ? pixels.get(swap ? at + 1 : at + 2) & 255 : 0;
				int c3 = components > 3 ? pixels.get(swap ? at : at + 3) & 255 : 255;
				int r, g, b, a;
				switch (format) {
					case 0x1903: r = c0; g = 0; b = 0; a = 255; break; // RED
					case 0x1904: r = 0; g = c0; b = 0; a = 255; break; // GREEN
					case 0x1905: r = 0; g = 0; b = c0; a = 255; break; // BLUE
					case 0x1906: r = 0; g = 0; b = 0; a = c0; break; // ALPHA
					case 0x1909: r = g = b = c0; a = 255; break; // LUMINANCE
					case 0x190A: r = g = b = c0; a = c1; break; // LUMINANCE_ALPHA
					case 0x8227: r = c0; g = c1; b = 0; a = 255; break; // RG
					case 0x1907: r = c0; g = c1; b = c2; a = 255; break; // RGB
					case 0x80E0: r = c2; g = c1; b = c0; a = 255; break; // BGR
					case 0x80E1: r = c2; g = c1; b = c0; a = c3; break; // BGRA
					default: r = c0; g = c1; b = c2; a = c3; break; // RGBA
				}
				// what the stored picture holds, as RGBA (the fixed pipeline's view of an alpha / luminance / red texture)
				switch (base) {
					case 1: rgba[0] = rgba[1] = rgba[2] = 255; rgba[3] = a; break;
					case 2: rgba[0] = rgba[1] = rgba[2] = r; rgba[3] = 255; break;
					case 3: rgba[0] = rgba[1] = rgba[2] = r; rgba[3] = a; break;
					case 4: rgba[0] = rgba[1] = rgba[2] = rgba[3] = r; break;
					case 5: rgba[0] = r; rgba[1] = 0; rgba[2] = 0; rgba[3] = 255; break;
					case 6: rgba[0] = r; rgba[1] = g; rgba[2] = 0; rgba[3] = 255; break;
					case 7: rgba[0] = r; rgba[1] = g; rgba[2] = b; rgba[3] = 255; break;
					default: rgba[0] = r; rgba[1] = g; rgba[2] = b; rgba[3] = a; break;
				}
				if (tex.copy != null) {
					int to = ((y + row) * tex.width + x + col) * 4;
					if (to >= 0 && to + 3 < tex.copy.length) {
						tex.copy[to] = (byte) rgba[0]; tex.copy[to + 1] = (byte) rgba[1]; tex.copy[to + 2] = (byte) rgba[2]; tex.copy[to + 3] = (byte) rgba[3];
					}
				}
				putSwizzled(out, tex, rgba);
			}
		}
	}

	/** Writes one RGBA pixel as the renderer's BGRA, through the picture's swizzle. */
	private static void putSwizzled(ByteBuffer out, Tex tex, int[] rgba) {
		int r = pick(tex.swizzle[0], rgba), g = pick(tex.swizzle[1], rgba), b = pick(tex.swizzle[2], rgba), a = pick(tex.swizzle[3], rgba);
		out.put((byte) b).put((byte) g).put((byte) r).put((byte) a);
	}

	private static int pick(int source, int[] rgba) {
		switch (source) {
			case 0x1903: return rgba[0]; // GL_RED
			case 0x1904: return rgba[1]; // GL_GREEN
			case 0x1905: return rgba[2]; // GL_BLUE
			case 0x1906: return rgba[3]; // GL_ALPHA
			case 0: return 0; // GL_ZERO
			case 1: return 255; // GL_ONE
			default: return 0;
		}
	}

	/** GL_TEXTURE_SWIZZLE_R/G/B/A on the bound picture; a kept copy is sent again through the new swizzle. */
	private static void swizzle(int name, int value) {
		int index = name - 0x8E42;
		if (index < 0 || index > 3) return;
		int bound = TextureNames.current();
		Tex tex = TEXTURES.computeIfAbsent(bound, key -> new Tex());
		if (tex.swizzle[index] == value) return;
		tex.swizzle[index] = value;
		if (tex.copy == null || !TextureNames.has(bound) || tex.width <= 0 || tex.height <= 0) return;
		ByteBuffer out = MemoryUtil.memAlloc(tex.width * tex.height * 4);
		try {
			int[] rgba = new int[4];
			for (int i = 0; i < tex.copy.length; i += 4) {
				rgba[0] = tex.copy[i] & 255; rgba[1] = tex.copy[i + 1] & 255; rgba[2] = tex.copy[i + 2] & 255; rgba[3] = tex.copy[i + 3] & 255;
				putSwizzled(out, tex, rgba);
			}
			Native.textureUpload(TextureNames.handle(bound), 0, 0, 0, tex.width, tex.height, MemoryUtil.memAddress0(out));
		} finally {
			MemoryUtil.memFree(out);
		}
	}

	public static int glGenFramebuffers() {
		int id = nextFramebuffer++;
		FRAMEBUFFERS.put(id, new Fbo());
		if (TRACE) fboTrace("gen fbo=" + id);
		return id;
	}

	public static void glDeleteFramebuffers(int id) {
		Fbo fbo = FRAMEBUFFERS.remove(id);
		if (fbo == null) return;
		if (fbo == boundFbo) glBindFramebuffer(0x8D40, 0);
		if (fbo == readFbo) {
			readFbo = null;
			GL.bindReadFramebuffer(GL.framebufferValue());
		}
		if (fbo.handle != 0L) {
			FRAMEBUFFER_IDS.remove(fbo.handle);
			if (fbo.handle == mainFramebuffer) mainFramebuffer = 0L;
			Native.framebufferRelease(fbo.handle);
		}
		if (fbo.color != 0 && TEXTURES.containsKey(fbo.color)) TextureNames.remove(fbo.color);
	}

	/**
	 * Attachments are collected first and the renderer object is built once the framebuffer is complete. luka: when the
	 * renderer cannot make it, the framebuffer stays incomplete (glCheckFramebufferStatus says so) instead of the error
	 * ending the game; the renderer counts it in skippedPictures, so effects can fall back.
	 */
	private static void materialize(Fbo fbo) {
		if (fbo == null || fbo.handle != 0L || fbo.failed) return;
		try {
			build(fbo);
		} catch (IllegalStateException error) {
			fbo.handle = 0L;
			fbo.failed = true;
			if (!framebufferFailurePrinted) {
				framebufferFailurePrinted = true;
				System.err.println("[luka-vulkan] a mod's framebuffer could not be made: " + error.getMessage());
			}
		}
	}

	private static void build(Fbo fbo) {
		if (fbo.color == 0 && fbo.colorRenderbuffer != 0) {
			Renderbuffer storage = RENDERBUFFERS.get(fbo.colorRenderbuffer);
			if (storage == null || storage.width() <= 0) return;
			boolean floating = storage.format() == 0x881A; // GL_RGBA16F
			fbo.handle = floating ? Native.framebufferCreateFloat(storage.width(), storage.height())
					: Native.framebufferCreate(storage.width(), storage.height(), fbo.depth);
			FRAMEBUFFER_IDS.put(fbo.handle, idOf(fbo));
			return;
		}
		if (fbo.color == 0) return;
		Tex tex = TEXTURES.get(fbo.color);
		if (tex == null || tex.width <= 0) return;
		long placeholder = TextureNames.peek(fbo.color);
		fbo.handle = tex.floating ? Native.framebufferCreateFloat(tex.width, tex.height) : Native.framebufferCreate(tex.width, tex.height, fbo.depth);
		tex.ownedByFramebuffer = true;
		long colorTexture = Native.framebufferTexture(fbo.handle);
		TextureNames.put(fbo.color, colorTexture);
		// luka: the picture glTexImage2D made for this name (a full-size image) is replaced by the framebuffer's own one:
		// free it, or every framebuffer a mod makes keeps a second copy of its size for good (freeing twice is harmless)
		if (placeholder != 0L && placeholder != colorTexture) Native.textureDetach(placeholder);
		// the filter and wrap settings were made on the placeholder: without them the default mipmapped filter makes this texture incomplete
		GL.bindTexture(colorTexture);
		GL.textureParameter(0x2801, 0x2601); // GL_TEXTURE_MIN_FILTER = GL_LINEAR unless the mod chose otherwise below
		for (Map.Entry<Integer, Float> parameter : tex.parameters.entrySet()) GL.textureParameter(parameter.getKey(), parameter.getValue());
		GL.bindTexture(TextureNames.handle(TextureNames.current()));
		FRAMEBUFFER_IDS.put(fbo.handle, idOf(fbo));
	}

	private static int idOf(Fbo fbo) {
		for (Map.Entry<Integer, Fbo> entry : FRAMEBUFFERS.entrySet()) {
			if (entry.getValue() == fbo) return entry.getKey();
		}
		return 0;
	}

	private static final int READ_FRAMEBUFFER = 0x8CA8, DRAW_FRAMEBUFFER = 0x8CA9;

	public static void glBindFramebuffer(int target, int id) {
		if (target != lastFboTarget || id != lastFboId) {
			lastFboTarget = target;
			lastFboId = id;
			if (TRACE) glTrace("fbo target=" + target + " id=" + id);
		}
		materialize(boundFbo);
		materialize(readFbo);
		Fbo fbo = id == 0 ? null : FRAMEBUFFERS.get(id);
		if (id != 0 && fbo == null) return;
		materialize(fbo);
		long handle = fbo == null ? 0L : fbo.handle;
		// luka: GL_READ_FRAMEBUFFER moves only the read binding, GL_DRAW_FRAMEBUFFER only the draw binding
		if (target == READ_FRAMEBUFFER) {
			readFbo = fbo;
			GL.bindReadFramebuffer(handle);
			return;
		}
		boundFbo = fbo;
		if (target != DRAW_FRAMEBUFFER) readFbo = fbo;
		if (fbo != null && handle == 0L) return; // attachments still to come: bound once they are complete
		long read = GL.readFramebufferValue();
		GL.bindFramebuffer(handle);
		if (target == DRAW_FRAMEBUFFER) GL.bindReadFramebuffer(read);
	}

	/** luka: the framebuffer a target names now, or null for the window. */
	private static Fbo framebufferFor(int target) {
		if (target == READ_FRAMEBUFFER) {
			if (readFbo != null && (readFbo.handle == 0L || readFbo.handle == GL.readFramebufferValue())) return readFbo;
			long handle = GL.readFramebufferValue();
			return handle == 0L ? null : FRAMEBUFFERS.get(registerFramebuffer(handle));
		}
		if (boundFbo != null && (boundFbo.handle == 0L || boundFbo.handle == GL.framebufferValue())) return boundFbo;
		long handle = GL.framebufferValue();
		return handle == 0L ? null : FRAMEBUFFERS.get(registerFramebuffer(handle));
	}

	public static void glFramebufferTexture2D(int target, int attachment, int textureTarget, int texture, int level) {
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
		Tex tex = TEXTURES.get(texture);
		if (TRACE) fboTrace("attachTex fbo=" + (fbo == null ? -1 : idOf(fbo)) + " attach=" + attachment + " tex=" + texture
				+ " size=" + (tex == null ? -1 : tex.width) + "x" + (tex == null ? -1 : tex.height) + " level=" + level);
		if (fbo != null && attachment == 0x8CE0) { // GL_COLOR_ATTACHMENT0
			fbo.color = texture;
			fbo.colorRenderbuffer = 0;
			fbo.failed = false;
		}
	}

	public static void glFramebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer) {
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
		Renderbuffer storage = RENDERBUFFERS.get(renderbuffer);
		if (TRACE) fboTrace("attachRb fbo=" + (fbo == null ? -1 : idOf(fbo)) + " attach=" + attachment + " rb=" + renderbuffer
				+ " size=" + (storage == null ? -1 : storage.width()) + "x" + (storage == null ? -1 : storage.height()));
		if (fbo == null) return;
		fbo.failed = false;
		if (attachment == 0x8D00 || attachment == 0x821A) fbo.depth = true; // depth or depth-stencil
		if (attachment == 0x8CE0) { // luka: a colour renderbuffer
			fbo.colorRenderbuffer = renderbuffer;
			fbo.color = 0;
		}
	}

	public static int glGenRenderbuffers() {
		return nextRenderbuffer++;
	}

	public static void glBindRenderbuffer(int target, int renderbuffer) {
		boundRenderbuffer = renderbuffer;
	}

	public static void glRenderbufferStorage(int target, int format, int width, int height) {
		if (TRACE) fboTrace("rbStorage rb=" + boundRenderbuffer + " format=" + format + " size=" + width + "x" + height);
		if (boundRenderbuffer != 0) RENDERBUFFERS.put(boundRenderbuffer, new Renderbuffer(width, height, format));
	}

	public static void glDeleteRenderbuffers(int renderbuffer) {
		RENDERBUFFERS.remove(renderbuffer);
		if (boundRenderbuffer == renderbuffer) boundRenderbuffer = 0;
	}

	public static int glCheckFramebufferStatus(int target) {
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
		int status = checkFramebufferStatus(target, fbo);
		if (TRACE) fboTrace("checkStatus fbo=" + (fbo == null ? -1 : idOf(fbo)) + " -> " + status);
		return status;
	}

	private static int checkFramebufferStatus(int target, Fbo fbo) {
		if (fbo != null) {
			materialize(fbo);
			if (fbo.failed) return 0x8CDD; // GL_FRAMEBUFFER_UNSUPPORTED: the renderer could not make it
			if (fbo.handle != 0L) {
				if (target == READ_FRAMEBUFFER) {
					GL.bindReadFramebuffer(fbo.handle);
				} else if (fbo.handle != GL.framebufferValue()) {
					long read = GL.readFramebufferValue();
					GL.bindFramebuffer(fbo.handle);
					if (target == DRAW_FRAMEBUFFER || readFbo != fbo) GL.bindReadFramebuffer(read);
				}
			}
		}
		return 0x8CD5; // GL_FRAMEBUFFER_COMPLETE
	}

	// luka: what a framebuffer's colour attachment is, for mods that check the target before drawing into it
	public static int glGetFramebufferAttachmentParameteri(int target, int attachment, int name) {
		Fbo fbo = framebufferFor(target);
		if (fbo == null || attachment != 0x8CE0) return 0;
		if (fbo.color == 0 && fbo.colorRenderbuffer == 0 && fbo.handle != 0L) adoptColorTexture(fbo);
		switch (name) {
			case 0x8CD0: // GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE
				return fbo.color != 0 ? 0x1702 : fbo.colorRenderbuffer != 0 ? 0x8D41 : 0; // GL_TEXTURE, GL_RENDERBUFFER
			case 0x8CD1: // GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME
				return fbo.color != 0 ? fbo.color : fbo.colorRenderbuffer;
			default: // the mip level, cube face and layer are all zero
				return 0;
		}
	}

	public static void glGetFramebufferAttachmentParameteriv(int target, int attachment, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetFramebufferAttachmentParameteri(target, attachment, name));
	}

	public static void glGetFramebufferAttachmentParameter(int target, int attachment, int name, IntBuffer destination) {
		glGetFramebufferAttachmentParameteriv(target, attachment, name, destination);
	}

	/**
	 * luka: makes a texture name, already given out by glGenTextures, stand for a renderer framebuffer's colour image
	 * (RenderTargetMixin, for the game's render targets). The framebuffer owns the image: deleting the name later
	 * releases only the placeholder made for it, which is dropped here.
	 */
	public static void adoptFramebufferTexture(int name, long framebuffer) {
		long texture = Native.framebufferTexture(framebuffer);
		if (texture == 0L) return;
		// (a placeholder made on first bind is freed by TextureNames.put below, not here: freed once)
		if (TextureNames.has(name) && TextureNames.handle(name) != texture && !TEXTURES.containsKey(name) && !TextureNames.madeOnBind(name)) {
			Native.textureDetach(TextureNames.handle(name));
		}
		TextureNames.put(name, texture);
		Tex tex = new Tex();
		tex.width = Native.textureWidth(texture);
		tex.height = Native.textureHeight(texture);
		tex.ownedByFramebuffer = true;
		TEXTURES.put(name, tex);
	}

	/** A framebuffer the renderer made itself (the game's main target) gets a texture name for its colour image. */
	private static void adoptColorTexture(Fbo fbo) {
		long texture = Native.framebufferTexture(fbo.handle);
		if (texture == 0L) return;
		int name = TextureNames.allocate();
		TextureNames.put(name, texture);
		Tex tex = new Tex();
		tex.width = Native.textureWidth(texture);
		tex.height = Native.textureHeight(texture);
		tex.ownedByFramebuffer = true;
		TEXTURES.put(name, tex);
		fbo.color = name;
	}

	// luka: glBlitFramebuffer, colour only, from the read framebuffer to the draw framebuffer
	public static void glBlitFramebuffer(int sourceX0, int sourceY0, int sourceX1, int sourceY1, int destinationX0,
			int destinationY0, int destinationX1, int destinationY1, int mask, int filter) {
		if (TRACE) fboTrace("blit srcFbo=" + idOf(readFbo) + " dstFbo=" + idOf(boundFbo) + " src=" + sourceX0 + "," + sourceY0 + ","
				+ sourceX1 + "," + sourceY1 + " dst=" + destinationX0 + "," + destinationY0 + "," + destinationX1 + ","
				+ destinationY1 + " mask=" + mask + " filter=" + filter);
		if ((mask & 0x4000) == 0 || !blitAvailable) return; // GL_COLOR_BUFFER_BIT
		try {
			Native.framebufferCopy(GL.readFramebufferValue(), GL.framebufferValue(), sourceX0, sourceY0, sourceX1,
					sourceY1, destinationX0, destinationY0, destinationX1, destinationY1, filter == 0x2601); // GL_LINEAR
		} catch (UnsatisfiedLinkError olderLibrary) {
			blitAvailable = false; // a native library built before blits: they do nothing, as they used to
		}
	}

	private static boolean blitAvailable = true;

	// ---- luka: GPU timer queries, answered with the time the call was made on the game thread ----

	private static final Map<Integer, long[]> QUERIES = new HashMap<>();
	private static int nextQuery = 1;
	private static int activeQuery;

	public static int glGenQueries() {
		int id = nextQuery++;
		QUERIES.put(id, new long[2]);
		return id;
	}

	public static void glDeleteQueries(int query) {
		QUERIES.remove(query);
	}

	public static void glQueryCounter(int query, int target) {
		long[] value = QUERIES.get(query);
		if (value != null) value[0] = System.nanoTime();
	}

	public static void glBeginQuery(int target, int query) {
		long[] value = QUERIES.get(query);
		if (value != null) value[1] = System.nanoTime();
		activeQuery = query;
	}

	public static void glEndQuery(int target) {
		long[] value = QUERIES.get(activeQuery);
		if (value != null) value[0] = System.nanoTime() - value[1];
		activeQuery = 0;
	}

	public static long glGetQueryObjectui64(int query, int name) {
		if (name == 0x8867) return 1; // GL_QUERY_RESULT_AVAILABLE
		long[] value = QUERIES.get(query);
		return value == null ? 0L : value[0];
	}

	public static long glGetQueryObjecti64(int query, int name) {
		return glGetQueryObjectui64(query, name);
	}

	public static int glGetQueryObjecti(int query, int name) {
		return (int) glGetQueryObjectui64(query, name);
	}

	public static int glGetQueryObjectui(int query, int name) {
		return glGetQueryObjecti(query, name);
	}

	public static void glGetQueryObjectiv(int query, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetQueryObjecti(query, name));
	}

	public static void glGetQueryObjectuiv(int query, int name, IntBuffer destination) {
		glGetQueryObjectiv(query, name, destination);
	}

	public static void glGetQueryObject(int query, int name, IntBuffer destination) {
		glGetQueryObjectiv(query, name, destination);
	}

	// ---- pixel read-back (screen capture): pixel buffers are plain memory, reads complete immediately ----

	private static final Map<Integer, ByteBuffer> PIXEL_BUFFERS = new HashMap<>();
	private static final Map<Integer, byte[]> VBO_BUFFERS = new HashMap<>();
	private static final Map<Integer, ByteBuffer> MAPPED_BUFFERS = new HashMap<>();
	private static int nextPixelBuffer = 1;
	private static int boundPackBuffer;
	private static int boundArrayBuffer;
	private static int boundElementBuffer;
	private static int packAlignment = 4;

	public static int glGenBuffers() {
		return nextPixelBuffer++;
	}

	public static void glGenBuffers(IntBuffer buffers) {
		for (int i = buffers.position(); i < buffers.limit(); i++) buffers.put(i, nextPixelBuffer++);
	}

	public static void glBindBuffer(int target, int buffer) {
		if (target == 0x88EB) boundPackBuffer = buffer; // GL_PIXEL_PACK_BUFFER
		else if (target == 0x8892) boundArrayBuffer = buffer; // GL_ARRAY_BUFFER
		else if (target == 0x8893) boundElementBuffer = buffer; // GL_ELEMENT_ARRAY_BUFFER
	}

	private static int vboId(int target) {
		return target == 0x8893 ? boundElementBuffer : target == 0x8892 ? boundArrayBuffer : 0;
	}

	private static ByteBuffer copyBytes(ByteBuffer data) {
		return data == null ? null : data.duplicate();
	}

	private static ByteBuffer copyBytes(FloatBuffer data) {
		if (data == null) return null;
		FloatBuffer d = data.duplicate();
		int n = d.remaining();
		ByteBuffer out = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder());
		out.asFloatBuffer().put(d);
		return out.position(0).limit(n * 4);
	}

	private static ByteBuffer copyBytes(IntBuffer data) {
		if (data == null) return null;
		IntBuffer d = data.duplicate();
		int n = d.remaining();
		ByteBuffer out = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder());
		out.asIntBuffer().put(d);
		return out.position(0).limit(n * 4);
	}

	private static ByteBuffer copyBytes(java.nio.ShortBuffer data) {
		if (data == null) return null;
		java.nio.ShortBuffer d = data.duplicate();
		int n = d.remaining();
		ByteBuffer out = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder());
		out.asShortBuffer().put(d);
		return out.position(0).limit(n * 2);
	}

	private static ByteBuffer copyBytes(java.nio.DoubleBuffer data) {
		if (data == null) return null;
		java.nio.DoubleBuffer d = data.duplicate();
		int n = d.remaining();
		ByteBuffer out = ByteBuffer.allocateDirect(n * 8).order(ByteOrder.nativeOrder());
		out.asDoubleBuffer().put(d);
		return out.position(0).limit(n * 8);
	}

	private static void storeBufferData(int target, ByteBuffer data) {
		int id = vboId(target);
		if (id == 0 || data == null) return;
		byte[] copy = new byte[data.remaining()];
		data.get(copy);
		VBO_BUFFERS.put(id, copy);
		if (TRACE) glTrace("bufData target=" + target + " id=" + id + " bytes=" + copy.length);
	}

	private static void storeBufferPatch(int target, long offset, ByteBuffer data) {
		int id = vboId(target);
		if (id == 0 || data == null) return;
		byte[] bytes = VBO_BUFFERS.get(id);
		if (bytes == null) return;
		int at = (int) offset;
		int length = Math.min(data.remaining(), Math.max(0, bytes.length - at));
		if (TRACE) glTrace("bufSub target=" + target + " id=" + id + " off=" + offset + " len=" + data.remaining() + " cap=" + bytes.length);
		if (at < 0 || length <= 0) return;
		data.get(bytes, at, length);
	}

	public static void glBufferData(int target, long size, int usage) {
		if (target == 0x88EB && boundPackBuffer != 0) {
			PIXEL_BUFFERS.put(boundPackBuffer, ByteBuffer.allocateDirect((int) size).order(ByteOrder.nativeOrder()));
		} else {
			int id = vboId(target);
			if (id != 0) {
				VBO_BUFFERS.put(id, new byte[(int) Math.max(0, Math.min(size, 64L << 20))]);
				if (TRACE) glTrace("bufAlloc target=" + target + " id=" + id + " size=" + size);
			}
		}
	}

	public static void glBufferData(int target, ByteBuffer data, int usage) {
		storeBufferData(target, copyBytes(data));
	}

	public static void glBufferData(int target, FloatBuffer data, int usage) {
		storeBufferData(target, copyBytes(data));
	}

	public static void glBufferData(int target, IntBuffer data, int usage) {
		storeBufferData(target, copyBytes(data));
	}

	public static void glBufferData(int target, java.nio.ShortBuffer data, int usage) {
		storeBufferData(target, copyBytes(data));
	}

	public static void glBufferData(int target, java.nio.DoubleBuffer data, int usage) {
		storeBufferData(target, copyBytes(data));
	}

	private static void traceSub(String kind, String order, int target, long offset, ByteBuffer copy) {
		if (copy == null) return;
		ByteBuffer d = copy.duplicate();
		byte[] b = new byte[Math.min(24, d.remaining())];
		d.get(b);
		StringBuilder hex = new StringBuilder();
		for (byte value : b) hex.append(String.format("%02x", value & 0xFF));
		if (TRACE) glTrace("sub[" + kind + " order=" + order + "] tgt=" + target + " off=" + offset + " avail=" + copy.remaining()
				+ " head=" + hex);
	}

	public static void glBufferSubData(int target, long offset, ByteBuffer data) {
		ByteBuffer copy = copyBytes(data);
		traceSub("ByteBuffer", data == null ? "?" : String.valueOf(data.order()), target, offset, copy);
		storeBufferPatch(target, offset, copy);
	}

	public static void glBufferSubData(int target, long offset, FloatBuffer data) {
		ByteBuffer copy = copyBytes(data);
		traceSub("FloatBuffer", data == null ? "?" : String.valueOf(data.order()), target, offset, copy);
		storeBufferPatch(target, offset, copy);
	}

	public static void glBufferSubData(int target, long offset, IntBuffer data) {
		ByteBuffer copy = copyBytes(data);
		traceSub("IntBuffer", data == null ? "?" : String.valueOf(data.order()), target, offset, copy);
		storeBufferPatch(target, offset, copy);
	}

	public static void glBufferSubData(int target, long offset, java.nio.ShortBuffer data) {
		ByteBuffer copy = copyBytes(data);
		traceSub("ShortBuffer", data == null ? "?" : String.valueOf(data.order()), target, offset, copy);
		storeBufferPatch(target, offset, copy);
	}

	public static void glBufferSubData(int target, long offset, java.nio.DoubleBuffer data) {
		ByteBuffer copy = copyBytes(data);
		traceSub("DoubleBuffer", data == null ? "?" : String.valueOf(data.order()), target, offset, copy);
		storeBufferPatch(target, offset, copy);
	}

	public static ByteBuffer glMapBuffer(int target, int access, long length, ByteBuffer old) {
		if (target == 0x88EB) {
			ByteBuffer buffer = PIXEL_BUFFERS.get(boundPackBuffer);
			if (buffer != null) {
				buffer.clear();
				PendingRead read = PENDING_READS.remove(boundPackBuffer);
				if (read != null) Native.readbackFinish(read.ticket, read.format, read.alignment, MemoryUtil.memAddress0(buffer) + read.offset);
			}
			return buffer;
		}
		int id = vboId(target);
		byte[] bytes = VBO_BUFFERS.get(id);
		if (bytes == null) return null;
		ByteBuffer mapped = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
		mapped.put(bytes).flip();
		MAPPED_BUFFERS.put(id, mapped);
		return mapped;
	}

	public static ByteBuffer glMapBuffer(int target, int access) {
		return glMapBuffer(target, access, 0L, null);
	}

	public static ByteBuffer glMapBuffer(int target, int access, ByteBuffer old) {
		return glMapBuffer(target, access, 0L, old);
	}

	public static boolean glUnmapBuffer(int target) {
		if (target != 0x88EB) {
			int id = vboId(target);
			ByteBuffer mapped = MAPPED_BUFFERS.remove(id);
			if (mapped != null) {
				byte[] bytes = new byte[mapped.limit()];
				mapped.position(0);
				mapped.get(bytes);
				VBO_BUFFERS.put(id, bytes);
			}
		}
		return true;
	}

	public static void glDeleteBuffers(int buffer) {
		PIXEL_BUFFERS.remove(buffer);
		VBO_BUFFERS.remove(buffer);
		MAPPED_BUFFERS.remove(buffer);
		PENDING_READS.remove(buffer);
	}

	public static void glDeleteBuffers(IntBuffer buffers) {
		for (int i = buffers.position(); i < buffers.limit(); i++) glDeleteBuffers(buffers.get(i));
	}

	public static void glPixelStorei(int name, int value) {
		if (name == 0x0D05) packAlignment = Math.max(1, value); // GL_PACK_ALIGNMENT
		else if (name == 0x0CF5) unpackAlignment = Math.max(1, value); // GL_UNPACK_ALIGNMENT
		else if (name == 0x0CF2) unpackRowLength = Math.max(0, value); // GL_UNPACK_ROW_LENGTH
		else if (name == 0x0CF3) unpackSkipRows = Math.max(0, value); // GL_UNPACK_SKIP_ROWS
		else if (name == 0x0CF4) unpackSkipPixels = Math.max(0, value); // GL_UNPACK_SKIP_PIXELS
	}

	public static void glReadPixels(int x, int y, int width, int height, int format, int type, long offset) {
		ByteBuffer buffer = PIXEL_BUFFERS.get(boundPackBuffer);
		if (buffer == null || offset + readBytes(width, height, format) > buffer.capacity()) return;
		long ticket = beginRead(x, y, width, height);
		if (ticket != 0L) PENDING_READS.put(boundPackBuffer, new PendingRead(ticket, format, packAlignment, offset));
	}

	public static void glReadPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
		if (readBytes(width, height, format) > pixels.remaining()) return;
		long ticket = beginRead(x, y, width, height);
		if (ticket != 0L) Native.readbackFinish(ticket, format, packAlignment, MemoryUtil.memAddress0(pixels) + pixels.position());
	}

	private static long beginRead(int x, int y, int width, int height) {
		long framebuffer = GL.framebufferValue();
		if (framebuffer == 0L) framebuffer = mainFramebuffer;
		if (framebuffer == 0L) return 0L;
		return Native.readbackBegin(Native.framebufferTexture(framebuffer), x, y, width, height);
	}

	private static long readBytes(int width, int height, int format) {
		int components = format == 0x1907 || format == 0x80E0 ? 3 : format == 0x1908 || format == 0x80E1 ? 4 : 1;
		long rowBytes = (long) width * components;
		return height * (rowBytes + (packAlignment - rowBytes % packAlignment) % packAlignment);
	}

	private record PendingRead(long ticket, int format, int alignment, long offset) {
	}

	private static final Map<Integer, PendingRead> PENDING_READS = new HashMap<>();

	// ---- GLSL programs: luka's own run as built-in Vulkan shaders, chosen from their source; any other is translated
	// to Vulkan GLSL and compiled at run time (CustomProgram) ----

	private static final int LOCATION_FIRST = 0, LOCATION_SAMPLER = 2;
	private static final org.apache.logging.log4j.Logger PROGRAM_LOG = org.apache.logging.log4j.LogManager.getLogger("Astatine/GLSL");
	/** -Dluka.glslPrograms=false or ASTATINE_GLSL_PROGRAMS=0 keeps other programs failing to link, as before. */
	private static final boolean TRANSLATE = !"false".equals(System.getProperty("luka.glslPrograms"))
			&& !"0".equals(System.getenv("ASTATINE_GLSL_PROGRAMS"));
	private static final Map<Integer, String> SHADER_SOURCES = new HashMap<>();
	private static final Map<Integer, Integer> SHADER_TYPES = new HashMap<>();
	private static final Map<Integer, List<Integer>> PROGRAM_SHADERS = new HashMap<>();
	private static final Map<Integer, Integer> PROGRAM_KINDS = new HashMap<>();
	private static final Map<Integer, Map<String, Integer>> PROGRAM_ATTRIBS = new HashMap<>();
	private static final Map<Integer, CustomProgram> CUSTOM_PROGRAMS = new HashMap<>();
	private static final Map<Integer, String> PROGRAM_LOGS = new HashMap<>();
	private static int nextShader = 1;
	private static int linkFailures;
	private static int currentProgram;
	private static CustomProgram currentCustom;
	private static boolean customBound;

	public static int glCreateShader(int type) {
		int id = nextShader++;
		SHADER_TYPES.put(id, type);
		return id;
	}

	public static void glShaderSource(int shader, CharSequence source) {
		SHADER_SOURCES.put(shader, source.toString());
	}

	public static void glShaderSource(int shader, CharSequence... sources) {
		SHADER_SOURCES.put(shader, String.join("\n", sources));
	}

	public static void glShaderSource(int shader, ByteBuffer source) {
		byte[] bytes = new byte[source.remaining()];
		source.duplicate().get(bytes);
		SHADER_SOURCES.put(shader, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
	}

	public static void glDeleteShader(int shader) {
		SHADER_SOURCES.remove(shader);
		SHADER_TYPES.remove(shader);
	}

	public static int glGetShaderi(int shader, int name) {
		// GL_INFO_LOG_LENGTH: an empty log; GL_COMPILE_STATUS: success, the program is compiled when it is linked
		return name == 0x8B84 ? 0 : 1;
	}

	public static String glGetShaderInfoLog(int shader, int maxLength) {
		return "";
	}

	public static int glCreateProgram() {
		int id = nextShader++;
		PROGRAM_SHADERS.put(id, new ArrayList<>());
		PROGRAM_ATTRIBS.put(id, new HashMap<>());
		return id;
	}

	public static void glAttachShader(int program, int shader) {
		List<Integer> shaders = PROGRAM_SHADERS.get(program);
		if (shaders != null) shaders.add(shader);
	}

	public static void glBindAttribLocation(int program, int index, CharSequence name) {
		if (name == null) return;
		String text = name.toString();
		if (TRACE) glTrace("bindAttrib prog=" + program + " index=" + index + " name=" + text);
		PROGRAM_ATTRIBS.computeIfAbsent(program, k -> new HashMap<>()).put(text, index);
		CustomProgram custom = CUSTOM_PROGRAMS.get(program);
		if (custom != null) custom.bindAttribLocation(text, index);
	}

	public static void glBindAttribLocation(int program, int index, ByteBuffer name) {
		glBindAttribLocation(program, index, readName(name));
	}

	public static int glGetAttribLocation(int program, CharSequence name) {
		if (name == null) return -1;
		String text = name.toString();
		Map<String, Integer> bound = PROGRAM_ATTRIBS.get(program);
		if (bound != null && bound.containsKey(text)) return bound.get(text);
		CustomProgram custom = CUSTOM_PROGRAMS.get(program);
		return custom != null ? custom.defaultLocation(text) : -1;
	}

	public static int glGetAttribLocation(int program, ByteBuffer name) {
		return glGetAttribLocation(program, readName(name));
	}

	public static void glBindFragDataLocation(int program, int color, CharSequence name) {
	}

	public static void glBindFragDataLocation(int program, int color, ByteBuffer name) {
	}

	private static String readName(ByteBuffer name) {
		if (name == null) return "";
		byte[] bytes = new byte[name.remaining()];
		name.duplicate().get(bytes);
		int length = 0;
		while (length < bytes.length && bytes[length] != 0) length++;
		return new String(bytes, 0, length, java.nio.charset.StandardCharsets.UTF_8);
	}

	public static void glDetachShader(int program, int shader) {
		List<Integer> shaders = PROGRAM_SHADERS.get(program);
		if (shaders != null) shaders.remove(Integer.valueOf(shader));
	}

	public static void glLinkProgram(int program) {
		int kind = 0;
		List<Integer> shaders = PROGRAM_SHADERS.get(program);
		List<String> vertex = new ArrayList<>(), fragment = new ArrayList<>();
		if (shaders != null) {
			for (int shader : shaders) {
				String source = SHADER_SOURCES.get(shader);
				if (source == null) continue;
				if (source.contains("lumaRange")) kind = 1;
				else if (source.contains("vec3(2.2)) * weight")) kind = 2;
				else if (source.contains("vec3(1.0 / 2.2)")) kind = 3;
				Integer type = SHADER_TYPES.get(shader);
				if (type != null && type == 0x8B31) vertex.add(source); // GL_VERTEX_SHADER
				else if (type != null && type == 0x8B30) fragment.add(source); // GL_FRAGMENT_SHADER
			}
		}
		PROGRAM_KINDS.put(program, kind);
		CUSTOM_PROGRAMS.remove(program);
		PROGRAM_LOGS.remove(program);
		if (kind != 0) return;
		if (!TRANSLATE) {
			PROGRAM_LOGS.put(program, "program is not one of the shaders this renderer provides");
		} else if (vertex.isEmpty() || fragment.isEmpty()) {
			PROGRAM_LOGS.put(program, "a program needs a vertex and a fragment shader on this renderer");
		} else {
			try {
				CustomProgram linked = CustomProgram.link(vertex, fragment, PROGRAM_ATTRIBS.get(program));
				CUSTOM_PROGRAMS.put(program, linked);
				if (TRACE) glTrace("link prog=" + program + " native=" + linked.id + " slots=" + linked.uniformSlots
						+ " extras=" + linked.extraCount + " " + linked.attributeSummary());
				PROGRAM_LOG.info("GLSL program {} runs as Vulkan program {} (uniforms {})", program, linked.id, linked.uniformNames());
			} catch (CustomProgram.LinkException failure) {
				PROGRAM_LOGS.put(program, failure.getMessage());
				if (linkFailures++ < 8) PROGRAM_LOG.warn("GLSL program {} did not link: {}", program, failure.getMessage());
			}
		}
		if (program == currentProgram) glUseProgram(program);
	}

	public static int glGetProgrami(int program, int name) {
		if (name == 0x8B82) { // GL_LINK_STATUS
			Integer kind = PROGRAM_KINDS.get(program);
			return kind != null && kind != 0 || CUSTOM_PROGRAMS.containsKey(program) ? 1 : 0;
		}
		if (name == 0x8B84) { // GL_INFO_LOG_LENGTH
			String log = PROGRAM_LOGS.get(program);
			return log == null ? 0 : log.length() + 1;
		}
		return 1;
	}

	public static void glGetProgramiv(int program, int name, IntBuffer destination) {
		destination.put(destination.position(), glGetProgrami(program, name));
	}

	public static String glGetProgramInfoLog(int program, int maxLength) {
		String log = PROGRAM_LOGS.getOrDefault(program, "");
		return log.length() > maxLength ? log.substring(0, Math.max(0, maxLength)) : log;
	}

	public static String glGetProgramInfoLog(int program) {
		return PROGRAM_LOGS.getOrDefault(program, "");
	}

	public static void glDeleteProgram(int program) {
		PROGRAM_SHADERS.remove(program);
		PROGRAM_KINDS.remove(program);
		PROGRAM_ATTRIBS.remove(program);
		CUSTOM_PROGRAMS.remove(program);
		PROGRAM_LOGS.remove(program);
	}

	public static void glUseProgram(int program) {
		if (program != currentProgram) {
			CustomProgram bound = CUSTOM_PROGRAMS.get(program);
			if (TRACE) glTrace("useProgram " + program + " custom=" + (bound != null ? bound.id : 0));
		}
		currentProgram = program;
		CustomProgram custom = CUSTOM_PROGRAMS.get(program);
		currentCustom = custom;
		if (custom != null) {
			GL.program(0);
			GL.customProgram(custom.id);
			GL.programData(custom.words, custom.words.length);
			customBound = true;
			return;
		}
		if (customBound) {
			GL.customProgram(0);
			customBound = false;
		}
		Integer kind = PROGRAM_KINDS.get(program);
		GL.program(kind == null ? 0 : kind);
	}

	public static int glGetUniformLocation(int program, CharSequence name) {
		String text = name.toString();
		CustomProgram custom = CUSTOM_PROGRAMS.get(program);
		if (custom != null) {
			int slot = custom.location(text);
			if (TRACE) uniTrace("getUni prog=" + program + " native=" + custom.id + " name=" + text + " slot=" + slot);
			if (TRACE) glTrace("getUni prog=" + program + " native=" + custom.id + " name=" + text + " slot=" + slot);
			return slot;
		}
		if (text.equals("weight") || text.equals("resolution")) return LOCATION_FIRST;
		return LOCATION_SAMPLER;
	}

	public static int glGetUniformLocation(int program, ByteBuffer name) {
		byte[] bytes = new byte[name.remaining()];
		name.duplicate().get(bytes);
		int length = 0;
		while (length < bytes.length && bytes[length] != 0) length++;
		return glGetUniformLocation(program, new String(bytes, 0, length, java.nio.charset.StandardCharsets.UTF_8));
	}

	/** Sends the current custom program's uniforms after a change. */
	private static void uniformsChanged() {
		GL.programData(currentCustom.words, currentCustom.words.length);
	}

	public static void glUniform1f(int location, float value) {
		if (currentCustom != null) {
			currentCustom.setFloats(location, 1, value);
			uniformsChanged();
		} else if (location == LOCATION_FIRST) {
			GL.programParameters(value, 0f, 0f);
		}
	}

	public static void glUniform2f(int location, float x, float y) {
		if (currentCustom != null) {
			currentCustom.setFloats(location, 2, x, y);
			uniformsChanged();
		} else if (location == LOCATION_FIRST) {
			GL.programParameters(x, y, 0f);
		}
	}

	public static void glUniform3f(int location, float x, float y, float z) {
		if (currentCustom == null) return;
		currentCustom.setFloats(location, 3, x, y, z);
		uniformsChanged();
	}

	public static void glUniform4f(int location, float x, float y, float z, float w) {
		if (currentCustom == null) return;
		currentCustom.setFloats(location, 4, x, y, z, w);
		uniformsChanged();
	}

	public static void glUniform1i(int location, int value) {
		setInts(location, 1, value);
	}

	public static void glUniform2i(int location, int x, int y) {
		setInts(location, 2, x, y);
	}

	public static void glUniform3i(int location, int x, int y, int z) {
		setInts(location, 3, x, y, z);
	}

	public static void glUniform4i(int location, int x, int y, int z, int w) {
		setInts(location, 4, x, y, z, w);
	}

	private static void setInts(int location, int components, int... values) {
		if (currentCustom == null) return;
		currentCustom.setInts(location, components, values, 0, 1);
		uniformsChanged();
	}

	private static void setFloatBuffer(int location, int components, FloatBuffer values) {
		if (currentCustom == null) return;
		float[] copy = new float[values.remaining()];
		values.duplicate().get(copy);
		currentCustom.setFloats(location, components, copy, 0, copy.length / components);
		uniformsChanged();
	}

	private static void setIntBuffer(int location, int components, IntBuffer values) {
		if (currentCustom == null) return;
		int[] copy = new int[values.remaining()];
		values.duplicate().get(copy);
		currentCustom.setInts(location, components, copy, 0, copy.length / components);
		uniformsChanged();
	}

	private static void setMatrixBuffer(int location, int size, boolean transpose, FloatBuffer values) {
		if (currentCustom == null) return;
		float[] copy = new float[values.remaining()];
		values.duplicate().get(copy);
		if (size == 4 && copy.length >= 16) {
			int t = transpose ? 1 : 0;
			float tx = transpose ? copy[3] : copy[12];
			float ty = transpose ? copy[7] : copy[13];
			if (TRACE) glTrace("mat loc=" + location + " tr=" + t + " n=" + copy.length + " sx=" + fmt(copy[0]) + " sy="
					+ fmt(copy[5]) + " tx=" + fmt(tx) + " ty=" + fmt(ty) + " u=" + fmt(copy[12]) + " v=" + fmt(copy[13])
					+ " w=" + fmt(copy[15]));
		}
		currentCustom.setMatrices(location, size, transpose, copy, copy.length / (size * size));
		uniformsChanged();
	}

	public static void glUniform1(int location, FloatBuffer values) { setFloatBuffer(location, 1, values); }

	public static void glUniform2(int location, FloatBuffer values) { setFloatBuffer(location, 2, values); }

	public static void glUniform3(int location, FloatBuffer values) { setFloatBuffer(location, 3, values); }

	public static void glUniform4(int location, FloatBuffer values) { setFloatBuffer(location, 4, values); }

	public static void glUniform1fv(int location, FloatBuffer values) { setFloatBuffer(location, 1, values); }

	public static void glUniform2fv(int location, FloatBuffer values) { setFloatBuffer(location, 2, values); }

	public static void glUniform3fv(int location, FloatBuffer values) { setFloatBuffer(location, 3, values); }

	public static void glUniform4fv(int location, FloatBuffer values) { setFloatBuffer(location, 4, values); }

	public static void glUniform1(int location, IntBuffer values) { setIntBuffer(location, 1, values); }

	public static void glUniform2i(int location, IntBuffer values) { setIntBuffer(location, 2, values); }

	public static void glUniform3(int location, IntBuffer values) { setIntBuffer(location, 3, values); }

	public static void glUniform4(int location, IntBuffer values) { setIntBuffer(location, 4, values); }

	public static void glUniform1iv(int location, IntBuffer values) { setIntBuffer(location, 1, values); }

	public static void glUniform2iv(int location, IntBuffer values) { setIntBuffer(location, 2, values); }

	public static void glUniform3iv(int location, IntBuffer values) { setIntBuffer(location, 3, values); }

	public static void glUniform4iv(int location, IntBuffer values) { setIntBuffer(location, 4, values); }

	public static void glUniformMatrix2(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 2, transpose, values); }

	public static void glUniformMatrix3(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 3, transpose, values); }

	public static void glUniformMatrix4(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 4, transpose, values); }

	public static void glUniformMatrix2fv(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 2, transpose, values); }

	public static void glUniformMatrix3fv(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 3, transpose, values); }

	public static void glUniformMatrix4fv(int location, boolean transpose, FloatBuffer values) { setMatrixBuffer(location, 4, transpose, values); }

	// ---- generic vertex attributes, vertex arrays and indexed/array draws (GL 1.5 / 2.0 / 3.0) ----

	private static final class AttribState {
		int size = 4, type = 0x1406, stride;
		boolean normalized, enabled;
		int buffer;
		long offset;
		ByteBuffer client;
	}

	private static final class VaoState {
		final Map<Integer, AttribState> attribs = new HashMap<>();
	}

	private static final Map<Integer, VaoState> VAOS = new HashMap<>();
	private static int boundVao;
	private static int nextVao = 1;
	private static final float[][] CURRENT_ATTRIB = new float[16][4];
	private static ByteBuffer drawVertices = ByteBuffer.allocateDirect(1 << 16).order(ByteOrder.nativeOrder());

	static {
		for (float[] value : CURRENT_ATTRIB) value[3] = 1f;
	}

	private static VaoState currentVao() {
		return VAOS.computeIfAbsent(boundVao, k -> new VaoState());
	}

	public static int glGenVertexArrays() {
		return nextVao++;
	}

	public static void glGenVertexArrays(IntBuffer ids) {
		for (int i = ids.position(); i < ids.limit(); i++) ids.put(i, nextVao++);
	}

	public static void glBindVertexArray(int array) {
		if (TRACE) glTrace("bindVao=" + array);
		boundVao = array;
	}

	public static void glDeleteVertexArrays(int array) {
		VAOS.remove(array);
	}

	public static void glDeleteVertexArrays(IntBuffer ids) {
		for (int i = ids.position(); i < ids.limit(); i++) VAOS.remove(ids.get(i));
	}

	public static void glEnableVertexAttribArray(int index) {
		currentVao().attribs.computeIfAbsent(index, k -> new AttribState()).enabled = true;
	}

	public static void glDisableVertexAttribArray(int index) {
		currentVao().attribs.computeIfAbsent(index, k -> new AttribState()).enabled = false;
	}

	public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, long pointer) {
		AttribState a = currentVao().attribs.computeIfAbsent(index, k -> new AttribState());
		a.size = size;
		a.type = type;
		a.normalized = normalized;
		a.stride = stride;
		a.buffer = boundArrayBuffer;
		a.offset = pointer;
		a.client = null;
		if (TRACE) glTrace("attribPtr vao=" + boundVao + " idx=" + index + " size=" + size + " type=" + type + " norm=" + normalized
				+ " stride=" + stride + " off=" + pointer + " buf=" + boundArrayBuffer);
	}

	private static void clientPointer(int index, int size, int type, boolean normalized, int stride, ByteBuffer client) {
		AttribState a = currentVao().attribs.computeIfAbsent(index, k -> new AttribState());
		a.size = size;
		a.type = type;
		a.normalized = normalized;
		a.stride = stride;
		a.buffer = 0;
		a.offset = 0;
		a.client = client == null ? null : client.duplicate();
		if (TRACE) glTrace("attribPtrClient vao=" + boundVao + " idx=" + index + " size=" + size + " type=" + type + " norm=" + normalized
				+ " stride=" + stride + " bytes=" + (client == null ? -1 : client.remaining()));
	}

	public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, ByteBuffer pointer) {
		clientPointer(index, size, type, normalized, stride, pointer);
	}

	public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, FloatBuffer pointer) {
		clientPointer(index, size, type, normalized, stride, copyBytes(pointer));
	}

	public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, IntBuffer pointer) {
		clientPointer(index, size, type, normalized, stride, copyBytes(pointer));
	}

	public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, java.nio.ShortBuffer pointer) {
		clientPointer(index, size, type, normalized, stride, copyBytes(pointer));
	}

	public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, java.nio.DoubleBuffer pointer) {
		clientPointer(index, size, type, normalized, stride, copyBytes(pointer));
	}

	public static void glVertexAttribPointer(int index, int size, boolean normalized, int stride, FloatBuffer pointer) {
		clientPointer(index, size, 0x1406, normalized, stride, copyBytes(pointer));
	}

	public static void glVertexAttribPointer(int index, int size, boolean normalized, int stride, java.nio.DoubleBuffer pointer) {
		clientPointer(index, size, 0x140A, normalized, stride, copyBytes(pointer));
	}

	public static void glVertexAttribPointer(int index, int size, boolean unsigned, boolean normalized, int stride, ByteBuffer pointer) {
		clientPointer(index, size, unsigned ? 0x1401 : 0x1400, normalized, stride, pointer);
	}

	public static void glVertexAttribPointer(int index, int size, boolean unsigned, boolean normalized, int stride, IntBuffer pointer) {
		clientPointer(index, size, unsigned ? 0x1405 : 0x1404, normalized, stride, copyBytes(pointer));
	}

	public static void glVertexAttribPointer(int index, int size, boolean unsigned, boolean normalized, int stride, java.nio.ShortBuffer pointer) {
		clientPointer(index, size, unsigned ? 0x1403 : 0x1402, normalized, stride, copyBytes(pointer));
	}

	private static void setCurrentAttrib(int index, float x, float y, float z, float w) {
		if (index < 0 || index >= CURRENT_ATTRIB.length) return;
		CURRENT_ATTRIB[index][0] = x;
		CURRENT_ATTRIB[index][1] = y;
		CURRENT_ATTRIB[index][2] = z;
		CURRENT_ATTRIB[index][3] = w;
	}

	public static void glVertexAttrib1f(int index, float x) {
		setCurrentAttrib(index, x, 0f, 0f, 1f);
	}

	public static void glVertexAttrib2f(int index, float x, float y) {
		setCurrentAttrib(index, x, y, 0f, 1f);
	}

	public static void glVertexAttrib3f(int index, float x, float y, float z) {
		setCurrentAttrib(index, x, y, z, 1f);
	}

	public static void glVertexAttrib4f(int index, float x, float y, float z, float w) {
		setCurrentAttrib(index, x, y, z, w);
	}

	public static void glVertexAttrib4s(int index, short x, short y, short z, short w) {
		setCurrentAttrib(index, x, y, z, w);
	}

	public static void glVertexAttrib4d(int index, double x, double y, double z, double w) {
		setCurrentAttrib(index, (float) x, (float) y, (float) z, (float) w);
	}

	public static void glVertexAttrib4Nub(int index, byte x, byte y, byte z, byte w) {
		setCurrentAttrib(index, (x & 0xFF) / 255f, (y & 0xFF) / 255f, (z & 0xFF) / 255f, (w & 0xFF) / 255f);
	}

	public static void glDrawArrays(int mode, int first, int count) {
		drawGeneric(mode, first, count, null);
	}

	private static void traceIndices(String kind, int mode, int count, int type, Object where, int[] indices) {
		StringBuilder t = new StringBuilder("elem[").append(kind).append("] mode=").append(mode).append(" count=").append(count)
				.append(" type=").append(type).append(" where=").append(where).append(" i0=");
		if (indices != null) {
			for (int i = 0; i < Math.min(8, indices.length); i++) {
				if (i > 0) t.append(',');
				t.append(indices[i]);
			}
		}
		if (TRACE) glTrace(t.toString());
	}

	public static void glDrawElements(int mode, int count, int type, long offset) {
		byte[] elements = VBO_BUFFERS.get(boundElementBuffer);
		if (elements == null) return;
		int[] indices = readIndices(elements, (int) offset, count, type);
		traceIndices("long", mode, count, type, "buf=" + boundElementBuffer + " off=" + offset + " cap=" + elements.length, indices);
		if (indices != null) drawGeneric(mode, 0, count, indices);
	}

	public static void glDrawElements(int mode, int count, int type, ByteBuffer indices) {
		if (indices == null) return;
		ByteBuffer data = indices.duplicate();
		byte[] bytes = new byte[data.remaining()];
		data.get(bytes);
		int[] order = readIndices(bytes, 0, count, type);
		traceIndices("bytebuffer", mode, count, type, "bytes=" + bytes.length, order);
		if (order != null) drawGeneric(mode, 0, count, order);
	}

	private static int typeSize(int type) {
		switch (type) {
			case 0x1400: case 0x1401: return 1;
			case 0x1402: case 0x1403: case 0x140B: return 2;
			case 0x1406: case 0x1404: case 0x1405: return 4;
			case 0x140A: return 8;
			default: return 4;
		}
	}

	private static int[] readIndices(byte[] data, int offset, int count, int type) {
		int elem = type == 0x1401 ? 1 : type == 0x1403 ? 2 : 4;
		if (offset < 0 || count < 0 || offset + count * elem > data.length) return null;
		int[] order = new int[count];
		for (int i = 0; i < count; i++) {
			int at = offset + i * elem;
			if (elem == 1) order[i] = data[at] & 0xFF;
			else if (elem == 2) order[i] = (data[at] & 0xFF) | ((data[at + 1] & 0xFF) << 8);
			else order[i] = (data[at] & 0xFF) | ((data[at + 1] & 0xFF) << 8)
					| ((data[at + 2] & 0xFF) << 16) | ((data[at + 3] & 0xFF) << 24);
		}
		return order;
	}

	private static float readComponent(byte[] data, long at, int type, boolean normalized) {
		int i = (int) at;
		int size = typeSize(type);
		if (i < 0 || i + size > data.length) return 0f;
		switch (type) {
			case 0x1400: return normalized ? data[i] / 127f : data[i];
			case 0x1401: return normalized ? (data[i] & 0xFF) / 255f : (data[i] & 0xFF);
			case 0x1402: return normalized ? (short) ((data[i] & 0xFF) | (data[i + 1] << 8)) / 32767f
					: (short) ((data[i] & 0xFF) | (data[i + 1] << 8));
			case 0x1403: return normalized ? (((data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8)) & 0xFFFF) / 65535f
					: ((data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8)) & 0xFFFF;
			case 0x1404: return (data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8) | ((data[i + 2] & 0xFF) << 16) | (data[i + 3] << 24);
			case 0x1405: return Float.intBitsToFloat((data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8) | ((data[i + 2] & 0xFF) << 16) | ((data[i + 3] & 0xFF) << 24));
			case 0x140A: {
				long bits = 0;
				for (int b = 0; b < 8; b++) bits |= (long) (data[i + b] & 0xFF) << (8 * b);
				return (float) Double.longBitsToDouble(bits);
			}
			default:
				return Float.intBitsToFloat((data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8) | ((data[i + 2] & 0xFF) << 16) | ((data[i + 3] & 0xFF) << 24));
		}
	}

	private static float readComponentClient(ByteBuffer buffer, long at, int type, boolean normalized) {
		ByteBuffer data = buffer.duplicate();
		int base = data.position();
		int i = base + (int) at;
		int size = typeSize(type);
		if (i < 0 || i + size > data.limit()) return 0f;
		byte[] temp = new byte[size];
		for (int b = 0; b < size; b++) temp[b] = data.get(i + b);
		return readComponent(temp, 0, type, normalized);
	}

	private static void readVertex(VaoState vao, int location, int vertex, float[] out, float dx, float dy, float dz, float dw) {
		out[0] = dx; out[1] = dy; out[2] = dz; out[3] = dw;
		if (location < 0) return;
		AttribState a = vao.attribs.get(location);
		if (a != null && a.enabled) {
			byte[] vbo = a.buffer != 0 ? VBO_BUFFERS.get(a.buffer) : null;
			if (vbo != null || a.client != null) {
				int elem = typeSize(a.type);
				int stride = a.stride > 0 ? a.stride : a.size * elem;
				long base = a.offset + (long) vertex * stride;
				for (int c = 0; c < a.size && c < 4; c++) {
					long at = base + (long) c * elem;
					out[c] = vbo != null ? readComponent(vbo, at, a.type, a.normalized)
							: readComponentClient(a.client, at, a.type, a.normalized);
				}
				return;
			}
		}
		float[] current = CURRENT_ATTRIB[location];
		out[0] = current[0]; out[1] = current[1]; out[2] = current[2]; out[3] = current[3];
	}

	private static int[] expandPrimitives(int mode, int count, int[] indices, int first) {
		int[] src = new int[count];
		for (int i = 0; i < count; i++) src[i] = indices != null ? indices[i] : first + i;
		int[] out;
		int at = 0;
		if (mode == 0x0005) {
			out = new int[Math.max(0, count - 2) * 3];
			for (int i = 0; i + 2 < count; i++) {
				if ((i & 1) == 0) { out[at++] = src[i]; out[at++] = src[i + 1]; out[at++] = src[i + 2]; }
				else { out[at++] = src[i + 1]; out[at++] = src[i]; out[at++] = src[i + 2]; }
			}
		} else if (mode == 0x0006) {
			out = new int[Math.max(0, count - 2) * 3];
			for (int i = 0; i + 2 < count; i++) { out[at++] = src[0]; out[at++] = src[i + 1]; out[at++] = src[i + 2]; }
		} else if (mode == 0x0007) {
			out = new int[count / 4 * 6];
			for (int i = 0; i + 3 < count; i += 4) {
				out[at++] = src[i]; out[at++] = src[i + 1]; out[at++] = src[i + 2];
				out[at++] = src[i]; out[at++] = src[i + 2]; out[at++] = src[i + 3];
			}
		} else {
			out = new int[Math.max(0, count - 2) * 3];
			for (int i = 0; i + 3 < count; i += 2) {
				out[at++] = src[i]; out[at++] = src[i + 1]; out[at++] = src[i + 2];
				out[at++] = src[i + 2]; out[at++] = src[i + 1]; out[at++] = src[i + 3];
			}
		}
		return java.util.Arrays.copyOf(out, at);
	}

	private static String fmt(float value) {
		return String.format(java.util.Locale.ROOT, "%.3f", value);
	}

	private static void appendAttribTrace(StringBuilder t, VaoState vao, int loc) {
		if (loc < 0) return;
		AttribState a = vao.attribs.get(loc);
		if (a == null) {
			t.append(" a").append(loc).append("=none");
			return;
		}
		byte[] data = a.buffer != 0 ? VBO_BUFFERS.get(a.buffer) : null;
		t.append(" a").append(loc).append("={sz=").append(a.size).append(",ty=").append(a.type).append(",n=")
				.append(a.normalized).append(",st=").append(a.stride).append(",off=").append(a.offset).append(",buf=")
				.append(a.buffer).append(",cap=").append(data == null ? -1 : data.length).append(",client=")
				.append(a.client != null ? a.client.remaining() : -1).append(",en=").append(a.enabled).append('}');
	}


	private static boolean stackTraceStarted;
	private static final java.util.HashSet<String> STACK_SEEN = new java.util.HashSet<>();

	private static synchronized void stackTraceOnce(int prog, int count, String v0) {
		try {
			if (!stackTraceStarted) {
				stackTraceStarted = true;
				java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-stack.log"), "");
			}
			if (STACK_SEEN.size() >= 14) return;
			String key = prog + ":" + count;
			if (!STACK_SEEN.add(key)) return;
			StackTraceElement[] st = Thread.currentThread().getStackTrace();
			StringBuilder sb = new StringBuilder();
			sb.append("==== prog=").append(prog).append(" count=").append(count).append(" v0=").append(v0).append("\n");
			int shown = 0;
			for (StackTraceElement e : st) {
				String c = e.getClassName();
				if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.")) continue;
				if (c.startsWith("yt.ren.astatine.compat.")) continue;
				sb.append("  ").append(c).append('.').append(e.getMethodName()).append("(").append(e.getFileName()).append(':')
						.append(e.getLineNumber()).append(")\n");
				if (++shown >= 24) break;
			}
			java.nio.file.Files.writeString(java.nio.file.Paths.get("D:/Temp/astatine-stack.log"), sb.toString(),
					java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		} catch (Throwable ignored) {
		}
	}

	private static void appendUniformMatrix(StringBuilder t, CustomProgram custom, String name) {
		int slot = custom.location(name);
		if (slot < 0 || slot * 4 + 16 > custom.words.length) return;
		t.append(' ').append(name).append('=');
		for (int c = 0; c < 4; c++) {
			t.append('[');
			for (int r = 0; r < 4; r++) {
				if (r > 0) t.append(',');
				t.append(fmt(Float.intBitsToFloat(custom.words[(slot + c) * 4 + r])));
			}
			t.append(']');
		}
	}

	private static void drawGeneric(int mode, int first, int count, int[] indices) {
		CustomProgram custom = currentCustom;
		if (custom == null || count <= 0) return;
		VaoState vao = VAOS.get(boundVao);
		if (vao == null) return;
		int posLoc = -1, colorLoc = -1, uvLoc = -1;
		int[] extraLoc = new int[custom.extraCount];
		java.util.Arrays.fill(extraLoc, -1);
		for (int loc = 0; loc < 16; loc++) {
			int role = custom.roleAt(loc);
			if (role == 0) posLoc = loc;
			else if (role == 1) colorLoc = loc;
			else if (role == 2) uvLoc = loc;
			else if (role >= 3 && role - 3 < extraLoc.length) extraLoc[role - 3] = loc;
		}
		int[] sequence;
		int outMode = mode;
		int groupSize;
		if (mode == 0x0004) {
			sequence = new int[count];
			for (int i = 0; i < count; i++) sequence[i] = indices != null ? indices[i] : first + i;
			groupSize = 3;
		} else if (mode == 0x0005 || mode == 0x0006 || mode == 0x0007 || mode == 0x0008) {
			sequence = expandPrimitives(mode, count, indices, first);
			outMode = 0x0004;
			groupSize = 3;
		} else {
			sequence = new int[count];
			for (int i = 0; i < count; i++) sequence[i] = indices != null ? indices[i] : first + i;
			groupSize = mode == 0x0001 || mode == 0x0002 || mode == 0x0003 ? 2 : 1;
		}
		int drawn = sequence.length;
		if (drawn == 0) return;
		if (drawVertices.capacity() < drawn * STRIDE) {
			drawVertices = ByteBuffer.allocateDirect(drawn * STRIDE * 2).order(ByteOrder.nativeOrder());
		}
		drawVertices.clear();
		int extraCount = custom.extraCount;
		float[] extras = extraCount > 0 ? new float[drawn * extraCount * 4] : null;
		float[] attrib = new float[4];
		for (int vi = 0; vi < drawn; vi++) {
			int vertex = sequence[vi];
			readVertex(vao, posLoc, vertex, attrib, 0f, 0f, 0f, 1f);
			float x = attrib[0], y = attrib[1], z = attrib[2];
			readVertex(vao, colorLoc, vertex, attrib, 1f, 1f, 1f, 1f);
			float r = attrib[0], g = attrib[1], b = attrib[2], a = attrib[3];
			readVertex(vao, uvLoc, vertex, attrib, 0f, 0f, 0f, 0f);
			float u = attrib[0], v = attrib[1];
			drawVertices.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v);
			drawVertices.put(unit(r)).put(unit(g)).put(unit(b)).put(unit(a));
			drawVertices.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
			for (int e = 0; e < extraCount; e++) {
				readVertex(vao, extraLoc[e], vertex, attrib, 0f, 0f, 0f, 1f);
				int at = (vi * extraCount + e) * 4;
				extras[at] = attrib[0];
				extras[at + 1] = attrib[1];
				extras[at + 2] = attrib[2];
				extras[at + 3] = attrib[3];
			}
		}
		{
			StringBuilder t = new StringBuilder();
			t.append("draw prog=").append(custom.id).append(" mode=").append(mode).append(" first=").append(first)
					.append(" count=").append(count).append(" drawn=").append(drawn).append(" indexed=").append(indices != null)
					.append(" extras=").append(extraCount);
			t.append(" roles[");
			for (int l = 0; l < 16; l++) {
				int r = custom.roleAt(l);
				if (r >= 0) t.append(l).append(':').append(r).append(' ');
			}
			t.append("] pos=").append(posLoc).append(" col=").append(colorLoc).append(" uv=").append(uvLoc);
			appendAttribTrace(t, vao, posLoc);
			appendAttribTrace(t, vao, colorLoc);
			appendAttribTrace(t, vao, uvLoc);
			for (int e = 0; e < extraCount; e++) appendAttribTrace(t, vao, extraLoc[e]);
			if (drawn > 1) {
				float sx = drawVertices.getFloat(0), sy = drawVertices.getFloat(4);
				if (Math.abs(sx) < 220f && Math.abs(sy) < 360f) if (TRACE) stackTraceOnce(custom.id, count, fmt(sx) + "," + fmt(sy));
			}
			if (drawn > 0) {
				t.append(" v0=(").append(fmt(drawVertices.getFloat(0))).append(',').append(fmt(drawVertices.getFloat(4))).append(',')
						.append(fmt(drawVertices.getFloat(8))).append(") uv=(").append(fmt(drawVertices.getFloat(12))).append(',')
						.append(fmt(drawVertices.getFloat(16))).append(") rgba=(")
						.append(drawVertices.get(20) & 0xFF).append(',').append(drawVertices.get(21) & 0xFF).append(',')
						.append(drawVertices.get(22) & 0xFF).append(',').append(drawVertices.get(23) & 0xFF).append(')');
				if (extraCount > 0) {
					t.append(" extras0=");
					for (int k = 0; k < extraCount * 4; k++) {
						if (k > 0) t.append(',');
						t.append(fmt(extras[k]));
					}
				}
			}
			appendUniformMatrix(t, custom, "u_Projection");
			appendUniformMatrix(t, custom, "u_View");
			appendUniformMatrix(t, custom, "u_Model");
			if (TRACE) glTrace(t.toString());
		}
		long address = MemoryUtil.memAddress0(drawVertices);
		if (extraCount == 0) {
			WorldDraws.draw(layout(), outMode, address, drawn);
			return;
		}
		int start = 0;
		while (start < drawn) {
			int end = Math.min(drawn, start + groupSize);
			int firstExtra = start * extraCount * 4;
			while (end < drawn) {
				int next = end * extraCount * 4;
				boolean same = true;
				for (int k = 0; k < extraCount * 4; k++) {
					if (extras[firstExtra + k] != extras[next + k]) {
						same = false;
						break;
					}
				}
				if (!same) break;
				end = Math.min(drawn, end + groupSize);
			}
			for (int e = 0; e < extraCount; e++) {
				int at = firstExtra + e * 4;
				custom.setExtra(e, extras[at], extras[at + 1], extras[at + 2], extras[at + 3]);
			}
			GL.programData(custom.words, custom.words.length);
			WorldDraws.draw(layout(), outMode, address + (long) start * STRIDE, end - start);
			start = end;
		}
	}

	// ---- immediate mode ----

	private static boolean inBegin;
	private static int beginMode;
	private static int vertices;
	private static float currentS;
	private static float currentT;
	private static ByteBuffer immediate = ByteBuffer.allocateDirect(1 << 16).order(ByteOrder.nativeOrder());
	private static int layout = -1;

	private static int layout() {
		if (layout < 0) {
			ByteBuffer scratch = ByteBuffer.allocateDirect(4 * 20).order(ByteOrder.nativeOrder());
			// usage, type, count, index, offset: position, uv, colour, normal (same layout as vanilla POSITION_TEX_COLOR_NORMAL)
			scratch.putInt(0).putInt(0).putInt(3).putInt(0).putInt(0);
			scratch.putInt(2).putInt(0).putInt(2).putInt(0).putInt(12);
			scratch.putInt(1).putInt(1).putInt(4).putInt(0).putInt(20);
			scratch.putInt(3).putInt(2).putInt(3).putInt(0).putInt(24);
			layout = Native.registerLayout(MemoryUtil.memAddress0(scratch), 4, STRIDE);
		}
		return layout;
	}

	public static void glBegin(int mode) {
		inBegin = true;
		beginMode = mode;
		vertices = 0;
		immediate.clear();
	}

	public static void glEnd() {
		inBegin = false;
		if (vertices == 0) return;
		if (currentCustom != null && currentCustom.extraCount > 0) {
			currentCustom.setExtrasFrom(CURRENT_ATTRIB);
			GL.programData(currentCustom.words, currentCustom.words.length);
		}
		long source = MemoryUtil.memAddress0(immediate);
		if (!captureDraw(layout(), beginMode, source, vertices)) {
			// luka: through WorldDraws, so inside a shader pack's world pass the draw gets the pack's program (cbui's
			// Block Overlay draws this way); without a pack it is Native.draw as before
			WorldDraws.draw(layout(), beginMode, source, vertices);
		}
		vertices = 0;
	}

	/**
	 * Fixed-function draw of a packed vertex block in the glEnd layout (position, texcoord, colour, normal):
	 * what a legacy client vertex array (glVertexPointer + glEnableClientState + glDrawElements) resolved to.
	 */
	public static void drawPacked(int mode, byte[] data, int count) {
		if (data == null || count <= 0 || data.length < count * STRIDE) return;
		ByteBuffer buffer = ByteBuffer.allocateDirect(count * STRIDE).order(ByteOrder.nativeOrder());
		buffer.put(data, 0, count * STRIDE);
		buffer.position(0);
		long source = MemoryUtil.memAddress0(buffer);
		if (!captureDraw(layout(), mode, source, count)) WorldDraws.draw(layout(), mode, source, count);
	}

	private static void vertex(float x, float y, float z) {
		if (!inBegin) return;
		if (immediate.remaining() < STRIDE) {
			ByteBuffer larger = ByteBuffer.allocateDirect(immediate.capacity() * 2).order(ByteOrder.nativeOrder());
			immediate.flip();
			larger.put(immediate);
			immediate = larger;
		}
		float[] color = GL.currentColor;
		float[] normal = GL.currentNormal;
		immediate.putFloat(x).putFloat(y).putFloat(z).putFloat(currentS).putFloat(currentT);
		immediate.put(unit(color[0])).put(unit(color[1])).put(unit(color[2])).put(unit(color[3]));
		immediate.put((byte) (normal[0] * 127f)).put((byte) (normal[1] * 127f)).put((byte) (normal[2] * 127f)).put((byte) 0);
		vertices++;
	}

	private static byte unit(float value) {
		return (byte) Math.max(0, Math.min(255, (int) (value * 255f + 0.5f)));
	}

	public static void glVertex2f(float x, float y) {
		vertex(x, y, 0f);
	}

	public static void glVertex2d(double x, double y) {
		vertex((float) x, (float) y, 0f);
	}

	public static void glVertex2i(int x, int y) {
		vertex(x, y, 0f);
	}

	public static void glVertex3f(float x, float y, float z) {
		vertex(x, y, z);
	}

	public static void glVertex3d(double x, double y, double z) {
		vertex((float) x, (float) y, (float) z);
	}

	public static void glVertex3i(int x, int y, int z) {
		vertex(x, y, z);
	}

	// ---- display lists: geometry only; state calls made while compiling apply immediately ----

	private static final Map<Integer, List<long[]>> LISTS = new HashMap<>();
	private static int nextList = 1;
	private static List<long[]> compiling;
	private static int compilingId;
	private static boolean compileAndExecute;

	public static int glGenLists(int range) {
		int first = nextList;
		nextList += Math.max(1, range);
		return first;
	}

	public static void glNewList(int list, int mode) {
		release(list);
		compiling = new ArrayList<>(2);
		compilingId = list;
		compileAndExecute = mode == 0x1301; // GL_COMPILE_AND_EXECUTE
	}

	public static void glEndList() {
		if (compiling == null) return;
		LISTS.put(compilingId, compiling);
		compiling = null;
		if (compileAndExecute) glCallList(compilingId);
	}

	public static void glCallList(int list) {
		List<long[]> draws = LISTS.get(list);
		if (draws == null) return;
		for (int i = 0, n = draws.size(); i < n; i++) {
			long[] draw = draws.get(i);
			WorldDraws.drawMesh(draw[0], (int) draw[1]);
		}
	}

	public static void glDeleteLists(int list, int range) {
		for (int i = 0; i < range; i++) release(list + i);
	}

	private static void release(int list) {
		List<long[]> draws = LISTS.remove(list);
		if (draws == null) return;
		for (long[] draw : draws) GL.releaseMesh(draw[0]);
	}

	/** While a display list is being compiled, stores the geometry in it and returns true. */
	public static boolean isCompiling() {
		return compiling != null;
	}

	public static boolean captureDraw(int layout, int mode, long source, int count) {
		if (compiling == null) return false;
		compiling.add(new long[]{Native.uploadMesh(layout, source, count), mode});
		return true;
	}
}
