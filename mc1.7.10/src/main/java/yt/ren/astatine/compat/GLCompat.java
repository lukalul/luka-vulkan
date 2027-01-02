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
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;
import yt.ren.astatine.shaderpack.Shaderpacks;
import yt.ren.astatine.shaderpack.WorldDraws;
import yt.ren.astatine.render.GL;
import yt.ren.astatine.render.GLCapabilities;
import yt.ren.astatine.render.GLState;

/**
 * OpenGL entry points for mods that call LWJGL directly. There is no OpenGL context under this renderer, so
 * {@link GLCompatPlugin} rewrites LWJGL's GL classes: a public static method here with the same name and descriptor
 * as a GL method replaces it, and every other GL method becomes a no-op returning zero, so no call can reach a missing
 * driver and abort the JVM. Custom GLSL shaders and raw framebuffers are therefore inert, not translated.
 *
 * <p>Everything here runs on the game thread, the same thread that writes the renderer's command stream.
 */
public final class GLCompat {
	private static final int STRIDE = 28;

	private GLCompat() {
	}

	// ---- capabilities and fixed state ----

	public static void glEnable(int capability) {
		GL.enable(capability);
	}

	public static void glDisable(int capability) {
		GL.disable(capability);
	}

	public static boolean glIsEnabled(int capability) {
		return GL.isEnabled(capability);
	}

	public static void glBlendEquation(int mode) {
		GL.blendEquation(mode == 0x8008); // GL_MAX; other equations are treated as add
	}

	public static void glBlendFunc(int source, int destination) {
		GL.blendFunc(source, destination, source, destination);
	}

	public static void glBlendFuncSeparate(int sourceColor, int destinationColor, int sourceAlpha, int destinationAlpha) {
		GL.blendFunc(sourceColor, destinationColor, sourceAlpha, destinationAlpha);
	}

	public static void glAlphaFunc(int function, float reference) {
		GL.alphaFunc(function, reference);
	}

	public static void glDepthMask(boolean mask) {
		GL.depthMask(mask);
	}

	public static void glDepthFunc(int function) {
		GL.depthFunc(function);
	}

	public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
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

	public static void glViewport(int x, int y, int width, int height) {
		GL.viewport(x, y, width, height);
	}

	public static void glScissor(int x, int y, int width, int height) {
		GL.scissor(x, y, width, height);
	}

	public static void glLineWidth(float width) {
		GL.lineWidth(width);
	}

	public static void glClear(int mask) {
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
		GL.color(red, green, blue, alpha);
	}

	public static void glColor3f(float red, float green, float blue) {
		GL.color(red, green, blue, 1f);
	}

	public static void glColor4d(double red, double green, double blue, double alpha) {
		GL.color((float) red, (float) green, (float) blue, (float) alpha);
	}

	public static void glColor3d(double red, double green, double blue) {
		GL.color((float) red, (float) green, (float) blue, 1f);
	}

	public static void glColor4ub(byte red, byte green, byte blue, byte alpha) {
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
		GL.matrixMode(mode);
	}

	public static void glLoadIdentity() {
		GL.loadIdentity();
	}

	public static void glPushMatrix() {
		GL.pushMatrix();
	}

	public static void glPopMatrix() {
		GL.popMatrix();
	}

	public static void glTranslatef(float x, float y, float z) {
		GL.translate(x, y, z);
	}

	public static void glTranslated(double x, double y, double z) {
		GL.translate((float) x, (float) y, (float) z);
	}

	public static void glScalef(float x, float y, float z) {
		GL.scale(x, y, z);
	}

	public static void glScaled(double x, double y, double z) {
		GL.scale((float) x, (float) y, (float) z);
	}

	public static void glRotatef(float angle, float x, float y, float z) {
		GL.rotate(angle, x, y, z);
	}

	public static void glRotated(double angle, double x, double y, double z) {
		GL.rotate((float) angle, (float) x, (float) y, (float) z);
	}

	public static void glOrtho(double left, double right, double bottom, double top, double near, double far) {
		GL.ortho((float) left, (float) right, (float) bottom, (float) top, (float) near, (float) far);
	}

	public static void glMultMatrix(FloatBuffer matrix) {
		GL.multMatrix(MemoryUtil.memAddress(matrix));
	}

	public static void glMultMatrixf(FloatBuffer matrix) {
		GL.multMatrix(MemoryUtil.memAddress(matrix));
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

	public static void glTexParameteriv(int target, int name, IntBuffer values) {
		if (name == 0x8E46 && values != null && values.remaining() >= 4) { // GL_TEXTURE_SWIZZLE_RGBA
			int at = values.position();
			for (int i = 0; i < 4; i++) swizzle(0x8E42 + i, values.get(at + i));
		} else if (values != null && values.hasRemaining()) {
			glTexParameteri(target, name, values.get(values.position()));
		}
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

	/**
	 * luka: like glCopyTexSubImage2D of the whole target into the bound texture (RGBA8, same size), for an effect that then
	 * draws over every pixel. The renderer can hand over the picture without copying it. Do not upload to the texture or
	 * delete it before the frame ends. {@code elsewhere}: it is only read while drawing into another framebuffer.
	 */
	public static void takePicture(int width, int height, boolean elsewhere) {
		if (GL.readFramebufferValue() != GL.framebufferValue()) {
			glCopyTexSubImage2D(0x0DE1, 0, 0, 0, 0, 0, width, height);
			return;
		}
		Native.takePicture(width, height, elsewhere);
	}

	// luka: what a texture holds, for mods that check an allocation (GL_TEXTURE_WIDTH and so on)
	public static int glGetTexLevelParameteri(int target, int level, int name) {
		if (target == 0x8064 && name == 0x1000) { // GL_PROXY_TEXTURE_2D, GL_TEXTURE_WIDTH
			return proxyWidth <= Native.maxTextureSize() ? proxyWidth : 0;
		}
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
			case 0x0B45: // GL_CULL_FACE_MODE
				return GL.cullFaceValue();
			default:
				return 0;
		}
	}

	public static void glGetInteger(int name, IntBuffer destination) {
		if (name == 0x0BA2) { // GL_VIEWPORT
			GLState.readViewport(MemoryUtil.memAddress(destination));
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
				return true;
			default:
				return false;
		}
	}

	public static void glGetBoolean(int name, ByteBuffer destination) {
		byte value = (byte) (glGetBoolean(name) ? 1 : 0);
		int at = destination.position();
		int count = name == 0x0C23 ? 4 : 1;
		for (int i = 0; i < count; i++) destination.put(at + i, value);
	}

	public static float glGetFloat(int name) {
		if (name == 0x0BC2) return GL.alphaReferenceValue(); // GL_ALPHA_TEST_REF
		return name == 0x0B21 ? GL.lineWidthValue() : 0f;
	}

	public static void glGetFloat(int name, FloatBuffer destination) {
		switch (name) {
			case 0x0BA6: // GL_MODELVIEW_MATRIX
			case 0x0BA7: // GL_PROJECTION_MATRIX
			case 0x0BA8: // GL_TEXTURE_MATRIX
				GLState.readMatrix(name, MemoryUtil.memAddress(destination));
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

	/** The renderer framebuffer behind an OpenGL-style id, or 0 when it has none (yet). */
	public static long framebufferHandle(int id) {
		Fbo fbo = FRAMEBUFFERS.get(id);
		return fbo == null ? 0L : fbo.handle;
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
		if (target == 0x8064) { // GL_PROXY_TEXTURE_2D: Minecraft.getMaxTextureSize probes this
			if (level == 0) proxyWidth = width;
			return;
		}
		if (level != 0) { // the smaller sizes of a picture are there already, only their contents come in
			if (level > 0 && pixels != null) glTexSubImage2D(target, level, 0, 0, width, height, format, type, pixels);
			return;
		}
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
		upload(tex, handle, 0, 0, 0, width, height, format, type, pixels);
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
		if (level < 0 || level > 30 || pixels == null || width <= 0 || height <= 0) return;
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
		int levelWidth = Math.max(tex.width >> level, 1), levelHeight = Math.max(tex.height >> level, 1);
		if (tex.floating || x < 0 || y < 0 || x + width > levelWidth || y + height > levelHeight) return;
		upload(tex, handle, level, x, y, width, height, format, type, pixels);
	}

	public static void glTexSubImage2D(int target, int level, int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
		if (pixels != null) glTexSubImage2D(target, level, x, y, width, height, format, type, bytesOf(pixels));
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

	/**
	 * Reads width x height pixels from the unpack layout, converts them and sends them to one size ({@code level}) of the
	 * renderer's picture. The game's own sheets come through here on 1.7.10: a size left out stays unfilled memory, and
	 * everything drawn from it in the distance has holes or white spots.
	 */
	private static void upload(Tex tex, long handle, int level, int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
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
		if (level == 0 && tex.copy == null && (base >= 1 && base <= 6) && (long) tex.width * tex.height <= 4096L * 4096L) tex.copy = new byte[tex.width * tex.height * 4];
		if (base == 0 && format == 0x80E1 && !swap && (tex.copy == null || level > 0) && plain(tex.swizzle)) { // already what the renderer stores
			if (stride == width * 4 || height == 1) {
				Native.textureUpload(handle, level, x, y, width, height, MemoryUtil.memAddress0(pixels) + start);
				return;
			}
			ByteBuffer rows = MemoryUtil.memAlloc(width * height * 4);
			try {
				long from = MemoryUtil.memAddress0(pixels) + start, to = MemoryUtil.memAddress0(rows);
				for (int row = 0; row < height; row++) MemoryUtil.memCopy(from + (long) row * stride, to + (long) row * width * 4, width * 4L);
				Native.textureUpload(handle, level, x, y, width, height, to);
			} finally {
				MemoryUtil.memFree(rows);
			}
			return;
		}
		// freed at once: an animated texture sends a picture every tick, more than the collector would clear away in time
		ByteBuffer out = MemoryUtil.memAlloc(width * height * 4);
		try {
			convert(tex, level, x, y, width, height, format, components, pixelBytes, stride, start, swap, base, pixels, out);
			Native.textureUpload(handle, level, x, y, width, height, MemoryUtil.memAddress0(out));
		} finally {
			MemoryUtil.memFree(out);
		}
	}

	private static boolean plain(int[] swizzle) {
		return swizzle[0] == 0x1903 && swizzle[1] == 0x1904 && swizzle[2] == 0x1905 && swizzle[3] == 0x1906;
	}

	private static void convert(Tex tex, int level, int x, int y, int width, int height, int format, int components, int pixelBytes, int stride, int start, boolean swap, int base, ByteBuffer pixels, ByteBuffer out) {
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
				if (level == 0 && tex.copy != null) {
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
			yt.ren.astatine.backend.MainTarget.released(fbo.handle); // luka: shader packs keep views of the main target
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
		if (mainFramebuffer == 0L) mainFramebuffer = fbo.handle;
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
		if (fbo != null && attachment == 0x8CE0) { // GL_COLOR_ATTACHMENT0
			fbo.color = texture;
			fbo.colorRenderbuffer = 0;
			fbo.failed = false;
		}
	}

	public static void glFramebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer) {
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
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
		if (boundRenderbuffer != 0) RENDERBUFFERS.put(boundRenderbuffer, new Renderbuffer(width, height, format));
	}

	public static void glDeleteRenderbuffers(int renderbuffer) {
		RENDERBUFFERS.remove(renderbuffer);
		if (boundRenderbuffer == renderbuffer) boundRenderbuffer = 0;
	}

	public static int glCheckFramebufferStatus(int target) {
		Fbo fbo = target == READ_FRAMEBUFFER ? readFbo : boundFbo;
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
	private static int nextPixelBuffer = 1;
	private static int boundPackBuffer;
	private static int packAlignment = 4;

	public static int glGenBuffers() {
		return nextPixelBuffer++;
	}

	public static void glBindBuffer(int target, int buffer) {
		if (target == 0x88EB) boundPackBuffer = buffer; // GL_PIXEL_PACK_BUFFER
	}

	public static void glBufferData(int target, long size, int usage) {
		if (target == 0x88EB && boundPackBuffer != 0) {
			PIXEL_BUFFERS.put(boundPackBuffer, ByteBuffer.allocateDirect((int) size).order(ByteOrder.nativeOrder()));
		}
	}

	public static ByteBuffer glMapBuffer(int target, int access, long length, ByteBuffer old) {
		ByteBuffer buffer = target == 0x88EB ? PIXEL_BUFFERS.get(boundPackBuffer) : null;
		if (buffer != null) {
			buffer.clear();
			PendingRead read = PENDING_READS.remove(boundPackBuffer);
			if (read != null) Native.readbackFinish(read.ticket, read.format, read.alignment, MemoryUtil.memAddress0(buffer) + read.offset);
		}
		return buffer;
	}

	public static ByteBuffer glMapBuffer(int target, int access) {
		return glMapBuffer(target, access, 0L, null);
	}

	public static boolean glUnmapBuffer(int target) {
		return true;
	}

	public static void glDeleteBuffers(int buffer) {
		PIXEL_BUFFERS.remove(buffer);
		PENDING_READS.remove(buffer);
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
	private static final Map<Integer, CustomProgram> CUSTOM_PROGRAMS = new HashMap<>();
	private static final Map<Integer, String> PROGRAM_LOGS = new HashMap<>();
	private static int nextShader = 1;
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
		return id;
	}

	public static void glAttachShader(int program, int shader) {
		List<Integer> shaders = PROGRAM_SHADERS.get(program);
		if (shaders != null) shaders.add(shader);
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
				CustomProgram linked = CustomProgram.link(vertex, fragment);
				CUSTOM_PROGRAMS.put(program, linked);
				PROGRAM_LOG.info("GLSL program {} runs as Vulkan program {} (uniforms {})", program, linked.id, linked.uniformNames());
			} catch (CustomProgram.LinkException failure) {
				PROGRAM_LOGS.put(program, failure.getMessage());
				PROGRAM_LOG.warn("GLSL program {} did not link: {}", program, failure.getMessage());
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
		CUSTOM_PROGRAMS.remove(program);
		PROGRAM_LOGS.remove(program);
	}

	public static void glUseProgram(int program) {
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
		if (custom != null) return custom.location(text);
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
		long source = MemoryUtil.memAddress0(immediate);
		if (!captureDraw(layout(), beginMode, source, vertices)) {
			// luka: inside a shader pack's world pass the draw binds the pack's program
			if (Shaderpacks.isWorldActive() || yt.ren.astatine.render.PoseGate.recording) {
				WorldDraws.draw(layout(), beginMode, source, vertices);
			} else {
				Native.draw(layout(), beginMode, source, vertices);
			}
		}
		vertices = 0;
	}

	/**
	 * Fixed-function draw of a packed vertex block in the glEnd layout (position, texcoord, colour, normal):
	 * what a legacy client vertex array (glVertexPointer + glEnableClientState + glDrawElements) resolved to.
	 */
	/** Reused for packed draws: a new direct buffer per call made the collector run every few hundred frames. */
	private static ByteBuffer packedScratch;

	public static void drawPacked(int mode, byte[] data, int count) {
		if (data == null || count <= 0 || data.length < count * STRIDE) return;
		int bytes = count * STRIDE;
		ByteBuffer buffer = packedScratch;
		if (buffer == null || buffer.capacity() < bytes) {
			if (buffer != null) MemoryUtil.memFree(buffer);
			packedScratch = buffer = MemoryUtil.memAlloc(Math.max(bytes, 1 << 16)).order(ByteOrder.nativeOrder());
		}
		buffer.clear();
		buffer.put(data, 0, bytes);
		long source = MemoryUtil.memAddress0(buffer);
		if (!captureDraw(layout(), mode, source, count)) {
			if (Shaderpacks.isWorldActive() || yt.ren.astatine.render.PoseGate.recording) {
				WorldDraws.draw(layout(), mode, source, count);
			} else {
				Native.draw(layout(), mode, source, count);
			}
		}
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

	/** By list number (they are given out in order): mesh, mode, mesh, mode, ... */
	private static long[][] lists = new long[4096][];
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
		uploadJoined();
		if (compilingId >= lists.length) lists = java.util.Arrays.copyOf(lists, Math.max(compilingId + 1, lists.length * 2));
		long[] flat = new long[compiling.size() * 2];
		for (int i = 0; i < compiling.size(); i++) {
			flat[i * 2] = compiling.get(i)[0];
			flat[i * 2 + 1] = compiling.get(i)[1];
		}
		lists[compilingId] = flat;
		compiling = null;
		if (compileAndExecute) glCallList(compilingId);
	}

	public static void glCallList(int list) {
		long[] draws = list >= 0 && list < lists.length ? lists[list] : null;
		if (draws == null) return;
		boolean pack = Shaderpacks.isWorldActive() || yt.ren.astatine.render.PoseGate.recording;
		for (int i = 0; i < draws.length; i += 2) {
			if (pack) {
				WorldDraws.drawMesh(draws[i], (int) draws[i + 1]); // luka: shader pack world pass
			} else {
				Native.drawMesh(draws[i], (int) draws[i + 1]);
			}
		}
	}

	public static void glDeleteLists(int list, int range) {
		for (int i = 0; i < range; i++) release(list + i);
	}

	private static void release(int list) {
		if (list < 0 || list >= lists.length || lists[list] == null) return;
		for (int i = 0; i < lists[list].length; i += 2) GL.releaseMesh(lists[list][i]);
		lists[list] = null;
	}

	/** While a display list is being compiled, stores the geometry in it and returns true. */
	public static boolean isCompiling() {
		return compiling != null;
	}

	public static boolean captureDraw(int layout, int mode, long source, int count) {
		if (compiling == null) return false;
		boolean joins = RigFlags.JOIN_LISTS && (mode == GL_QUADS && count % 4 == 0 || mode == GL_TRIANGLES && count % 3 == 0);
		if (joinedCount > 0 && (!joins || layout != joinedLayout || mode != joinedMode)) uploadJoined();
		if (!joins) {
			compiling.add(new long[]{Native.uploadMesh(layout, source, count), mode});
			return true;
		}
		int stride = layout == positionTexLayout ? 20 : layout == GLCompat.layout ? STRIDE : 32;
		int at = joinedCount * stride, bytes = count * stride;
		if (at + bytes > joined.capacity()) {
			ByteBuffer larger = ByteBuffer.allocateDirect(Math.max(at + bytes, joined.capacity() * 2)).order(ByteOrder.nativeOrder());
			Memory.INSTANCE.copy(MemoryUtil.memAddress0(joined), MemoryUtil.memAddress0(larger), at);
			joined = larger;
		}
		Memory.INSTANCE.copy(source, MemoryUtil.memAddress0(joined) + at, bytes);
		joinedLayout = layout;
		joinedMode = mode;
		joinedCount += count;
		return true;
	}

	private static final int GL_QUADS = 7, GL_TRIANGLES = 4;

	/**
	 * Draws of the list being compiled that follow each other and can be one mesh: a list holds geometry only, so nothing
	 * can change between them. 1.7.10 draws every face of every box of a mob on its own, which made a crowd of 40 players
	 * 5,475 draws a frame.
	 */
	private static ByteBuffer joined = ByteBuffer.allocateDirect(1 << 14).order(ByteOrder.nativeOrder());
	private static int joinedLayout, joinedMode, joinedCount;

	private static void uploadJoined() {
		if (joinedCount == 0) return;
		compiling.add(new long[]{Native.uploadMesh(joinedLayout, MemoryUtil.memAddress0(joined), joinedCount), joinedMode});
		joinedCount = 0;
	}
	// ---- 1.7.10: what vanilla calls directly, since it has no GlStateManager ----

	public static void glColorMaterial(int face, int mode) {
		GL.colorMaterial(mode);
	}

	public static void glLogicOp(int operation) {
		GL.logicOp(operation);
	}

	public static void glFogi(int name, int value) {
		if (name == 0x0B65) { // GL_FOG_MODE
			GL.fogMode(value);
			if (Shaderpacks.isInitialized()) Shaderpacks.fogMode(value); // luka: shader pack fog uniforms
		} else if (name == 34138) { // GL_FOG_DISTANCE_MODE_NV
			GL.fogRadial(value == 34139);
		}
	}

	public static void glFogf(int name, float value) {
		switch (name) {
			case 0x0B62:
				GL.fogDensity(value);
				if (Shaderpacks.isInitialized()) Shaderpacks.fogDensity(value); // luka: shader pack fog uniforms
				break;
			case 0x0B63:
				GL.fogStart(value);
				if (Shaderpacks.isInitialized()) CapturedRenderingState.INSTANCE.setFogStart(value);
				break;
			case 0x0B64:
				GL.fogEnd(value);
				if (Shaderpacks.isInitialized()) CapturedRenderingState.INSTANCE.setFogEnd(value);
				break;

			default:
				break;
		}
	}

	public static void glFog(int name, FloatBuffer values) {
		if (name == 0x0B66) { // GL_FOG_COLOR
			int at = values.position();
			GL.fogColor(values.get(at), values.get(at + 1), values.get(at + 2), values.get(at + 3));
		}
	}

	public static void glLight(int light, int name, FloatBuffer values) {
		int at = values.position();
		GL.light(light, name, values.get(at), values.get(at + 1), values.get(at + 2), values.get(at + 3));
	}

	public static void glLightModel(int name, FloatBuffer values) {
		if (name == 0x0B53) { // GL_LIGHT_MODEL_AMBIENT
			int at = values.position();
			GL.lightModelAmbient(values.get(at), values.get(at + 1), values.get(at + 2), values.get(at + 3));
		}
	}

	public static void glTexGeni(int coordinate, int name, int value) {
		GL.texGenMode(coordinate - 0x2000, value);
	}

	public static void glTexGen(int coordinate, int name, FloatBuffer plane) {
		int at = plane.position();
		GL.texGenPlane(coordinate - 0x2000, name, plane.get(at), plane.get(at + 1), plane.get(at + 2), plane.get(at + 3));
	}

	public static void glCallLists(IntBuffer lists) {
		for (int i = lists.position(); i < lists.limit(); i++) {
			glCallList(lists.get(i));
		}
	}

	public static void glFlush() {
	}

	private static int proxyWidth;

	public static float glGetTexParameterf(int target, int name) {
		Tex tex = TEXTURES.get(TextureNames.current());
		Float value = tex == null ? null : tex.parameters.get(name);
		return value == null ? 0f : value;
	}

	public static int glGetTexParameteri(int target, int name) {
		return (int) glGetTexParameterf(target, name);
	}

	public static void glGetTexImage(int target, int level, int format, int type, IntBuffer pixels) {
		long texture = Native.activeTexture();
		if (texture != 0L) {
			Native.readTexture(texture, MemoryUtil.memAddress(pixels));
		}
	}

	public static void glReadPixels(int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
		if (readBytes(width, height, format) > pixels.remaining() * 4L) return;
		long ticket = beginRead(x, y, width, height);
		if (ticket != 0L) Native.readbackFinish(ticket, format, packAlignment, MemoryUtil.memAddress(pixels));
	}

	private static final int[] TESSELATOR_LAYOUTS = new int[16];

	/** Layout of Tesselator's 32-byte vertex records, with only the attributes that vertex actually has. */
	public static int tesselatorLayout(boolean textured, boolean colored, boolean normals, boolean brightness) {
		int key = (textured ? 1 : 0) | (colored ? 2 : 0) | (normals ? 4 : 0) | (brightness ? 8 : 0);
		int cached = TESSELATOR_LAYOUTS[key] - 1;
		if (cached >= 0) return cached;
		ByteBuffer scratch = ByteBuffer.allocateDirect(5 * 4 * 5).order(ByteOrder.nativeOrder());
		int elements = 1;
		// usage (0 position, 1 colour, 2 uv, 3 normal), type (0 float, 1 ubyte, 2 byte, 4 short), count, index, offset
		scratch.putInt(0).putInt(0).putInt(3).putInt(0).putInt(0);
		if (textured) {
			scratch.putInt(2).putInt(0).putInt(2).putInt(0).putInt(12);
			elements++;
		}
		if (colored) {
			scratch.putInt(1).putInt(1).putInt(4).putInt(0).putInt(20);
			elements++;
		}
		if (normals) {
			scratch.putInt(3).putInt(2).putInt(3).putInt(0).putInt(24);
			elements++;
		}
		if (brightness) {
			scratch.putInt(2).putInt(4).putInt(2).putInt(1).putInt(28);
			elements++;
		}
		int layout = Native.registerLayout(MemoryUtil.memAddress0(scratch), elements, 32);
		TESSELATOR_LAYOUTS[key] = layout + 1;
		return layout;
	}

	private static int positionTexLayout = -1;

	/** The layout of position xyz + uv vertices (20 bytes), registered once. */
	public static int positionTexLayout() {
		if (positionTexLayout < 0) {
			ByteBuffer scratch = ByteBuffer.allocateDirect(2 * 20).order(ByteOrder.nativeOrder());
			scratch.putInt(0).putInt(0).putInt(3).putInt(0).putInt(0);
			scratch.putInt(2).putInt(0).putInt(2).putInt(0).putInt(12);
			positionTexLayout = Native.registerLayout(MemoryUtil.memAddress0(scratch), 2, 20);
		}
		return positionTexLayout;
	}

	/** luka (2026-12-02): a kept mesh (TextMeshes), through the shader pack's world pass when one draws the world. */
	public static void drawKeptMesh(long mesh, int mode) {
		if (Shaderpacks.isWorldActive() || yt.ren.astatine.render.PoseGate.recording) {
			WorldDraws.drawMesh(mesh, mode);
		} else {
			Native.drawMesh(mesh, mode);
		}
	}

	/** Draws vertices of position xyz and uv (20 bytes) as quads with the current colour; text uses this. */
	public static void drawPositionTex(ByteBuffer vertices, int count) {
		positionTexLayout();
		long source = MemoryUtil.memAddress0(vertices);
		if (!captureDraw(positionTexLayout, 7, source, count)) {
			if (Shaderpacks.isWorldActive() || yt.ren.astatine.render.PoseGate.recording) {
				WorldDraws.draw(positionTexLayout, 7, source, count); // luka: shader pack world pass
			} else {
				Native.draw(positionTexLayout, 7, source, count);
			}
		}
	}
}
