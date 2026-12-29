// opengl32.dll proxy for the compat host: gives native overlays a working OpenGL entry-point table backed by the
// host's GlBridge (Java, over GLCompat). Loaded into the game process under the name opengl32.dll.
#define WIN32_LEAN_AND_MEAN
#define NOGDI
#include <windows.h>
#include <jni.h>
#include <cstring>
#include <cstdint>
#include <cstdarg>
#include <cstdio>
#include <string>
#include <vector>

namespace {

    JavaVM *g_vm = nullptr;
    void plog(const char *fmt, ...) {
        wchar_t dir[MAX_PATH];
        if (!GetTempPathW(MAX_PATH, dir)) return;
        std::wstring path = dir;
        path += L"glproxy.log";
        FILE *file = nullptr;
        _wfopen_s(&file, path.c_str(), L"a");
        if (!file) return;
        va_list ap; va_start(ap, fmt); vfprintf(file, fmt, ap); va_end(ap);
        fclose(file);
    }
    jclass g_bridge = nullptr;
    jmethodID mCall = nullptr;
    jmethodID mCallString = nullptr;
    jmethodID mTexImage = nullptr;

    JNIEnv *jniEnv() {
        if (!g_vm) return nullptr;
        JNIEnv *env = nullptr;
        jint r = g_vm->GetEnv((void **) &env, JNI_VERSION_1_8);
        if (r == JNI_OK && env) return env;
        r = g_vm->AttachCurrentThreadAsDaemon((void **) &env, nullptr);
        return r == JNI_OK ? env : nullptr;
    }

    long long op(int code, unsigned long long a = 0, unsigned long long b = 0, unsigned long long c = 0,
                 unsigned long long d = 0, unsigned long long e = 0, unsigned long long f = 0,
                 unsigned long long g = 0, unsigned long long h = 0, jbyteArray data = nullptr) {
        JNIEnv *env = jniEnv();
        if (!env || !g_bridge || !mCall) return 0;
        jlong r = env->CallStaticLongMethod(g_bridge, mCall, (jint) code, (jlong) a, (jlong) b, (jlong) c, (jlong) d,
                                            (jlong) e, (jlong) f, (jlong) g, (jlong) h, data);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            plog("op %d EXCEPTION\n", code);
            return 0;
        }
        return (long long) r;
    }

    long long fb(float v) {
        unsigned int u = 0;
        std::memcpy(&u, &v, 4);
        return (long long) u;
    }

    long long db(double v) {
        return fb((float) v);
    }

    jbyteArray copyBytes(const void *ptr, int length) {
        if (!ptr || length <= 0) return nullptr;
        JNIEnv *env = jniEnv();
        if (!env) return nullptr;
        jbyteArray array = env->NewByteArray(length);
        if (!array) return nullptr;
        env->SetByteArrayRegion(array, 0, length, (const jbyte *) ptr);
        return array;
    }

    jbyteArray copyString(const char *text) {
        if (!text) return nullptr;
        return copyBytes(text, (int) std::strlen(text));
    }

    long long opArray(int code, jbyteArray data, unsigned long long a = 0, unsigned long long b = 0,
                      unsigned long long c = 0, unsigned long long d = 0, unsigned long long e = 0,
                      unsigned long long f = 0, unsigned long long g = 0, unsigned long long h = 0) {
        JNIEnv *env = jniEnv();
        long long r = op(code, a, b, c, d, e, f, g, h, data);
        if (env && data) env->DeleteLocalRef(data);
        return r;
    }

    int comps(int format) {
        switch (format) {
            case 0x1903: case 0x1904: case 0x1905: case 0x1906: case 0x1909: return 1;
            case 0x190A: case 0x8227: return 2;
            case 0x1907: case 0x80E0: return 3;
            default: return 4;
        }
    }

    int typeSize(int type) {
        switch (type) {
            case 0x1400: case 0x1401: return 1; // BYTE, UNSIGNED_BYTE
            case 0x1402: case 0x1403: return 2; // SHORT, UNSIGNED_SHORT
            default: return 4;
        }
    }

    int g_unpackRowLength, g_unpackSkipRows, g_unpackSkipPixels, g_unpackAlignment = 4;

    // ---- legacy fixed-function client vertex arrays (glVertexPointer + glEnableClientState + glDrawElements) ----
    struct ClientArray {
        bool enabled = false;
        int size = 0;
        unsigned type = 0;
        int stride = 0;
        const void *pointer = nullptr;
    };
    ClientArray g_clientVertex, g_clientNormal, g_clientColor, g_clientTexCoord;
    float g_currentColor[4] = {1.0f, 1.0f, 1.0f, 1.0f};
    unsigned g_boundArrayBuffer = 0, g_boundVertexArray = 0;

    unsigned clientTypeSize(unsigned type) {
        switch (type) {
            case 0x1400: case 0x1401: return 1;
            case 0x1402: case 0x1403: case 0x140B: return 2;
            case 0x140A: return 8;
            default: return 4;
        }
    }

    float clientComponent(const unsigned char *p, unsigned type, bool normalized) {
        switch (type) {
            case 0x1400: {
                signed char v = (signed char) *p;
                if (!normalized) return (float) v;
                return v < 0 ? v / 128.0f : v / 127.0f;
            }
            case 0x1401: {
                unsigned char v = *p;
                return normalized ? v / 255.0f : (float) v;
            }
            case 0x1402: {
                short v; std::memcpy(&v, p, 2);
                return normalized ? v / 32767.0f : (float) v;
            }
            case 0x1403: {
                unsigned short v; std::memcpy(&v, p, 2);
                return normalized ? v / 65535.0f : (float) v;
            }
            case 0x1404: { int v; std::memcpy(&v, p, 4); return (float) v; }
            case 0x1405: { unsigned v; std::memcpy(&v, p, 4); return (float) v; }
            default: { float v = 0.0f; std::memcpy(&v, p, 4); return v; }
        }
    }

    unsigned char clientByte(float v) {
        if (!(v > 0.0f)) return 0;
        if (v >= 1.0f) return 255;
        return (unsigned char) (v * 255.0f + 0.5f);
    }

    void packClientVertex(unsigned index, unsigned char *vtx) {
        std::memset(vtx, 0, 28);
        float pos[3] = {0.0f, 0.0f, 0.0f};
        if (g_clientVertex.enabled && g_clientVertex.pointer && g_clientVertex.size > 0) {
            unsigned es = clientTypeSize(g_clientVertex.type);
            unsigned stride = g_clientVertex.stride > 0 ? (unsigned) g_clientVertex.stride : es * (unsigned) g_clientVertex.size;
            const unsigned char *p = (const unsigned char *) g_clientVertex.pointer + (size_t) index * stride;
            for (int k = 0; k < g_clientVertex.size && k < 3; k++) pos[k] = clientComponent(p + (size_t) k * es, g_clientVertex.type, false);
        }
        std::memcpy(vtx, pos, 12);
        float uv[2] = {0.0f, 0.0f};
        if (g_clientTexCoord.enabled && g_clientTexCoord.pointer && g_clientTexCoord.size > 0) {
            unsigned es = clientTypeSize(g_clientTexCoord.type);
            unsigned stride = g_clientTexCoord.stride > 0 ? (unsigned) g_clientTexCoord.stride : es * (unsigned) g_clientTexCoord.size;
            const unsigned char *p = (const unsigned char *) g_clientTexCoord.pointer + (size_t) index * stride;
            for (int k = 0; k < g_clientTexCoord.size && k < 2; k++) uv[k] = clientComponent(p + (size_t) k * es, g_clientTexCoord.type, false);
        }
        std::memcpy(vtx + 12, uv, 8);
        unsigned char rgba[4] = {clientByte(g_currentColor[0]), clientByte(g_currentColor[1]), clientByte(g_currentColor[2]), clientByte(g_currentColor[3])};
        if (g_clientColor.enabled && g_clientColor.pointer && g_clientColor.size > 0) {
            unsigned es = clientTypeSize(g_clientColor.type);
            unsigned stride = g_clientColor.stride > 0 ? (unsigned) g_clientColor.stride : es * (unsigned) g_clientColor.size;
            const unsigned char *p = (const unsigned char *) g_clientColor.pointer + (size_t) index * stride;
            bool normalized = g_clientColor.type != 0x1406 && g_clientColor.type != 0x1404 && g_clientColor.type != 0x1405;
            float c[4] = {1.0f, 1.0f, 1.0f, 1.0f};
            for (int k = 0; k < g_clientColor.size && k < 4; k++) c[k] = clientComponent(p + (size_t) k * es, g_clientColor.type, normalized);
            for (int k = 0; k < 4; k++) rgba[k] = clientByte(c[k]);
        }
        std::memcpy(vtx + 20, rgba, 4);
        vtx[24] = 0; vtx[25] = 0; vtx[26] = 0; vtx[27] = 0;
    }

    void clientDraw(int mode, int count, unsigned type, const void *indices, int first) {
        if (count <= 0 || count > (1 << 20)) return;
        std::vector<unsigned char> packed;
        packed.resize((size_t) count * 28);
        unsigned char vtx[28];
        for (int k = 0; k < count; k++) {
            unsigned index;
            if (indices) {
                const unsigned char *p = (const unsigned char *) indices;
                if (type == 0x1401) index = p[k];
                else if (type == 0x1403) { unsigned short v; std::memcpy(&v, p + (size_t) k * 2, 2); index = v; }
                else { unsigned v = 0; std::memcpy(&v, p + (size_t) k * 4, 4); index = v; }
            } else {
                index = (unsigned) (first + k);
            }
            packClientVertex(index, vtx);
            std::memcpy(&packed[(size_t) k * 28], vtx, 28);
        }
        jbyteArray data = copyBytes(packed.data(), (int) packed.size());
        opArray(130, data, (unsigned) mode, (unsigned) count);
    }

    void glEnableClientState(unsigned cap) {
        if (cap == 0x8074) g_clientVertex.enabled = true;
        else if (cap == 0x8075) g_clientNormal.enabled = true;
        else if (cap == 0x8076) g_clientColor.enabled = true;
        else if (cap == 0x8078) g_clientTexCoord.enabled = true;
    }
    void glDisableClientState(unsigned cap) {
        if (cap == 0x8074) g_clientVertex.enabled = false;
        else if (cap == 0x8075) g_clientNormal.enabled = false;
        else if (cap == 0x8076) g_clientColor.enabled = false;
        else if (cap == 0x8078) g_clientTexCoord.enabled = false;
    }
    void glVertexPointer(int size, unsigned type, int stride, const void *pointer) { g_clientVertex.size = size; g_clientVertex.type = type; g_clientVertex.stride = stride; g_clientVertex.pointer = pointer; }
    void glNormalPointer(unsigned type, int stride, const void *pointer) { g_clientNormal.size = 3; g_clientNormal.type = type; g_clientNormal.stride = stride; g_clientNormal.pointer = pointer; }
    void glColorPointer(int size, unsigned type, int stride, const void *pointer) { g_clientColor.size = size; g_clientColor.type = type; g_clientColor.stride = stride; g_clientColor.pointer = pointer; }
    void glTexCoordPointer(int size, unsigned type, int stride, const void *pointer) { g_clientTexCoord.size = size; g_clientTexCoord.type = type; g_clientTexCoord.stride = stride; g_clientTexCoord.pointer = pointer; }

    // GLAD2 for a GL 3.0+ context insists on glGetStringi and a non-empty GL_NUM_EXTENSIONS list.
    static const char *const kExtensions[] = { "GL_EXT_texture_filter_anisotropic" };
    static const unsigned kExtensionCount = sizeof kExtensions / sizeof kExtensions[0];

    const unsigned char *glGetStringi(unsigned name, unsigned index) {
        if (name != 0x1F03 || index >= kExtensionCount) return nullptr;
        return (const unsigned char *) kExtensions[index];
    }

    long long texImage(int which, int target, int level, int internalFormat, int width, int height, int border,
                       int format, int type, int x, int y, const void *pixels) {
        JNIEnv *env = jniEnv();
        if (!env || !g_bridge || !mTexImage) return 0;
        jbyteArray data = nullptr;
        if (pixels) {
            long long bpp = (long long) comps(format) * typeSize(type);
            long long rowLen = g_unpackRowLength > 0 ? g_unpackRowLength : width;
            long long align = g_unpackAlignment > 0 ? g_unpackAlignment : 4;
            long long stride = (rowLen * bpp + align - 1) / align * align;
            long long length = (long long) width * height * bpp;
            if (which == 1) {
                long long needed = ((long long) g_unpackSkipRows + height) * stride;
                if (needed > length) length = needed;
            }
            if (length > 0 && length < (64LL << 20)) data = copyBytes(pixels, (int) length);
        }
        jlong r = env->CallStaticLongMethod(g_bridge, mTexImage, which, target, level, internalFormat, width, height,
                                            border, format, type, x, y, data);
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (data) env->DeleteLocalRef(data);
        return (long long) r;
    }

    long long opString(int code, const char *name, unsigned long long a = 0) {
        JNIEnv *env = jniEnv();
        jbyteArray data = copyString(name);
        long long r = op(code, a, 0, 0, 0, 0, 0, 0, 0, data);
        if (env && data) env->DeleteLocalRef(data);
        return r;
    }

    // Generic no-op for unsupported entry points (returns 0).
    long long retZero() { return 0; }

    // ---- GL thunks ----
    void glEnable(unsigned c) { op(1, c); }
    void glDisable(unsigned c) { op(2, c); }
    unsigned char glIsEnabled(unsigned c) { return (unsigned char) op(3, c); }
    void glBlendFunc(unsigned s, unsigned d) { op(4, s, d); }
    void glBlendFuncSeparate(unsigned sc, unsigned dc, unsigned sa, unsigned da) { op(5, sc, dc, sa, da); }
    void glDepthMask(unsigned char m) { op(6, m); }
    void glDepthFunc(unsigned f) { op(7, f); }
    void glAlphaFunc(unsigned f, float r) { op(8, f, fb(r)); }
    void glCullFace(unsigned m) { op(9, m); }
    void glPolygonOffset(float f, float u) { op(10, fb(f), fb(u)); }
    void glShadeModel(unsigned m) { op(11, m); }
    void glViewport(int x, int y, int w, int h) { op(12, (unsigned) x, (unsigned) y, (unsigned) w, (unsigned) h); }
    void glScissor(int x, int y, int w, int h) { op(13, (unsigned) x, (unsigned) y, (unsigned) w, (unsigned) h); }
    void glLineWidth(float w) { op(14, fb(w)); }
    void glClear(unsigned m) { op(15, m); }
    void glClearColor(float r, float g, float b, float a) { op(16, fb(r), fb(g), fb(b), fb(a)); }
    void glClearDepth(double d) { op(17, db(d)); }
    void glClearDepthf(float d) { op(17, fb(d)); }
    void glClearStencil(int s) { op(18, s); }
    void glPushAttrib(unsigned m) { op(19, m); }
    void glPopAttrib() { op(20); }
    void setClientColor(float r, float g, float b, float a) { g_currentColor[0] = r; g_currentColor[1] = g; g_currentColor[2] = b; g_currentColor[3] = a; }
    void glColor4f(float r, float g, float b, float a) { setClientColor(r, g, b, a); op(21, fb(r), fb(g), fb(b), fb(a)); }
    void glColor3f(float r, float g, float b) { setClientColor(r, g, b, 1.0f); op(22, fb(r), fb(g), fb(b)); }
    void glColor4ub(unsigned char r, unsigned char g, unsigned char b, unsigned char a) { setClientColor(r / 255.0f, g / 255.0f, b / 255.0f, a / 255.0f); op(23, r, g, b, a); }
    void glColor3ub(unsigned char r, unsigned char g, unsigned char b) { setClientColor(r / 255.0f, g / 255.0f, b / 255.0f, 1.0f); op(23, r, g, b, 255); }
    void glColor4d(double r, double g, double b, double a) { setClientColor((float) r, (float) g, (float) b, (float) a); op(21, db(r), db(g), db(b), db(a)); }
    void glColor3d(double r, double g, double b) { setClientColor((float) r, (float) g, (float) b, 1.0f); op(22, db(r), db(g), db(b)); }
    void glColor4b(signed char r, signed char g, signed char b, signed char a) { setClientColor(r / 127.0f, g / 127.0f, b / 127.0f, a / 127.0f); op(23, (unsigned char) r, (unsigned char) g, (unsigned char) b, (unsigned char) a); }
    void glNormal3f(float x, float y, float z) { op(24, fb(x), fb(y), fb(z)); }
    void glTexCoord2f(float s, float t) { op(25, fb(s), fb(t)); }
    void glTexCoord2d(double s, double t) { op(92, db(s), db(t)); }
    void glMatrixMode(unsigned m) { op(26, m); }
    void glLoadIdentity() { op(27); }
    void glPushMatrix() { op(28); }
    void glPopMatrix() { op(29); }
    void glTranslatef(float x, float y, float z) { op(30, fb(x), fb(y), fb(z)); }
    void glTranslated(double x, double y, double z) { op(30, db(x), db(y), db(z)); }
    void glScalef(float x, float y, float z) { op(31, fb(x), fb(y), fb(z)); }
    void glScaled(double x, double y, double z) { op(31, db(x), db(y), db(z)); }
    void glRotatef(float a, float x, float y, float z) { op(32, fb(a), fb(x), fb(y), fb(z)); }
    void glRotated(double a, double x, double y, double z) { op(32, db(a), db(x), db(y), db(z)); }
    void glOrtho(double l, double r, double b, double t, double n, double f) { op(33, db(l), db(r), db(b), db(t), db(n), db(f)); }
    void glColorMask(unsigned char r, unsigned char g, unsigned char b, unsigned char a) { op(34, r, g, b, a); }
    void glBlendEquation(unsigned m) { op(35, m); }
    int glGetInteger(unsigned p) { return (int) op(36, p); }
    float glGetFloat(unsigned p) { return (float) op(37, p); }
    unsigned glGetError() { return 0; }
    void glGetFloatv(unsigned p, float *out) {
        JNIEnv *env = jniEnv();
        if (!out) return;
        jbyteArray data = nullptr;
        if (env) data = env->NewByteArray(64);
        long long count = op(39, p, 0, 0, 0, 0, 0, 0, 0, data);
        if (count <= 0) count = 1;
        if (count > 16) count = 16;
        if (env && data) {
            jbyte buf[64];
            env->GetByteArrayRegion(data, 0, 64, buf);
            std::memcpy(out, buf, (size_t) (count * 4));
            env->DeleteLocalRef(data);
        }
    }
    void glGetIntegerv(unsigned p, int *out) {
        if (!out) return;
        if (p == 0x821D) { // GL_NUM_EXTENSIONS
            *out = (int) kExtensionCount;
            return;
        }
        JNIEnv *env = jniEnv();
        jbyteArray data = nullptr;
        if (env) data = env->NewByteArray(64);
        long long count = op(41, p, 0, 0, 0, 0, 0, 0, 0, data);
        if (count <= 0) count = 1;
        if (count > 16) count = 16;
        if (env && data) {
            jbyte buf[64];
            env->GetByteArrayRegion(data, 0, 64, buf);
            std::memcpy(out, buf, (size_t) (count * 4));
            env->DeleteLocalRef(data);
        }
    }
    void glTexImage2D(unsigned target, int level, int internalFormat, int w, int h, int border, unsigned format,
                      unsigned type, const void *pixels) {
        texImage(0, target, level, internalFormat, w, h, border, format, type, 0, 0, pixels);
    }
    void glTexSubImage2D(unsigned target, int level, int x, int y, int w, int h, unsigned format, unsigned type,
                         const void *pixels) {
        texImage(1, target, level, 0, w, h, 0, format, type, x, y, pixels);
    }
    void glTexParameteri(unsigned target, unsigned name, int value) { op(44, target, name, (unsigned) value); }
    void glTexParameterf(unsigned target, unsigned name, float value) { op(45, target, name, fb(value)); }
    void glTexParameteriv(unsigned target, unsigned name, const int *values) {
        op(46, target, name, values ? (unsigned) values[0] : 0);
    }
    void glActiveTexture(unsigned unit) { op(47, unit); }
    void glBindTexture(unsigned target, unsigned texture) { op(48, target, texture); }
    void glGenTextures(int n, unsigned *out) { for (int i = 0; i < n; i++) out[i] = (unsigned) op(49); }
    void glDeleteTextures(int n, const unsigned *ids) { for (int i = 0; i < n; i++) op(50, ids[i]); }
    void glPixelStorei(unsigned name, int value) {
        if (name == 0x0CF2) g_unpackRowLength = value;
        else if (name == 0x0CF3) g_unpackSkipRows = value;
        else if (name == 0x0CF4) g_unpackSkipPixels = value;
        else if (name == 0x0CF5) g_unpackAlignment = value;
        op(51, name, (unsigned) value);
    }
    void glGenBuffers(int n, unsigned *out) { for (int i = 0; i < n; i++) out[i] = (unsigned) op(52); }
    void glBindBuffer(unsigned target, unsigned buffer) { if (target == 0x8892) g_boundArrayBuffer = buffer; op(53, target, buffer); }
    void glBufferData(unsigned target, long long size, const void *data, unsigned usage) {
        jbyteArray bytes = data ? copyBytes(data, (int) size) : nullptr;
        opArray(54, bytes, target, (unsigned long long) size, 0, usage);
    }
    void glBufferSubData(unsigned target, long long offset, long long size, const void *data) {
        jbyteArray bytes = data ? copyBytes(data, (int) size) : nullptr;
        opArray(55, bytes, target, (unsigned long long) offset, (unsigned long long) size);
    }
    void glDeleteBuffers(int n, const unsigned *ids) { for (int i = 0; i < n; i++) op(56, ids[i]); }
    void glGenVertexArrays(int n, unsigned *out) { for (int i = 0; i < n; i++) out[i] = (unsigned) op(57); }
    void glBindVertexArray(unsigned array) { g_boundVertexArray = array; op(58, array); }
    void glDeleteVertexArrays(int n, const unsigned *ids) { for (int i = 0; i < n; i++) op(59, ids[i]); }
    void glVertexAttribPointer(unsigned index, int size, unsigned type, unsigned char normalized, int stride,
                               const void *pointer) {
        op(60, index, (unsigned) size, type, normalized ? 1 : 0, (unsigned) stride, (unsigned long long) (uintptr_t) pointer);
    }
    void glEnableVertexAttribArray(unsigned index) { op(61, index); }
    void glDisableVertexAttribArray(unsigned index) { op(62, index); }
    void glDrawArrays(unsigned mode, int first, int count) {
        if (g_clientVertex.enabled && g_clientVertex.pointer && g_boundArrayBuffer == 0 && g_boundVertexArray == 0) {
            clientDraw(mode, count, 0, nullptr, first);
            return;
        }
        op(63, mode, (unsigned) first, (unsigned) count);
    }
    void glDrawElements(unsigned mode, int count, unsigned type, const void *indices) {
        if (g_clientVertex.enabled && g_clientVertex.pointer && indices && g_boundArrayBuffer == 0 && g_boundVertexArray == 0) {
            clientDraw(mode, count, type, indices, 0);
            return;
        }
        op(64, mode, (unsigned) count, type, (unsigned long long) (uintptr_t) indices);
    }
    unsigned glCreateShader(unsigned type) { return (unsigned) op(65, type); }
    void glShaderSource(unsigned shader, int count, const char *const *strings, const int *lengths) {
        if (!strings || count <= 0) {
            op(66, shader);
            return;
        }
        std::string source;
        for (int i = 0; i < count; i++) {
            const char *s = strings[i];
            if (!s) continue;
            int n = lengths ? lengths[i] : (int) std::strlen(s);
            if (n < 0) continue;
            source.append(s, n);
        }
        jbyteArray data = copyBytes(source.data(), (int) source.size());
        opArray(66, data, shader);
    }
    void glCompileShader(unsigned shader) { op(67, shader); }
    void glGetShaderiv(unsigned shader, unsigned pname, int *params) {
        long long r = op(68, shader, pname);
        if (params) *params = (int) r;
    }
    void glGetShaderInfoLog(unsigned shader, int bufSize, int *length, char *infoLog) {
        if (length) *length = 0;
        if (infoLog && bufSize > 0) infoLog[0] = 0;
    }
    unsigned glCreateProgram() { return (unsigned) op(70); }
    void glAttachShader(unsigned prog, unsigned shader) { op(71, prog, shader); }
    void glBindAttribLocation(unsigned prog, unsigned index, const char *name) { opString(72, name, prog); }
    void glLinkProgram(unsigned prog) { op(73, prog); }
    void glGetProgramiv(unsigned prog, unsigned pname, int *params) {
        long long r = op(69, prog, pname);
        if (params) *params = (int) r;
    }
    void glGetProgramInfoLog(unsigned prog, int bufSize, int *length, char *infoLog) {
        if (length) *length = 0;
        if (infoLog && bufSize > 0) infoLog[0] = 0;
    }
    void glUseProgram(unsigned prog) { op(74, prog); }
    int glGetUniformLocation(unsigned prog, const char *name) { return (int) opString(75, name, prog); }
    void glUniform1i(int location, int value) { op(76, (unsigned) location, (unsigned) value); }
    void glUniform2f(int location, float x, float y) { op(77, (unsigned) location, fb(x), fb(y)); }
    void glUniform2fv(int location, int count, const float *value) {
        if (!value || count <= 0) return;
        jbyteArray data = copyBytes(value, count * 8);
        opArray(111, data, (unsigned) location, (unsigned) count);
    }
    void glUniform4fv(int location, int count, const float *value) {
        if (!value || count <= 0) return;
        jbyteArray data = copyBytes(value, count * 16);
        opArray(112, data, (unsigned) location, (unsigned) count);
    }
    unsigned glGetUniformBlockIndex(unsigned prog, const char *name) { (void) prog; (void) name; return 0; }
    void glUniformBlockBinding(unsigned prog, unsigned blockIndex, unsigned binding) { (void) prog; (void) blockIndex; (void) binding; }
    void glBindBufferRange(unsigned target, unsigned index, unsigned buffer, long long offset, long long size) {
        op(115, target, index, buffer, (unsigned long long) offset, (unsigned long long) size);
    }
    void glUniform1f(int location, float x) { op(78, (unsigned) location, fb(x)); }
    void glUniform3f(int location, float x, float y, float z) { op(79, (unsigned) location, fb(x), fb(y), fb(z)); }
    void glUniform4f(int location, float x, float y, float z, float w) { op(80, (unsigned) location, fb(x), fb(y), fb(z), fb(w)); }
    int glGetAttribLocation(unsigned prog, const char *name) { return (int) opString(81, name, prog); }
    void glGenerateMipmap(unsigned target) { op(82, target); }
    void glStencilFunc(unsigned func, int ref, unsigned mask) { op(83, func, (unsigned) ref, mask); }
    void glStencilOp(unsigned sfail, unsigned dpfail, unsigned dppass) { op(84, sfail, dpfail, dppass); }
    void glStencilMask(unsigned mask) { op(85, mask); }
    void glStencilFuncSeparate(unsigned face, unsigned func, int ref, unsigned mask) { op(86, face, func, (unsigned) ref, mask); }
    void glStencilOpSeparate(unsigned face, unsigned sfail, unsigned dpfail, unsigned dppass) { op(87, face, sfail, dpfail, dppass); }
    void glBegin(unsigned mode) { op(88, mode); }
    void glEnd() { op(89); }
    void glVertex2f(float x, float y) { op(90, fb(x), fb(y)); }
    void glVertex3f(float x, float y, float z) { op(91, fb(x), fb(y), fb(z)); }
    void glVertex2d(double x, double y) { op(90, db(x), db(y)); }
    void glVertex3d(double x, double y, double z) { op(91, db(x), db(y), db(z)); }
    void glVertex2i(int x, int y) { op(90, fb((float) x), fb((float) y)); }
    void glVertex3i(int x, int y, int z) { op(91, fb((float) x), fb((float) y), fb((float) z)); }
    void glDeleteShader(unsigned shader) { op(94, shader); }
    void glDeleteProgram(unsigned prog) { op(95, prog); }
    void glDetachShader(unsigned prog, unsigned shader) { op(96, prog, shader); }
    const unsigned char *glGetString(unsigned name) {
        plog("glGetString %x\n", name);
        JNIEnv *env = jniEnv();
        static std::string buffer;
        if (!env || !g_bridge || !mCallString) return (const unsigned char *) "";
        jstring result = (jstring) env->CallStaticObjectMethod(g_bridge, mCallString, (jint) 200, (jlong) name, (jlong) 0);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return (const unsigned char *) "";
        }
        if (!result) return (const unsigned char *) "";
        const char *chars = env->GetStringUTFChars(result, nullptr);
        buffer = chars ? chars : "";
        if (chars) env->ReleaseStringUTFChars(result, chars);
        env->DeleteLocalRef(result);
        return (const unsigned char *) buffer.c_str();
    }

    void glGenFramebuffers(int n, unsigned *out) { for (int i = 0; i < n; i++) out[i] = (unsigned) op(101); }
    void glBindFramebuffer(unsigned target, unsigned framebuffer) { op(102, target, framebuffer); }
    void glDeleteFramebuffers(int n, const unsigned *ids) { for (int i = 0; i < n; i++) op(103, ids[i]); }
    void glFramebufferTexture2D(unsigned target, unsigned attachment, unsigned textarget, unsigned texture, int level) {
        op(104, target, attachment, textarget, texture, (unsigned) level);
    }
    unsigned glCheckFramebufferStatus(unsigned target) { return (unsigned) op(105, target); }
    void glGenRenderbuffers(int n, unsigned *out) { for (int i = 0; i < n; i++) out[i] = (unsigned) op(106); }
    void glBindRenderbuffer(unsigned target, unsigned renderbuffer) { op(107, target, renderbuffer); }
    void glRenderbufferStorage(unsigned target, unsigned format, int w, int h) {
        op(108, target, format, (unsigned) w, (unsigned) h);
    }
    void glFramebufferRenderbuffer(unsigned target, unsigned attachment, unsigned rbtarget, unsigned renderbuffer) {
        op(109, target, attachment, rbtarget, renderbuffer);
    }
    void glDeleteRenderbuffers(int n, const unsigned *ids) { for (int i = 0; i < n; i++) op(110, ids[i]); }

    struct Entry {
        const char *name;
        void *fn;
    };

#define E(n) { #n, (void *) &n }
    const Entry g_entries[] = {
        E(glEnable), E(glDisable), E(glIsEnabled), E(glBlendFunc), E(glBlendFuncSeparate), E(glDepthMask),
        E(glDepthFunc), E(glAlphaFunc), E(glCullFace), E(glPolygonOffset), E(glShadeModel), E(glViewport),
        E(glScissor), E(glLineWidth), E(glClear), E(glClearColor), E(glClearDepth), E(glClearDepthf),
        E(glClearStencil), E(glPushAttrib), E(glPopAttrib), E(glColor4f), E(glColor3f), E(glColor4ub),
        E(glColor3ub), E(glColor4d), E(glColor3d), E(glColor4b), E(glNormal3f), E(glTexCoord2f), E(glTexCoord2d),
        E(glMatrixMode), E(glLoadIdentity), E(glPushMatrix), E(glPopMatrix), E(glTranslatef), E(glTranslated),
        E(glScalef), E(glScaled), E(glRotatef), E(glRotated), E(glOrtho), E(glColorMask), E(glBlendEquation),
        E(glGetFloatv), E(glGetIntegerv), E(glGetString), E(glTexImage2D), E(glTexSubImage2D),
        E(glTexParameteri), E(glTexParameterf), E(glTexParameteriv), E(glActiveTexture), E(glBindTexture),
        E(glGenTextures), E(glDeleteTextures), E(glPixelStorei), E(glGenBuffers), E(glBindBuffer),
        E(glBufferData), E(glBufferSubData), E(glDeleteBuffers), E(glGenVertexArrays), E(glBindVertexArray),
        E(glDeleteVertexArrays), E(glVertexAttribPointer), E(glEnableVertexAttribArray),
        E(glDisableVertexAttribArray), E(glDrawArrays), E(glDrawElements), E(glCreateShader), E(glShaderSource),
        E(glCompileShader), E(glGetShaderiv), E(glGetShaderInfoLog), E(glCreateProgram), E(glAttachShader),
        E(glBindAttribLocation), E(glLinkProgram), E(glGetProgramiv), E(glGetProgramInfoLog), E(glUseProgram),
        E(glGetUniformLocation), E(glUniform1i), E(glUniform2f), E(glUniform1f), E(glUniform3f), E(glUniform4f),
        E(glUniform2fv), E(glUniform4fv), E(glGetUniformBlockIndex), E(glUniformBlockBinding), E(glBindBufferRange),
        E(glGetAttribLocation), E(glGenerateMipmap), E(glStencilFunc), E(glStencilOp), E(glStencilMask),
        E(glStencilFuncSeparate), E(glStencilOpSeparate), E(glBegin), E(glEnd), E(glVertex2f), E(glVertex3f),
        E(glVertex2d), E(glVertex3d), E(glVertex2i), E(glVertex3i), E(glDeleteShader), E(glDeleteProgram),
        E(glEnableClientState), E(glDisableClientState), E(glVertexPointer), E(glColorPointer), E(glTexCoordPointer), E(glNormalPointer),
        E(glDetachShader), E(glGetStringi), E(glGenFramebuffers), E(glBindFramebuffer), E(glDeleteFramebuffers),
        E(glFramebufferTexture2D), E(glCheckFramebufferStatus), E(glGenRenderbuffers), E(glBindRenderbuffer),
        E(glRenderbufferStorage), E(glFramebufferRenderbuffer), E(glDeleteRenderbuffers),
    };
#undef E

} // namespace

extern "C" __declspec(dllexport) void astatineGlAttach(JavaVM *vm, JNIEnv *env, jclass bridge) {
    if (!vm || !env || !bridge) return;
    g_vm = vm;
    jclass local = (jclass) env->NewGlobalRef(bridge);
    if (g_bridge) env->DeleteGlobalRef(g_bridge);
    g_bridge = local;
    mCall = env->GetStaticMethodID(g_bridge, "call", "(IJJJJJJJJ[B)J");
    mCallString = env->GetStaticMethodID(g_bridge, "callString", "(IJJ)Ljava/lang/String;");
    mTexImage = env->GetStaticMethodID(g_bridge, "texImage", "(IIIIIIIIIII[B)J");
    plog("attach vm=%p bridge=%p mCall=%p mString=%p mTex=%p\n", (void*)vm, (void*)bridge, (void*)mCall, (void*)mCallString, (void*)mTexImage);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

extern "C" __declspec(dllexport) void * __stdcall wglGetProcAddress(const char *name) {
    static int calls = 0;
    if (!name) return (void *) &retZero;
    if (calls < 60) { calls++; plog("wglGetProcAddress(%s)\n", name); }
    for (const Entry &entry : g_entries) {
        if (std::strcmp(entry.name, name) == 0) return entry.fn;
    }
    if (std::strcmp(name, "wglGetCurrentContext") == 0 || std::strcmp(name, "wglGetCurrentDC") == 0) {
        return (void *) &retZero;
    }
    return (void *) &retZero;
}

extern "C" __declspec(dllexport) int wglMakeCurrent(void *, void *) { return 1; }

// Some overlays call GetProcAddress(opengl32, "glClear") for GL 1.1 names; export the common ones directly.
extern "C" {
    __declspec(dllexport) void __stdcall glClear(unsigned m) { op(15, m); }
    __declspec(dllexport) void __stdcall glClearColor(float r, float g, float b, float a) { op(16, fb(r), fb(g), fb(b), fb(a)); }
    __declspec(dllexport) void __stdcall glEnable(unsigned c) { op(1, c); }
    __declspec(dllexport) void __stdcall glDisable(unsigned c) { op(2, c); }
    __declspec(dllexport) void __stdcall glViewport(int x, int y, int w, int h) { op(12, (unsigned) x, (unsigned) y, (unsigned) w, (unsigned) h); }
}
