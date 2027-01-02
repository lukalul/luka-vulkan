#include "overlay/gl_layer.h"

#ifdef _WIN32

#include <windows.h>

#include <cstring>
#include <new>

extern "C" void *astatineRealWglGetProcAddress();

// opengl32 is loaded by hand so nothing links against it at load time.
namespace {
    using at::u8;
    using at::u32;
    using at::u64;

    typedef unsigned int GLenum;
    typedef unsigned int GLuint;
    typedef int GLint;
    typedef int GLsizei;
    typedef unsigned char GLboolean;
    typedef unsigned char GLubyte;
    typedef float GLfloat;
    typedef double GLdouble;
    typedef unsigned int GLbitfield;
    typedef char GLchar;
    typedef ptrdiff_t GLintptr;
    typedef ptrdiff_t GLsizeiptr;
    typedef unsigned long long GLuint64;
    typedef void *GLsync;

    constexpr GLenum GL_FALSE = 0;
    constexpr GLenum GL_TRUE = 1;
    constexpr GLenum GL_NO_ERROR = 0;
    constexpr GLenum GL_ZERO = 0;
    constexpr GLenum GL_ONE = 1;
    constexpr GLenum GL_TRIANGLES = 0x0004;
    constexpr GLenum GL_UNSIGNED_BYTE = 0x1401;
    constexpr GLenum GL_RGBA = 0x1908;
    constexpr GLenum GL_RGBA8 = 0x8058;
    constexpr GLenum GL_TEXTURE_1D = 0x0DE0;
    constexpr GLenum GL_TEXTURE_2D = 0x0DE1;
    constexpr GLenum GL_TEXTURE_3D = 0x806F;
    constexpr GLenum GL_TEXTURE_CUBE_MAP = 0x8513;
    constexpr GLenum GL_TEXTURE0 = 0x84C0;
    constexpr GLenum GL_TEXTURE1 = 0x84C1;
    constexpr GLenum GL_TEXTURE_MIN_FILTER = 0x2801;
    constexpr GLenum GL_TEXTURE_MAG_FILTER = 0x2800;
    constexpr GLenum GL_TEXTURE_WRAP_S = 0x2802;
    constexpr GLenum GL_TEXTURE_WRAP_T = 0x2803;
    constexpr GLenum GL_TEXTURE_BASE_LEVEL = 0x813C;
    constexpr GLenum GL_TEXTURE_MAX_LEVEL = 0x813D;
    constexpr GLenum GL_NEAREST = 0x2600;
    constexpr GLenum GL_CLAMP_TO_EDGE = 0x812F;
    constexpr GLenum GL_FRAMEBUFFER = 0x8D40;
    constexpr GLenum GL_RENDERBUFFER = 0x8D41;
    constexpr GLenum GL_COLOR_ATTACHMENT0 = 0x8CE0;
    constexpr GLenum GL_COLOR_ATTACHMENT1 = 0x8CE1;
    constexpr GLenum GL_DEPTH_STENCIL_ATTACHMENT = 0x821A;
    constexpr GLenum GL_DEPTH24_STENCIL8 = 0x88F0;
    constexpr GLenum GL_FRAMEBUFFER_COMPLETE = 0x8CD5;
    constexpr GLenum GL_DEPTH_STENCIL = 0x84F9;
    constexpr GLenum GL_COLOR = 0x1800;
    constexpr GLenum GL_VERTEX_SHADER = 0x8B31;
    constexpr GLenum GL_FRAGMENT_SHADER = 0x8B30;
    constexpr GLenum GL_COMPILE_STATUS = 0x8B81;
    constexpr GLenum GL_LINK_STATUS = 0x8B82;
    constexpr GLenum GL_ARRAY_BUFFER = 0x8892;
    constexpr GLenum GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    constexpr GLenum GL_PIXEL_PACK_BUFFER = 0x88EB;
    constexpr GLenum GL_PIXEL_UNPACK_BUFFER = 0x88EC;
    constexpr GLenum GL_STREAM_READ = 0x88E1;
    constexpr GLenum GL_READ_ONLY = 0x88B8;
    constexpr GLenum GL_SYNC_GPU_COMMANDS_COMPLETE = 0x9117;
    constexpr GLenum GL_SIGNALED = 0x9119;
    constexpr GLenum GL_ALREADY_SIGNALED = 0x911A;
    constexpr GLenum GL_CONDITION_SATISFIED = 0x911C;
    constexpr GLenum GL_WAIT_FAILED = 0x911D;
    constexpr GLenum GL_TIMEOUT_EXPIRED = 0x9112;
    constexpr GLenum GL_SCISSOR_TEST = 0x0C11;
    constexpr GLenum GL_DEPTH_TEST = 0x0B71;
    constexpr GLenum GL_STENCIL_TEST = 0x0B90;
    constexpr GLenum GL_CULL_FACE = 0x0B44;
    constexpr GLenum GL_ALPHA_TEST = 0x0BC0;
    constexpr GLenum GL_BLEND = 0x0BE2;
    constexpr GLenum GL_LOGIC_OP = 0x0BF1;
    constexpr GLenum GL_COLOR_LOGIC_OP = 0x0BF2;
    constexpr GLenum GL_DITHER = 0x0BD0;
    constexpr GLenum GL_LIGHTING = 0x0B50;
    constexpr GLenum GL_FOG = 0x0B60;
    constexpr GLenum GL_TEXTURE_GEN_S = 0x0C60;
    constexpr GLenum GL_TEXTURE_GEN_T = 0x0C61;
    constexpr GLenum GL_TEXTURE_GEN_R = 0x0C62;
    constexpr GLenum GL_TEXTURE_GEN_Q = 0x0C63;
    constexpr GLenum GL_CLIP_PLANE0 = 0x3000;
    constexpr GLenum GL_COLOR_MATERIAL = 0x0B57;
    constexpr GLenum GL_NORMALIZE = 0x0BA1;
    constexpr GLenum GL_AUTO_NORMAL = 0x0D80;
    constexpr GLenum GL_POLYGON_OFFSET_FILL = 0x8037;
    constexpr GLenum GL_POLYGON_STIPPLE = 0x0B42;
    constexpr GLenum GL_LINE_STIPPLE = 0x0B24;
    constexpr GLenum GL_POINT_SPRITE = 0x8861;
    constexpr GLenum GL_COLOR_SUM = 0x8458;
    constexpr GLenum GL_RASTERIZER_DISCARD = 0x8C89;
    constexpr GLenum GL_PRIMITIVE_RESTART = 0x8F9D;
    constexpr GLenum GL_FRAMEBUFFER_SRGB = 0x8DB9;
    constexpr GLenum GL_SAMPLE_ALPHA_TO_COVERAGE = 0x809E;
    constexpr GLenum GL_SAMPLE_ALPHA_TO_ONE = 0x809F;
    constexpr GLenum GL_SAMPLE_COVERAGE = 0x80A0;
    constexpr GLenum GL_MULTISAMPLE = 0x809D;
    constexpr GLenum GL_DEPTH_CLAMP = 0x864F;
    constexpr GLenum GL_PROGRAM_POINT_SIZE = 0x8642;
    constexpr GLenum GL_DEPTH_BOUNDS_TEST_EXT = 0x8890;
    constexpr GLenum GL_SAMPLE_MASK = 0x8E51;
    constexpr GLenum GL_VERTEX_ARRAY = 0x8074;
    constexpr GLenum GL_NORMAL_ARRAY = 0x8075;
    constexpr GLenum GL_COLOR_ARRAY = 0x8076;
    constexpr GLenum GL_INDEX_ARRAY = 0x8077;
    constexpr GLenum GL_TEXTURE_COORD_ARRAY = 0x8078;
    constexpr GLenum GL_EDGE_FLAG_ARRAY = 0x8079;
    constexpr GLenum GL_FOG_COORD_ARRAY = 0x8457;
    constexpr GLenum GL_SECONDARY_COLOR_ARRAY = 0x845E;
    constexpr GLenum GL_MAX_VERTEX_ATTRIBS = 0x8869;
    constexpr GLenum GL_LESS = 0x0201;
    constexpr GLenum GL_ALWAYS = 0x0207;
    constexpr GLenum GL_KEEP = 0x1E00;
    constexpr GLenum GL_FRONT = 0x0404;
    constexpr GLenum GL_LINEAR = 0x2601;
    constexpr GLenum GL_READ_FRAMEBUFFER = 0x8CA8;
    constexpr GLenum GL_BACK = 0x0405;
    constexpr GLenum GL_FRONT_AND_BACK = 0x0408;
    constexpr GLenum GL_CCW = 0x0901;
    constexpr GLenum GL_FILL = 0x1B02;
    constexpr GLenum GL_COPY = 0x1B00;
    constexpr GLenum GL_FUNC_ADD = 0x8006;
    constexpr GLenum GL_MODELVIEW = 0x1700;
    constexpr GLenum GL_PROJECTION = 0x1701;
    constexpr GLenum GL_TEXTURE = 0x1702;
    constexpr GLenum GL_COLOR_BUFFER_BIT = 0x00004000;
    constexpr GLenum GL_DEPTH_BUFFER_BIT = 0x00000100;
    constexpr GLenum GL_STENCIL_BUFFER_BIT = 0x00000400;
    constexpr GLenum GL_PACK_ALIGNMENT = 0x0D05;
    constexpr GLenum GL_UNPACK_ALIGNMENT = 0x0CF5;
    constexpr GLenum GL_PACK_ROW_LENGTH = 0x0D02;
    constexpr GLenum GL_UNPACK_ROW_LENGTH = 0x0CF2;
    constexpr GLenum GL_PACK_SKIP_ROWS = 0x0D03;
    constexpr GLenum GL_PACK_SKIP_PIXELS = 0x0D04;
    constexpr GLenum GL_UNPACK_SKIP_ROWS = 0x0CF3;
    constexpr GLenum GL_UNPACK_SKIP_PIXELS = 0x0CF4;
    constexpr GLenum GL_PACK_SWAP_BYTES = 0x0D00;
    constexpr GLenum GL_UNPACK_SWAP_BYTES = 0x0CF0;
    constexpr GLenum GL_PACK_LSB_FIRST = 0x0D01;
    constexpr GLenum GL_UNPACK_LSB_FIRST = 0x0CF1;
    constexpr GLenum GL_PACK_IMAGE_HEIGHT = 0x806C;
    constexpr GLenum GL_UNPACK_IMAGE_HEIGHT = 0x806E;
    constexpr GLenum GL_PACK_SKIP_IMAGES = 0x806B;
    constexpr GLenum GL_UNPACK_SKIP_IMAGES = 0x806D;
    constexpr GLenum GL_EXTENSIONS = 0x1F03;
    constexpr GLenum GL_RENDERER = 0x1F01;
    constexpr GLenum GL_DEVICE_LUID_EXT = 0x9599;
    constexpr GLenum GL_DEDICATED_MEMORY_OBJECT_EXT = 0x9581;
    constexpr GLenum GL_HANDLE_TYPE_OPAQUE_WIN32_EXT = 0x9587;
    constexpr GLenum GL_LAYOUT_SHADER_READ_ONLY_EXT = 0x9593;
    constexpr GLenum GL_OPTIMAL_TILING_EXT = 0x9584;
    constexpr GLenum GL_TEXTURE_TILING_EXT = 0x9580;

    struct Gl {
        HMODULE module = nullptr;
        HGLRC (WINAPI *wglCreateContext)(HDC) = nullptr;
        BOOL (WINAPI *wglMakeCurrent)(HDC, HGLRC) = nullptr;
        BOOL (WINAPI *wglDeleteContext)(HGLRC) = nullptr;
        PROC (WINAPI *wglGetProcAddress)(LPCSTR) = nullptr;
        BOOL (WINAPI *wglSwapBuffers)(HDC) = nullptr;
        HGLRC (WINAPI *wglGetCurrentContext)(void) = nullptr;

        const GLubyte *(APIENTRY *glGetString)(GLenum) = nullptr;
        void (APIENTRY *glGetIntegerv)(GLenum, GLint *) = nullptr;
        GLenum (APIENTRY *glGetError)(void) = nullptr;
        void (APIENTRY *glClear)(GLbitfield) = nullptr;
        void (APIENTRY *glClearColor)(GLfloat, GLfloat, GLfloat, GLfloat) = nullptr;
        void (APIENTRY *glClearDepth)(GLdouble) = nullptr;
        void (APIENTRY *glClearStencil)(GLint) = nullptr;
        void (APIENTRY *glViewport)(GLint, GLint, GLsizei, GLsizei) = nullptr;
        void (APIENTRY *glScissor)(GLint, GLint, GLsizei, GLsizei) = nullptr;
        void (APIENTRY *glColorMask)(GLboolean, GLboolean, GLboolean, GLboolean) = nullptr;
        void (APIENTRY *glDepthMask)(GLboolean) = nullptr;
        void (APIENTRY *glStencilMask)(GLuint) = nullptr;
        void (APIENTRY *glEnable)(GLenum) = nullptr;
        void (APIENTRY *glDisable)(GLenum) = nullptr;
        void (APIENTRY *glEnableClientState)(GLenum) = nullptr;
        void (APIENTRY *glDisableClientState)(GLenum) = nullptr;
        void (APIENTRY *glBlendFunc)(GLenum, GLenum) = nullptr;
        void (APIENTRY *glDepthFunc)(GLenum) = nullptr;
        void (APIENTRY *glCullFace)(GLenum) = nullptr;
        void (APIENTRY *glFrontFace)(GLenum) = nullptr;
        void (APIENTRY *glStencilFunc)(GLenum, GLint, GLuint) = nullptr;
        void (APIENTRY *glStencilOp)(GLenum, GLenum, GLenum) = nullptr;
        void (APIENTRY *glAlphaFunc)(GLenum, GLfloat) = nullptr;
        void (APIENTRY *glLogicOp)(GLenum) = nullptr;
        void (APIENTRY *glPolygonMode)(GLenum, GLenum) = nullptr;
        void (APIENTRY *glPixelStorei)(GLenum, GLint) = nullptr;
        void (APIENTRY *glMatrixMode)(GLenum) = nullptr;
        void (APIENTRY *glLoadIdentity)(void) = nullptr;
        void (APIENTRY *glDepthRange)(GLdouble, GLdouble) = nullptr;
        void (APIENTRY *glDrawArrays)(GLenum, GLint, GLsizei) = nullptr;
        void (APIENTRY *glDrawBuffer)(GLenum) = nullptr;
        void (APIENTRY *glUniform3f)(GLint, GLfloat, GLfloat, GLfloat) = nullptr;
        void (APIENTRY *glBlitFramebuffer)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum) = nullptr;
        void (APIENTRY *glCopyTexSubImage2D)(GLenum, GLint, GLint, GLint, GLint, GLint, GLsizei, GLsizei) = nullptr;
        HDC (WINAPI *wglGetCurrentDC)() = nullptr;
        BOOL (WINAPI *wglSwapIntervalEXT)(int) = nullptr;
        void (APIENTRY *glReadPixels)(GLint, GLint, GLsizei, GLsizei, GLenum, GLenum, void *) = nullptr;
        void (APIENTRY *glReadBuffer)(GLenum) = nullptr;
        void (APIENTRY *glGenTextures)(GLsizei, GLuint *) = nullptr;
        void (APIENTRY *glDeleteTextures)(GLsizei, const GLuint *) = nullptr;
        void (APIENTRY *glBindTexture)(GLenum, GLuint) = nullptr;
        void (APIENTRY *glTexImage2D)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *) = nullptr;
        void (APIENTRY *glTexParameteri)(GLenum, GLenum, GLint) = nullptr;
        void (APIENTRY *glFlush)(void) = nullptr;

        void (APIENTRY *glActiveTexture)(GLenum) = nullptr;
        void (APIENTRY *glDrawBuffers)(GLsizei, const GLenum *) = nullptr;
        void (APIENTRY *glGenFramebuffers)(GLsizei, GLuint *) = nullptr;
        void (APIENTRY *glDeleteFramebuffers)(GLsizei, const GLuint *) = nullptr;
        void (APIENTRY *glBindFramebuffer)(GLenum, GLuint) = nullptr;
        void (APIENTRY *glFramebufferTexture2D)(GLenum, GLenum, GLenum, GLuint, GLint) = nullptr;
        GLenum (APIENTRY *glCheckFramebufferStatus)(GLenum) = nullptr;
        void (APIENTRY *glGenRenderbuffers)(GLsizei, GLuint *) = nullptr;
        void (APIENTRY *glDeleteRenderbuffers)(GLsizei, const GLuint *) = nullptr;
        void (APIENTRY *glBindRenderbuffer)(GLenum, GLuint) = nullptr;
        void (APIENTRY *glRenderbufferStorage)(GLenum, GLenum, GLsizei, GLsizei) = nullptr;
        void (APIENTRY *glFramebufferRenderbuffer)(GLenum, GLenum, GLenum, GLuint) = nullptr;
        GLuint (APIENTRY *glCreateShader)(GLenum) = nullptr;
        void (APIENTRY *glShaderSource)(GLuint, GLsizei, const GLchar *const *, const GLint *) = nullptr;
        void (APIENTRY *glCompileShader)(GLuint) = nullptr;
        void (APIENTRY *glGetShaderiv)(GLuint, GLenum, GLint *) = nullptr;
        GLuint (APIENTRY *glCreateProgram)(void) = nullptr;
        void (APIENTRY *glAttachShader)(GLuint, GLuint) = nullptr;
        void (APIENTRY *glBindFragDataLocation)(GLuint, GLuint, const GLchar *) = nullptr;
        void (APIENTRY *glLinkProgram)(GLuint) = nullptr;
        void (APIENTRY *glGetProgramiv)(GLuint, GLenum, GLint *) = nullptr;
        void (APIENTRY *glUseProgram)(GLuint) = nullptr;
        GLint (APIENTRY *glGetUniformLocation)(GLuint, const GLchar *) = nullptr;
        void (APIENTRY *glUniform1i)(GLint, GLint) = nullptr;
        void (APIENTRY *glDeleteShader)(GLuint) = nullptr;
        void (APIENTRY *glDeleteProgram)(GLuint) = nullptr;
        void (APIENTRY *glGenBuffers)(GLsizei, GLuint *) = nullptr;
        void (APIENTRY *glDeleteBuffers)(GLsizei, const GLuint *) = nullptr;
        void (APIENTRY *glBindBuffer)(GLenum, GLuint) = nullptr;
        void (APIENTRY *glBufferData)(GLenum, GLsizeiptr, const void *, GLenum) = nullptr;
        void *(APIENTRY *glMapBuffer)(GLenum, GLenum) = nullptr;
        GLboolean (APIENTRY *glUnmapBuffer)(GLenum) = nullptr;
        GLsync (APIENTRY *glFenceSync)(GLenum, GLbitfield) = nullptr;
        void (APIENTRY *glDeleteSync)(GLsync) = nullptr;
        GLenum (APIENTRY *glClientWaitSync)(GLsync, GLbitfield, GLuint64) = nullptr;
        void (APIENTRY *glClearBufferfv)(GLenum, GLint, const GLfloat *) = nullptr;
        void (APIENTRY *glClearBufferfi)(GLenum, GLint, GLfloat, GLint) = nullptr;
        void (APIENTRY *glBindVertexArray)(GLuint) = nullptr;
        void (APIENTRY *glDisableVertexAttribArray)(GLuint) = nullptr;
        void (APIENTRY *glBindSampler)(GLuint, GLuint) = nullptr;
        void (APIENTRY *glBlendEquation)(GLenum) = nullptr;

        void (APIENTRY *glCreateMemoryObjectsEXT)(GLsizei, GLuint *) = nullptr;
        void (APIENTRY *glDeleteMemoryObjectsEXT)(GLsizei, const GLuint *) = nullptr;
        void (APIENTRY *glMemoryObjectParameterivEXT)(GLuint, GLenum, const GLint *) = nullptr;
        void (APIENTRY *glImportMemoryWin32HandleEXT)(GLuint, GLuint64, GLenum, void *) = nullptr;
        void (APIENTRY *glGenSemaphoresEXT)(GLsizei, GLuint *) = nullptr;
        void (APIENTRY *glDeleteSemaphoresEXT)(GLsizei, const GLuint *) = nullptr;
        void (APIENTRY *glImportSemaphoreWin32HandleEXT)(GLuint, GLenum, void *) = nullptr;
        void (APIENTRY *glSignalSemaphoreEXT)(GLuint, GLuint, const GLuint *, GLuint, const GLuint *, const GLenum *) = nullptr;
        void (APIENTRY *glGetUnsignedBytevEXT)(GLenum, GLubyte *) = nullptr;
        void (APIENTRY *glTextureStorageMem2DEXT)(GLuint, GLsizei, GLenum, GLsizei, GLsizei, GLuint, GLuint64) = nullptr;
        void (APIENTRY *glTexStorageMem2DEXT)(GLenum, GLsizei, GLenum, GLsizei, GLsizei, GLuint, GLuint64) = nullptr;
    };

    template<typename T>
    void loadProc(HMODULE module, PROC (WINAPI *wglGetProc)(LPCSTR), const char *name, T &out) {
        FARPROC p = GetProcAddress(module, name);
        if (!p && wglGetProc) {
            p = reinterpret_cast<FARPROC>(wglGetProc(name));
            // some drivers return small sentinel values for missing functions
            if (p == reinterpret_cast<FARPROC>(1) || p == reinterpret_cast<FARPROC>(2) ||
                p == reinterpret_cast<FARPROC>(3) || p == reinterpret_cast<FARPROC>(-1)) {
                p = nullptr;
            }
        }
        out = reinterpret_cast<T>(p);
    }

    bool loadCore(Gl &gl) {
        // Load the real system opengl32 by full path: the compat host may have loaded a proxy under the same name.
        wchar_t systemDir[MAX_PATH];
        UINT len = GetSystemDirectoryW(systemDir, MAX_PATH);
        if (!len || len + 13 >= MAX_PATH) return false;
        std::memcpy(systemDir + len, L"\\opengl32.dll", 14 * sizeof(wchar_t));
        gl.module = LoadLibraryW(systemDir);
        if (!gl.module) return false;
        loadProc(gl.module, nullptr, "wglCreateContext", gl.wglCreateContext);
        loadProc(gl.module, nullptr, "wglMakeCurrent", gl.wglMakeCurrent);
        loadProc(gl.module, nullptr, "wglDeleteContext", gl.wglDeleteContext);
        // The compat host may have redirected the system module's wglGetProcAddress export to its proxy; use the
        // saved original when it did, otherwise resolve the export directly.
        void *realWgl = astatineRealWglGetProcAddress();
        if (!realWgl) realWgl = reinterpret_cast<void *>(GetProcAddress(gl.module, "wglGetProcAddress"));
        gl.wglGetProcAddress = reinterpret_cast<PROC (WINAPI *)(LPCSTR)>(realWgl);
        loadProc(gl.module, nullptr, "wglSwapBuffers", gl.wglSwapBuffers);
        loadProc(gl.module, nullptr, "wglGetCurrentContext", gl.wglGetCurrentContext);
        if (!gl.wglCreateContext || !gl.wglMakeCurrent || !gl.wglDeleteContext ||
            !gl.wglGetProcAddress || !gl.wglSwapBuffers || !gl.wglGetCurrentContext) {
            return false;
        }
        PROC (WINAPI *gp)(LPCSTR) = gl.wglGetProcAddress;
        loadProc(gl.module, gp, "glGetString", gl.glGetString);
        loadProc(gl.module, gp, "glGetIntegerv", gl.glGetIntegerv);
        loadProc(gl.module, gp, "glGetError", gl.glGetError);
        loadProc(gl.module, gp, "glClear", gl.glClear);
        loadProc(gl.module, gp, "glClearColor", gl.glClearColor);
        loadProc(gl.module, gp, "glClearDepth", gl.glClearDepth);
        loadProc(gl.module, gp, "glClearStencil", gl.glClearStencil);
        loadProc(gl.module, gp, "glViewport", gl.glViewport);
        loadProc(gl.module, gp, "glScissor", gl.glScissor);
        loadProc(gl.module, gp, "glColorMask", gl.glColorMask);
        loadProc(gl.module, gp, "glDepthMask", gl.glDepthMask);
        loadProc(gl.module, gp, "glStencilMask", gl.glStencilMask);
        loadProc(gl.module, gp, "glEnable", gl.glEnable);
        loadProc(gl.module, gp, "glDisable", gl.glDisable);
        loadProc(gl.module, gp, "glEnableClientState", gl.glEnableClientState);
        loadProc(gl.module, gp, "glDisableClientState", gl.glDisableClientState);
        loadProc(gl.module, gp, "glBlendFunc", gl.glBlendFunc);
        loadProc(gl.module, gp, "glDepthFunc", gl.glDepthFunc);
        loadProc(gl.module, gp, "glCullFace", gl.glCullFace);
        loadProc(gl.module, gp, "glFrontFace", gl.glFrontFace);
        loadProc(gl.module, gp, "glStencilFunc", gl.glStencilFunc);
        loadProc(gl.module, gp, "glStencilOp", gl.glStencilOp);
        loadProc(gl.module, gp, "glAlphaFunc", gl.glAlphaFunc);
        loadProc(gl.module, gp, "glLogicOp", gl.glLogicOp);
        loadProc(gl.module, gp, "glPolygonMode", gl.glPolygonMode);
        loadProc(gl.module, gp, "glPixelStorei", gl.glPixelStorei);
        loadProc(gl.module, gp, "glMatrixMode", gl.glMatrixMode);
        loadProc(gl.module, gp, "glLoadIdentity", gl.glLoadIdentity);
        loadProc(gl.module, gp, "glDepthRange", gl.glDepthRange);
        loadProc(gl.module, gp, "glDrawArrays", gl.glDrawArrays);
        loadProc(gl.module, gp, "glDrawBuffer", gl.glDrawBuffer);
        loadProc(gl.module, gp, "glCopyTexSubImage2D", gl.glCopyTexSubImage2D);
        loadProc(gl.module, nullptr, "wglGetCurrentDC", gl.wglGetCurrentDC);
        loadProc(gl.module, gp, "glReadPixels", gl.glReadPixels);
        loadProc(gl.module, gp, "glReadBuffer", gl.glReadBuffer);
        loadProc(gl.module, gp, "glGenTextures", gl.glGenTextures);
        loadProc(gl.module, gp, "glDeleteTextures", gl.glDeleteTextures);
        loadProc(gl.module, gp, "glBindTexture", gl.glBindTexture);
        loadProc(gl.module, gp, "glTexImage2D", gl.glTexImage2D);
        loadProc(gl.module, gp, "glTexParameteri", gl.glTexParameteri);
        loadProc(gl.module, gp, "glFlush", gl.glFlush);
        return gl.glGetString && gl.glGetIntegerv && gl.glGetError && gl.glClear &&
            gl.glClearColor && gl.glClearDepth && gl.glClearStencil && gl.glViewport &&
            gl.glScissor && gl.glColorMask && gl.glDepthMask && gl.glStencilMask &&
            gl.glEnable && gl.glDisable && gl.glEnableClientState && gl.glDisableClientState &&
            gl.glBlendFunc && gl.glDepthFunc && gl.glCullFace && gl.glFrontFace &&
            gl.glStencilFunc && gl.glStencilOp && gl.glAlphaFunc && gl.glLogicOp &&
            gl.glPolygonMode && gl.glPixelStorei && gl.glMatrixMode && gl.glLoadIdentity &&
            gl.glDepthRange && gl.glDrawArrays && gl.glReadPixels && gl.glReadBuffer &&
            gl.glGenTextures && gl.glDeleteTextures && gl.glBindTexture && gl.glTexImage2D &&
            gl.glTexParameteri && gl.glFlush;
    }

    void loadExtensions(Gl &gl) {
        PROC (WINAPI *gp)(LPCSTR) = gl.wglGetProcAddress;
        loadProc(gl.module, gp, "glActiveTexture", gl.glActiveTexture);
        loadProc(gl.module, gp, "glDrawBuffers", gl.glDrawBuffers);
        loadProc(gl.module, gp, "glGenFramebuffers", gl.glGenFramebuffers);
        loadProc(gl.module, gp, "glDeleteFramebuffers", gl.glDeleteFramebuffers);
        loadProc(gl.module, gp, "glBindFramebuffer", gl.glBindFramebuffer);
        loadProc(gl.module, gp, "glFramebufferTexture2D", gl.glFramebufferTexture2D);
        loadProc(gl.module, gp, "glCheckFramebufferStatus", gl.glCheckFramebufferStatus);
        loadProc(gl.module, gp, "glGenRenderbuffers", gl.glGenRenderbuffers);
        loadProc(gl.module, gp, "glDeleteRenderbuffers", gl.glDeleteRenderbuffers);
        loadProc(gl.module, gp, "glBindRenderbuffer", gl.glBindRenderbuffer);
        loadProc(gl.module, gp, "glRenderbufferStorage", gl.glRenderbufferStorage);
        loadProc(gl.module, gp, "glFramebufferRenderbuffer", gl.glFramebufferRenderbuffer);
        loadProc(gl.module, gp, "glCreateShader", gl.glCreateShader);
        loadProc(gl.module, gp, "glShaderSource", gl.glShaderSource);
        loadProc(gl.module, gp, "glCompileShader", gl.glCompileShader);
        loadProc(gl.module, gp, "glGetShaderiv", gl.glGetShaderiv);
        loadProc(gl.module, gp, "glCreateProgram", gl.glCreateProgram);
        loadProc(gl.module, gp, "glAttachShader", gl.glAttachShader);
        loadProc(gl.module, gp, "glBindFragDataLocation", gl.glBindFragDataLocation);
        loadProc(gl.module, gp, "glLinkProgram", gl.glLinkProgram);
        loadProc(gl.module, gp, "glGetProgramiv", gl.glGetProgramiv);
        loadProc(gl.module, gp, "glUseProgram", gl.glUseProgram);
        loadProc(gl.module, gp, "glGetUniformLocation", gl.glGetUniformLocation);
        loadProc(gl.module, gp, "glUniform3f", gl.glUniform3f);
        loadProc(gl.module, gp, "glBlitFramebuffer", gl.glBlitFramebuffer);
        loadProc(gl.module, gp, "wglSwapIntervalEXT", gl.wglSwapIntervalEXT);
        loadProc(gl.module, gp, "glUniform1i", gl.glUniform1i);
        loadProc(gl.module, gp, "glDeleteShader", gl.glDeleteShader);
        loadProc(gl.module, gp, "glDeleteProgram", gl.glDeleteProgram);
        loadProc(gl.module, gp, "glGenBuffers", gl.glGenBuffers);
        loadProc(gl.module, gp, "glDeleteBuffers", gl.glDeleteBuffers);
        loadProc(gl.module, gp, "glBindBuffer", gl.glBindBuffer);
        loadProc(gl.module, gp, "glBufferData", gl.glBufferData);
        loadProc(gl.module, gp, "glMapBuffer", gl.glMapBuffer);
        loadProc(gl.module, gp, "glUnmapBuffer", gl.glUnmapBuffer);
        loadProc(gl.module, gp, "glFenceSync", gl.glFenceSync);
        loadProc(gl.module, gp, "glDeleteSync", gl.glDeleteSync);
        loadProc(gl.module, gp, "glClientWaitSync", gl.glClientWaitSync);
        loadProc(gl.module, gp, "glClearBufferfv", gl.glClearBufferfv);
        loadProc(gl.module, gp, "glClearBufferfi", gl.glClearBufferfi);
        loadProc(gl.module, gp, "glBindVertexArray", gl.glBindVertexArray);
        loadProc(gl.module, gp, "glDisableVertexAttribArray", gl.glDisableVertexAttribArray);
        loadProc(gl.module, gp, "glBindSampler", gl.glBindSampler);
        loadProc(gl.module, gp, "glBlendEquation", gl.glBlendEquation);
        loadProc(gl.module, gp, "glCreateMemoryObjectsEXT", gl.glCreateMemoryObjectsEXT);
        loadProc(gl.module, gp, "glDeleteMemoryObjectsEXT", gl.glDeleteMemoryObjectsEXT);
        loadProc(gl.module, gp, "glMemoryObjectParameterivEXT", gl.glMemoryObjectParameterivEXT);
        loadProc(gl.module, gp, "glImportMemoryWin32HandleEXT", gl.glImportMemoryWin32HandleEXT);
        loadProc(gl.module, gp, "glGenSemaphoresEXT", gl.glGenSemaphoresEXT);
        loadProc(gl.module, gp, "glDeleteSemaphoresEXT", gl.glDeleteSemaphoresEXT);
        loadProc(gl.module, gp, "glImportSemaphoreWin32HandleEXT", gl.glImportSemaphoreWin32HandleEXT);
        loadProc(gl.module, gp, "glSignalSemaphoreEXT", gl.glSignalSemaphoreEXT);
        loadProc(gl.module, gp, "glGetUnsignedBytevEXT", gl.glGetUnsignedBytevEXT);
        loadProc(gl.module, gp, "glTextureStorageMem2DEXT", gl.glTextureStorageMem2DEXT);
        loadProc(gl.module, gp, "glTexStorageMem2DEXT", gl.glTexStorageMem2DEXT);
    }

    // The program takes the window it draws on for the game's and listens there for keys and the mouse. So the game window's
    // input goes to our hidden window first; what the program keeps for itself (its menu is open) does not reach the game.
    HWND inputGame = nullptr, inputHelper = nullptr;
    WNDPROC inputGameProc = nullptr;
    bool inputPassed = false;
    bool inputForwarding = false;

    LRESULT CALLBACK helperProc(HWND window, UINT message, WPARAM w, LPARAM l) {
        if (inputForwarding) {
            inputPassed = true;
            return 0;
        }
        return DefWindowProcW(window, message, w, l);
    }

    LRESULT CALLBACK gameProc(HWND window, UINT message, WPARAM w, LPARAM l) {
        const bool input = (message >= WM_KEYFIRST && message <= WM_KEYLAST) || (message >= WM_MOUSEFIRST && message <= WM_MOUSELAST);
        if (input && inputHelper && !inputForwarding && window == inputGame) {
            inputForwarding = true;
            inputPassed = false;
            const LRESULT answer = SendMessageW(inputHelper, message, w, l);
            inputForwarding = false;
            if (!inputPassed) return answer;
        }
        return inputGameProc ? CallWindowProcW(inputGameProc, window, message, w, l) : DefWindowProcW(window, message, w, l);
    }

    class Impl final : public at::overlay::GlLayer {
    public:
        Gl gl;
        HWND hwnd = nullptr;
        HDC hdc = nullptr;
        HGLRC ctx = nullptr;
        HWND gameWindow = nullptr;
        bool classRegistered = false;
        std::string gpu;
        bool shareSupported = false;
        u8 luid[8] = {};

        GLuint blackTex = 0, whiteTex = 0, gameTex = 0;
        GLuint resolveProg = 0;
        GLint locBlack = -1, locWhite = -1, locGame = -1, locArea = -1;
        u32 width = 0, height = 0;
        bool built = false;
        bool sharing = false;

        struct Slot {
            GLuint tex = 0;
            GLuint fbo = 0;
            GLuint mem = 0;
            GLuint sem = 0;
        };
        std::vector<Slot> slots;
        std::vector<Slot> games;
        GLuint edgeBuf = 0;
        GLsync edgeFence = nullptr;
        bool covers = false;

        GLuint resolveTex = 0, resolveFbo = 0;
        GLuint packBuf[3] = {0, 0, 0};
        GLsync fences[3] = {nullptr, nullptr, nullptr};
        u64 seq[3] = {0, 0, 0};
        u64 seqCounter = 0;
        int ring = 0;
        std::vector<u8> result;

        ~Impl() override { destroy(); }

        void quiet() {
            unwatchInput();
            std::string why;
            if (ensureCurrent(why)) dropBuilt();
        }

        void watchInput() {
            inputHelper = hwnd;
            if (inputGame == gameWindow && inputGameProc) return; // still in the chain from before
            inputGame = gameWindow;
            inputGameProc = reinterpret_cast<WNDPROC>(SetWindowLongPtrW(gameWindow, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(gameProc)));
        }

        void unwatchInput() {
            inputHelper = nullptr;
            if (!inputGame || !inputGameProc) return;
            // someone hooked in after us: stay in the chain and only pass messages on
            if (GetWindowLongPtrW(inputGame, GWLP_WNDPROC) != reinterpret_cast<LONG_PTR>(gameProc)) return;
            SetWindowLongPtrW(inputGame, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(inputGameProc));
            inputGame = nullptr;
            inputGameProc = nullptr;
        }

        const char *gpuName() const override { return gpu.c_str(); }

        bool canShare(const u8 (&l)[8]) const override {
            if (!shareSupported) return false;
            return std::memcmp(luid, l, 8) == 0;
        }

        void drainErrors() {
            // a lost context can answer with an error for ever
            for (int i = 0; i < 32 && gl.glGetError() != GL_NO_ERROR; i++) {}
        }

        bool ensureCurrent(std::string &why) {
            if (!ctx) {
                why = "no OpenGL context";
                return false;
            }
            if (gl.wglGetCurrentContext() == ctx && gl.wglGetCurrentDC() == hdc) return true;
            if (!gl.wglMakeCurrent(hdc, ctx)) {
                why = "cannot make the OpenGL context current";
                return false;
            }
            return true;
        }

        void resetState() {
            drainErrors();
            gl.glUseProgram(0);
            if (gl.glBindVertexArray) gl.glBindVertexArray(0);
            if (gl.glBindSampler) {
                gl.glBindSampler(0, 0);
                gl.glBindSampler(1, 0);
            }
            gl.glBindBuffer(GL_ARRAY_BUFFER, 0);
            gl.glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            gl.glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            gl.glActiveTexture(GL_TEXTURE0);
            gl.glBindTexture(GL_TEXTURE_1D, 0);
            gl.glBindTexture(GL_TEXTURE_2D, 0);
            gl.glBindTexture(GL_TEXTURE_3D, 0);
            gl.glBindTexture(GL_TEXTURE_CUBE_MAP, 0);

            const GLenum offs[] = {
                GL_SCISSOR_TEST, GL_DEPTH_TEST, GL_STENCIL_TEST, GL_CULL_FACE, GL_ALPHA_TEST,
                GL_BLEND, GL_LOGIC_OP, GL_COLOR_LOGIC_OP, GL_DITHER, GL_LIGHTING, GL_FOG,
                GL_TEXTURE_1D, GL_TEXTURE_2D, GL_TEXTURE_3D, GL_TEXTURE_CUBE_MAP,
                GL_TEXTURE_GEN_S, GL_TEXTURE_GEN_T, GL_TEXTURE_GEN_R, GL_TEXTURE_GEN_Q,
                GL_COLOR_MATERIAL, GL_NORMALIZE, GL_AUTO_NORMAL, GL_POLYGON_OFFSET_FILL,
                GL_POLYGON_STIPPLE, GL_LINE_STIPPLE, GL_POINT_SPRITE, GL_COLOR_SUM,
                GL_RASTERIZER_DISCARD, GL_PRIMITIVE_RESTART, GL_FRAMEBUFFER_SRGB, GL_DEPTH_CLAMP,
                GL_PROGRAM_POINT_SIZE, GL_DEPTH_BOUNDS_TEST_EXT, GL_SAMPLE_MASK,
                GL_SAMPLE_ALPHA_TO_COVERAGE, GL_SAMPLE_ALPHA_TO_ONE, GL_SAMPLE_COVERAGE, GL_MULTISAMPLE
            };
            for (GLenum e : offs) gl.glDisable(e);
            for (GLenum e = GL_CLIP_PLANE0; e < GL_CLIP_PLANE0 + 8; e++) gl.glDisable(e);

            const GLenum carr[] = {
                GL_VERTEX_ARRAY, GL_NORMAL_ARRAY, GL_COLOR_ARRAY, GL_INDEX_ARRAY,
                GL_TEXTURE_COORD_ARRAY, GL_EDGE_FLAG_ARRAY, GL_FOG_COORD_ARRAY, GL_SECONDARY_COLOR_ARRAY
            };
            for (GLenum e : carr) gl.glDisableClientState(e);
            if (gl.glDisableVertexAttribArray) {
                GLint maxAttribs = 16;
                gl.glGetIntegerv(GL_MAX_VERTEX_ATTRIBS, &maxAttribs);
                if (maxAttribs > 64) maxAttribs = 64;
                for (GLint i = 0; i < maxAttribs; i++) gl.glDisableVertexAttribArray((GLuint)i);
            }

            gl.glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            gl.glDepthMask(GL_TRUE);
            gl.glStencilMask(0xFF);
            gl.glBlendFunc(GL_ONE, GL_ZERO);
            if (gl.glBlendEquation) gl.glBlendEquation(GL_FUNC_ADD);
            gl.glDepthFunc(GL_LESS);
            gl.glStencilFunc(GL_ALWAYS, 0, 0xFF);
            gl.glStencilOp(GL_KEEP, GL_KEEP, GL_KEEP);
            gl.glAlphaFunc(GL_ALWAYS, 0.0f);
            gl.glLogicOp(GL_COPY);
            gl.glPolygonMode(GL_FRONT_AND_BACK, GL_FILL);
            gl.glCullFace(GL_BACK);
            gl.glFrontFace(GL_CCW);
            gl.glDepthRange(0.0, 1.0);
            gl.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
            gl.glClearDepth(1.0);
            gl.glClearStencil(0);

            gl.glPixelStorei(GL_PACK_ALIGNMENT, 4);
            gl.glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
            gl.glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            gl.glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
            gl.glPixelStorei(GL_PACK_SKIP_ROWS, 0);
            gl.glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
            gl.glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
            gl.glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
            gl.glPixelStorei(GL_PACK_SWAP_BYTES, 0);
            gl.glPixelStorei(GL_UNPACK_SWAP_BYTES, 0);
            gl.glPixelStorei(GL_PACK_LSB_FIRST, 0);
            gl.glPixelStorei(GL_UNPACK_LSB_FIRST, 0);
            gl.glPixelStorei(GL_PACK_IMAGE_HEIGHT, 0);
            gl.glPixelStorei(GL_UNPACK_IMAGE_HEIGHT, 0);
            gl.glPixelStorei(GL_PACK_SKIP_IMAGES, 0);
            gl.glPixelStorei(GL_UNPACK_SKIP_IMAGES, 0);

            gl.glMatrixMode(GL_TEXTURE);
            gl.glLoadIdentity();
            gl.glMatrixMode(GL_PROJECTION);
            gl.glLoadIdentity();
            gl.glMatrixMode(GL_MODELVIEW);
            gl.glLoadIdentity();
            drainErrors();
        }

        bool makeProgram(std::string &why) {
            if (!gl.glCreateShader || !gl.glShaderSource || !gl.glCompileShader ||
                !gl.glGetShaderiv || !gl.glCreateProgram || !gl.glAttachShader ||
                !gl.glLinkProgram || !gl.glGetProgramiv || !gl.glUseProgram ||
                !gl.glGetUniformLocation || !gl.glUniform1i || !gl.glUniform3f || !gl.glDeleteShader ||
                !gl.glDeleteProgram) {
                why = "OpenGL shader functions are missing";
                return false;
            }
            static const char *vsSrc =
                "#version 130\n"
                "void main() {\n"
                "    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));\n"
                "    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n"
                "}\n";
            static const char *fsSrc =
                "#version 130\n"
                "uniform sampler2D uBlack;\n"
                "uniform sampler2D uWhite;\n"
                "uniform sampler2D uGame;\n"
                "uniform vec3 uArea;\n" // size of the window, 1 with a picture of the game behind
                "out vec4 o;\n"
                "void main() {\n"
                "    ivec2 p = ivec2(gl_FragCoord.xy);\n"
                "    vec4 b = texelFetch(uBlack, p, 0);\n"
                "    vec4 w = texelFetch(uWhite, p, 0);\n"
                // white = c + t, black = c + t * game: t is how much shows through
                "    vec3 g = uArea.z > 0.5 ? texelFetch(uGame, p, 0).rgb : vec3(0.0);\n"
                "    vec3 d = w.rgb - b.rgb, n = 1.0 - g;\n"
                "    float t = uArea.z > 0.5 ? dot(d, n) / max(dot(n, n), 0.01) : max(max(d.r, d.g), d.b);\n"
                "    t = clamp(t, 0.0, 1.0);\n"
                "    o = vec4(max(b.rgb - t * g, 0.0), 1.0 - t);\n"
                "}\n";
            GLuint vs = gl.glCreateShader(GL_VERTEX_SHADER);
            GLuint fs = gl.glCreateShader(GL_FRAGMENT_SHADER);
            if (!vs || !fs) {
                if (vs) gl.glDeleteShader(vs);
                if (fs) gl.glDeleteShader(fs);
                why = "cannot create shaders";
                return false;
            }
            gl.glShaderSource(vs, 1, &vsSrc, nullptr);
            gl.glCompileShader(vs);
            GLint ok = 0;
            gl.glGetShaderiv(vs, GL_COMPILE_STATUS, &ok);
            if (!ok) {
                gl.glDeleteShader(vs);
                gl.glDeleteShader(fs);
                why = "vertex shader failed";
                return false;
            }
            gl.glShaderSource(fs, 1, &fsSrc, nullptr);
            gl.glCompileShader(fs);
            ok = 0;
            gl.glGetShaderiv(fs, GL_COMPILE_STATUS, &ok);
            if (!ok) {
                gl.glDeleteShader(vs);
                gl.glDeleteShader(fs);
                why = "fragment shader failed";
                return false;
            }
            GLuint prog = gl.glCreateProgram();
            if (!prog) {
                gl.glDeleteShader(vs);
                gl.glDeleteShader(fs);
                why = "cannot create program";
                return false;
            }
            gl.glAttachShader(prog, vs);
            gl.glAttachShader(prog, fs);
            if (gl.glBindFragDataLocation) gl.glBindFragDataLocation(prog, 0, "o");
            gl.glLinkProgram(prog);
            gl.glDeleteShader(vs);
            gl.glDeleteShader(fs);
            ok = 0;
            gl.glGetProgramiv(prog, GL_LINK_STATUS, &ok);
            if (!ok) {
                gl.glDeleteProgram(prog);
                why = "resolve program failed to link";
                return false;
            }
            resolveProg = prog;
            locBlack = gl.glGetUniformLocation(prog, "uBlack");
            locWhite = gl.glGetUniformLocation(prog, "uWhite");
            locGame = gl.glGetUniformLocation(prog, "uGame");
            locArea = gl.glGetUniformLocation(prog, "uArea");
            return true;
        }

        void dropBuilt() {
            if (!ctx) return;
            for (int i = 0; i < 3; i++) {
                if (fences[i]) {
                    if (gl.glDeleteSync) gl.glDeleteSync(fences[i]);
                    fences[i] = nullptr;
                }
                seq[i] = 0;
            }
            if (gl.glDeleteBuffers && (packBuf[0] || packBuf[1] || packBuf[2])) {
                gl.glDeleteBuffers(3, packBuf);
            }
            packBuf[0] = packBuf[1] = packBuf[2] = 0;
            if (resolveFbo && gl.glDeleteFramebuffers) gl.glDeleteFramebuffers(1, &resolveFbo);
            resolveFbo = 0;
            if (resolveTex && gl.glDeleteTextures) gl.glDeleteTextures(1, &resolveTex);
            resolveTex = 0;
            if (blackTex && gl.glDeleteTextures) gl.glDeleteTextures(1, &blackTex);
            blackTex = 0;
            if (whiteTex && gl.glDeleteTextures) gl.glDeleteTextures(1, &whiteTex);
            whiteTex = 0;
            if (gameTex && gl.glDeleteTextures) gl.glDeleteTextures(1, &gameTex);
            gameTex = 0;
            if (edgeFence && gl.glDeleteSync) gl.glDeleteSync(edgeFence);
            edgeFence = nullptr;
            if (edgeBuf && gl.glDeleteBuffers) gl.glDeleteBuffers(1, &edgeBuf);
            edgeBuf = 0;
            covers = false;
            for (Slot &s : slots) {
                if (s.fbo && gl.glDeleteFramebuffers) gl.glDeleteFramebuffers(1, &s.fbo);
                if (s.tex && gl.glDeleteTextures) gl.glDeleteTextures(1, &s.tex);
                if (s.mem && gl.glDeleteMemoryObjectsEXT) gl.glDeleteMemoryObjectsEXT(1, &s.mem);
                if (s.sem && gl.glDeleteSemaphoresEXT) gl.glDeleteSemaphoresEXT(1, &s.sem);
            }
            for (Slot &s : games) {
                if (s.fbo && gl.glDeleteFramebuffers) gl.glDeleteFramebuffers(1, &s.fbo);
                if (s.tex && gl.glDeleteTextures) gl.glDeleteTextures(1, &s.tex);
                if (s.mem && gl.glDeleteMemoryObjectsEXT) gl.glDeleteMemoryObjectsEXT(1, &s.mem);
                if (s.sem && gl.glDeleteSemaphoresEXT) gl.glDeleteSemaphoresEXT(1, &s.sem);
            }
            games.clear();
            slots.clear();
            result.clear();
            ring = 0;
            seqCounter = 0;
            built = false;
            sharing = false;
        }

        void destroy() {
            unwatchInput();
            if (ctx) {
                if (gl.wglGetCurrentContext && gl.wglGetCurrentContext() != ctx) {
                    gl.wglMakeCurrent(hdc, ctx);
                }
                dropBuilt();
                if (resolveProg && gl.glDeleteProgram) gl.glDeleteProgram(resolveProg);
                resolveProg = 0;
                gl.wglMakeCurrent(nullptr, nullptr);
                gl.wglDeleteContext(ctx);
                ctx = nullptr;
            }
            if (hdc && hwnd) {
                ReleaseDC(hwnd, hdc);
                hdc = nullptr;
            }
            if (hwnd) {
                DestroyWindow(hwnd);
                hwnd = nullptr;
            }
            if (classRegistered) {
                UnregisterClassW(L"at_overlay_gl_helper", GetModuleHandleW(nullptr));
                classRegistered = false;
            }
            // opengl32 stays loaded: the program may still have its hook in it
        }

        // The program ends with the real wglSwapBuffers on our window. Most drivers exchange the two buffers then. Found out once
        // from the corners: white in the back means they were exchanged.
        int exchanged = -1;

        void findExchange() {
            if (exchanged >= 0) return;
            const GLint x[2] = {0, (GLint)width - 1}, y[2] = {0, (GLint)height - 1};
            int more = 0; // how much brighter the back is than the front, over the four corners
            for (int i = 0; i < 4; i++) {
                u8 back[4] = {}, front[4] = {};
                gl.glReadBuffer(GL_BACK);
                gl.glReadPixels(x[i & 1], y[i >> 1], 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, back);
                gl.glReadBuffer(GL_FRONT);
                gl.glReadPixels(x[i & 1], y[i >> 1], 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, front);
                for (int c = 0; c < 3; c++) more += back[c] - front[c];
            }
            if (more > 6) exchanged = 1;
            else if (more < -6) exchanged = 0;
        }

        // Is everything covered? Four pixels near the corners of the picture just made, read without waiting for the GPU.
        void watchCorners() {
            if (!edgeBuf || width < 16 || height < 16) return;
            if (edgeFence) {
                const GLenum r = gl.glClientWaitSync(edgeFence, 0, 0);
                if (r != GL_ALREADY_SIGNALED && r != GL_CONDITION_SATISFIED && r != GL_SIGNALED) return;
                gl.glDeleteSync(edgeFence);
                edgeFence = nullptr;
                gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, edgeBuf);
                if (const u8 *px = static_cast<const u8 *>(gl.glMapBuffer(GL_PIXEL_PACK_BUFFER, GL_READ_ONLY))) {
                    covers = px[3] > 250 && px[7] > 250 && px[11] > 250 && px[15] > 250;
                    gl.glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
                }
            }
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, edgeBuf);
            const GLint x[2] = {4, (GLint)width - 5}, y[2] = {4, (GLint)height - 5};
            for (int i = 0; i < 4; i++) {
                gl.glReadPixels(x[i & 1], y[i >> 1], 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, reinterpret_cast<void *>(static_cast<size_t>(i * 4)));
            }
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            edgeFence = gl.glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        }

        bool covering() const override { return covers; }

        bool picture(GLuint targetFbo, std::string &why, int backdrop = -1, u32 backdropWidth = 0, u32 backdropHeight = 0) {
            if (!ensureCurrent(why)) return false;
            MSG msg;
            while (PeekMessageW(&msg, hwnd, 0, 0, PM_REMOVE)) {}

            resetState();
            // The program draws into framebuffer 0, as games leave that bound: our hidden window's own two buffers. It draws
            // into both at once, over black in the back one and over white in the front one; what differs between the two
            // afterwards is how much of the game shows through. Its own alpha values are no use, they are blended twice.
            gl.glBindFramebuffer(GL_FRAMEBUFFER, 0);
            gl.glViewport(0, 0, (GLsizei)width, (GLsizei)height);
            gl.glScissor(0, 0, (GLsizei)width, (GLsizei)height);
            gl.glDrawBuffer(GL_FRONT);
            gl.glClearColor(1.0f, 1.0f, 1.0f, 1.0f);
            gl.glClear(GL_COLOR_BUFFER_BIT);
            gl.glDrawBuffer(GL_BACK);
            gl.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
            gl.glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
            const bool game = backdrop >= 0 && static_cast<size_t>(backdrop) < games.size() && gl.glBlitFramebuffer;
            if (game) {
                // what the program takes from the window to blur it is the game, a few frames old
                gl.glBindFramebuffer(GL_READ_FRAMEBUFFER, games[backdrop].fbo);
                gl.glReadBuffer(GL_COLOR_ATTACHMENT0);
                gl.glBlitFramebuffer(0, 0, (GLint)backdropWidth, (GLint)backdropHeight, 0, 0, (GLint)width, (GLint)height, GL_COLOR_BUFFER_BIT, GL_LINEAR);
                gl.glBindFramebuffer(GL_FRAMEBUFFER, 0);
                gl.glReadBuffer(GL_BACK);
                gl.glBindTexture(GL_TEXTURE_2D, gameTex);
                gl.glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, (GLsizei)width, (GLsizei)height);
                gl.glBindTexture(GL_TEXTURE_2D, 0);
            }
            gl.glDrawBuffer(GL_FRONT_AND_BACK);
            gl.glReadBuffer(GL_BACK);

            if (at::overlay::GlLayer::swapForTest) at::overlay::GlLayer::swapForTest(hdc);
            else gl.wglSwapBuffers(hdc);
            // the program may have gone to a context of its own
            if (!ensureCurrent(why)) return false;

            resetState();
            gl.glBindFramebuffer(GL_FRAMEBUFFER, 0);
            findExchange();
            gl.glReadBuffer(exchanged == 0 ? GL_BACK : GL_FRONT);
            gl.glBindTexture(GL_TEXTURE_2D, blackTex);
            gl.glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, (GLsizei)width, (GLsizei)height);
            gl.glReadBuffer(exchanged == 0 ? GL_FRONT : GL_BACK);
            gl.glBindTexture(GL_TEXTURE_2D, whiteTex);
            gl.glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, (GLsizei)width, (GLsizei)height);
            gl.glBindFramebuffer(GL_FRAMEBUFFER, targetFbo);
            GLenum one[1] = {GL_COLOR_ATTACHMENT0};
            gl.glDrawBuffers(1, one);
            gl.glReadBuffer(GL_COLOR_ATTACHMENT0);
            gl.glViewport(0, 0, (GLsizei)width, (GLsizei)height);
            gl.glScissor(0, 0, (GLsizei)width, (GLsizei)height);
            gl.glUseProgram(resolveProg);
            gl.glActiveTexture(GL_TEXTURE0);
            gl.glBindTexture(GL_TEXTURE_2D, blackTex);
            gl.glActiveTexture(GL_TEXTURE1);
            gl.glBindTexture(GL_TEXTURE_2D, whiteTex);
            gl.glUniform1i(locBlack, 0);
            gl.glUniform1i(locWhite, 1);
            gl.glActiveTexture(GL_TEXTURE0 + 2);
            gl.glBindTexture(GL_TEXTURE_2D, gameTex);
            gl.glUniform1i(locGame, 2);
            gl.glUniform3f(locArea, (GLfloat)width, (GLfloat)height, game ? 1.0f : 0.0f);
            gl.glDrawArrays(GL_TRIANGLES, 0, 3);
            gl.glUseProgram(0);
            gl.glBindTexture(GL_TEXTURE_2D, 0);
            gl.glActiveTexture(GL_TEXTURE1);
            gl.glBindTexture(GL_TEXTURE_2D, 0);
            gl.glActiveTexture(GL_TEXTURE0);
            gl.glBindTexture(GL_TEXTURE_2D, 0);
            drainErrors();
            return true;
        }

        bool buildImpl(u32 w, u32 h, const std::vector<at::overlay::SharedImage> &images,
                       const std::vector<at::overlay::SharedImage> &backdrops, std::string &why) {
            if (!ensureCurrent(why)) return false;
            if (w == 0 || h == 0) {
                why = "empty size";
                return false;
            }
            if (!gl.glGenFramebuffers || !gl.glBindFramebuffer || !gl.glFramebufferTexture2D ||
                !gl.glCheckFramebufferStatus || !gl.glDrawBuffers || !gl.glActiveTexture ||
                !gl.glDeleteFramebuffers || !gl.glBindBuffer || !gl.glDrawBuffer || !gl.glCopyTexSubImage2D ||
                !gl.wglGetCurrentDC) {
                why = "OpenGL framebuffer functions are missing";
                return false;
            }
            dropBuilt();
            width = w;
            height = h;
            drainErrors();

            auto makeTex = [&](GLuint &tex) -> bool {
                gl.glGenTextures(1, &tex);
                if (!tex) return false;
                gl.glBindTexture(GL_TEXTURE_2D, tex);
                gl.glTexImage2D(GL_TEXTURE_2D, 0, (GLint)GL_RGBA8, (GLsizei)w, (GLsizei)h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, (GLint)GL_NEAREST);
                gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, (GLint)GL_NEAREST);
                gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, (GLint)GL_CLAMP_TO_EDGE);
                gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, (GLint)GL_CLAMP_TO_EDGE);
                gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
                gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
                return true;
            };

            if (!makeTex(blackTex) || !makeTex(whiteTex) || (!backdrops.empty() && !makeTex(gameTex))) {
                why = "cannot create drawing textures";
                dropBuilt();
                return false;
            }
            if (!SetWindowPos(hwnd, nullptr, 0, 0, (int)w, (int)h, SWP_NOZORDER | SWP_NOACTIVATE)) {
                why = "cannot size the helper window";
                dropBuilt();
                return false;
            }
            drainErrors();

            if (!images.empty()) {
                bool funcs = gl.glCreateMemoryObjectsEXT && gl.glDeleteMemoryObjectsEXT &&
                    gl.glMemoryObjectParameterivEXT && gl.glImportMemoryWin32HandleEXT &&
                    gl.glGenSemaphoresEXT && gl.glDeleteSemaphoresEXT &&
                    gl.glImportSemaphoreWin32HandleEXT && gl.glSignalSemaphoreEXT &&
                    (gl.glTextureStorageMem2DEXT || gl.glTexStorageMem2DEXT);
                if (!shareSupported || !funcs) {
                    why = "OpenGL cannot share Vulkan images";
                    dropBuilt();
                    return false;
                }
                try {
                    slots.resize(images.size());
                    games.resize(backdrops.size());
                } catch (...) {
                    why = "out of memory";
                    dropBuilt();
                    return false;
                }
                for (size_t i = 0; i < images.size() + backdrops.size(); i++) {
                    const bool own = i < images.size();
                    const at::overlay::SharedImage &img = own ? images[i] : backdrops[i - images.size()];
                    Slot &s = own ? slots[i] : games[i - images.size()];
                    drainErrors();
                    gl.glCreateMemoryObjectsEXT(1, &s.mem);
                    if (!s.mem) {
                        why = "cannot create memory object";
                        dropBuilt();
                        return false;
                    }
                    GLint dedicated = 1;
                    gl.glMemoryObjectParameterivEXT(s.mem, GL_DEDICATED_MEMORY_OBJECT_EXT, &dedicated);
                    gl.glImportMemoryWin32HandleEXT(s.mem, (GLuint64)img.memorySize, GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, img.memory);
                    if (gl.glGetError() != GL_NO_ERROR) {
                        why = "cannot import memory handle";
                        dropBuilt();
                        return false;
                    }
                    gl.glGenTextures(1, &s.tex);
                    if (!s.tex) {
                        why = "cannot create shared texture";
                        dropBuilt();
                        return false;
                    }
                    gl.glBindTexture(GL_TEXTURE_2D, s.tex);
                    gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_TILING_EXT, (GLint)GL_OPTIMAL_TILING_EXT);
                    if (gl.glTextureStorageMem2DEXT) {
                        gl.glTextureStorageMem2DEXT(s.tex, 1, GL_RGBA8, (GLsizei)w, (GLsizei)h, s.mem, 0);
                    } else {
                        gl.glTexStorageMem2DEXT(GL_TEXTURE_2D, 1, GL_RGBA8, (GLsizei)w, (GLsizei)h, s.mem, 0);
                    }
                    gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, (GLint)GL_NEAREST);
                    gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, (GLint)GL_NEAREST);
                    gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, (GLint)GL_CLAMP_TO_EDGE);
                    gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, (GLint)GL_CLAMP_TO_EDGE);
                    gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
                    gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
                    if (gl.glGetError() != GL_NO_ERROR) {
                        why = "cannot create shared texture storage";
                        dropBuilt();
                        return false;
                    }
                    gl.glGenFramebuffers(1, &s.fbo);
                    if (!s.fbo) {
                        why = "cannot create shared framebuffer";
                        dropBuilt();
                        return false;
                    }
                    gl.glBindFramebuffer(GL_FRAMEBUFFER, s.fbo);
                    gl.glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, s.tex, 0);
                    if (gl.glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                        why = "shared framebuffer incomplete";
                        dropBuilt();
                        return false;
                    }
                    if (!own) continue;
                    gl.glGenSemaphoresEXT(1, &s.sem);
                    if (!s.sem) {
                        why = "cannot create semaphore";
                        dropBuilt();
                        return false;
                    }
                    gl.glImportSemaphoreWin32HandleEXT(s.sem, GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, img.semaphore);
                    if (gl.glGetError() != GL_NO_ERROR) {
                        why = "cannot import semaphore handle";
                        dropBuilt();
                        return false;
                    }
                }
                if (!backdrops.empty() && gl.glGenBuffers && gl.glBufferData && gl.glMapBuffer && gl.glUnmapBuffer && gl.glFenceSync && gl.glClientWaitSync && gl.glDeleteSync) {
                    gl.glGenBuffers(1, &edgeBuf);
                    gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, edgeBuf);
                    gl.glBufferData(GL_PIXEL_PACK_BUFFER, 16, nullptr, GL_STREAM_READ);
                    gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
                }
                sharing = true;
                built = true;
                return true;
            }

            if (!gl.glGenBuffers || !gl.glDeleteBuffers || !gl.glBindBuffer || !gl.glBufferData ||
                !gl.glMapBuffer || !gl.glUnmapBuffer || !gl.glFenceSync || !gl.glDeleteSync ||
                !gl.glClientWaitSync) {
                why = "OpenGL buffer or fence functions are missing";
                dropBuilt();
                return false;
            }
            if (!makeTex(resolveTex)) {
                why = "cannot create resolve texture";
                dropBuilt();
                return false;
            }
            gl.glGenFramebuffers(1, &resolveFbo);
            if (!resolveFbo) {
                why = "cannot create resolve framebuffer";
                dropBuilt();
                return false;
            }
            gl.glBindFramebuffer(GL_FRAMEBUFFER, resolveFbo);
            gl.glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, resolveTex, 0);
            if (gl.glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                why = "resolve framebuffer incomplete";
                dropBuilt();
                return false;
            }
            gl.glGenBuffers(3, packBuf);
            if (!packBuf[0] || !packBuf[1] || !packBuf[2]) {
                why = "cannot create pack buffers";
                dropBuilt();
                return false;
            }
            GLsizeiptr bytes = (GLsizeiptr)((size_t)w * (size_t)h * 4);
            for (int i = 0; i < 3; i++) {
                gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuf[i]);
                gl.glBufferData(GL_PIXEL_PACK_BUFFER, bytes, nullptr, GL_STREAM_READ);
            }
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            drainErrors();
            sharing = false;
            built = true;
            return true;
        }

        bool build(u32 w, u32 h, const std::vector<at::overlay::SharedImage> &images,
                       const std::vector<at::overlay::SharedImage> &backdrops, std::string &why) override {
            // the handles are ours to close, however this ends; the imports keep their own reference
            struct Guard {
                const std::vector<at::overlay::SharedImage> &images;
                ~Guard() {
                    for (const at::overlay::SharedImage &image : images) {
                        if (image.memory) CloseHandle(image.memory);
                        if (image.semaphore) CloseHandle(image.semaphore);
                    }
                }
            } guard{images}, guardBackdrops{backdrops};
            try {
                return buildImpl(w, h, images, backdrops, why);
            } catch (...) {
                why = "out of memory";
                dropBuilt();
                return false;
            }
        }

        bool drawImpl(u32 index, int backdrop, u32 backdropWidth, u32 backdropHeight, std::string &why) {
            if (!built || !sharing) {
                why = "not built for sharing";
                return false;
            }
            if (index >= slots.size()) {
                why = "image index out of range";
                return false;
            }
            if (!picture(slots[index].fbo, why, backdrop, backdropWidth, backdropHeight)) return false;
            watchCorners();
            GLenum layout = GL_LAYOUT_SHADER_READ_ONLY_EXT;
            gl.glSignalSemaphoreEXT(slots[index].sem, 0, nullptr, 1, &slots[index].tex, &layout);
            gl.glFlush();
            return true;
        }

        bool draw(u32 index, int backdrop, u32 backdropWidth, u32 backdropHeight, std::string &why) override {
            try {
                return drawImpl(index, backdrop, backdropWidth, backdropHeight, why);
            } catch (...) {
                why = "out of memory";
                return false;
            }
        }

        bool drawCopyImpl(std::string &why) {
            if (!built || sharing) {
                why = "not built for copying";
                return false;
            }
            if (!ensureCurrent(why)) return false;
            int chosen = -1;
            for (int k = 0; k < 3; k++) {
                int idx = (ring + k) % 3;
                if (!fences[idx]) {
                    chosen = idx;
                    break;
                }
                GLenum r = gl.glClientWaitSync(fences[idx], 0, 0);
                if (r == GL_ALREADY_SIGNALED || r == GL_CONDITION_SATISFIED || r == GL_SIGNALED) {
                    gl.glDeleteSync(fences[idx]);
                    fences[idx] = nullptr;
                    chosen = idx;
                    break;
                }
            }
            if (chosen < 0) return true;
            ring = (chosen + 1) % 3;
            if (!picture(resolveFbo, why)) return false;
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuf[chosen]);
            gl.glReadPixels(0, 0, (GLsizei)width, (GLsizei)height, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            fences[chosen] = gl.glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            seq[chosen] = ++seqCounter;
            gl.glFlush();
            return true;
        }

        bool drawCopy(std::string &why) override {
            try {
                return drawCopyImpl(why);
            } catch (...) {
                why = "out of memory";
                return false;
            }
        }

        const u8 *finishedImpl() {
            if (!built || sharing) return nullptr;
            std::string why;
            if (!ensureCurrent(why)) return nullptr;
            int newest = -1;
            for (int k = 0; k < 3; k++) {
                if (!fences[k]) continue;
                GLenum r = gl.glClientWaitSync(fences[k], 0, 0);
                if (r == GL_ALREADY_SIGNALED || r == GL_CONDITION_SATISFIED || r == GL_SIGNALED) {
                    gl.glDeleteSync(fences[k]);
                    fences[k] = nullptr;
                    if (newest < 0 || seq[k] > seq[newest]) newest = k;
                }
            }
            if (newest < 0) return nullptr;
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuf[newest]);
            void *ptr = gl.glMapBuffer(GL_PIXEL_PACK_BUFFER, GL_READ_ONLY);
            const u8 *out = nullptr;
            if (ptr) {
                size_t bytes = (size_t)width * (size_t)height * 4;
                try {
                    result.resize(bytes);
                    std::memcpy(result.data(), ptr, bytes);
                    out = result.data();
                } catch (...) {
                    out = nullptr;
                }
                gl.glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
            }
            gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            return out;
        }

        const u8 *finished() override {
            try {
                return finishedImpl();
            } catch (...) {
                return nullptr;
            }
        }
    };
} // namespace

namespace at::overlay {
    void (*GlLayer::swapForTest)(void *dc) = nullptr;

    bool GlLayer::programLoaded() {
        wchar_t buf[16];
        DWORD n = GetEnvironmentVariableW(L"ASTATINE_OVERLAY", buf, 16);
        if (n > 0 && n < 16) {
            if (wcscmp(buf, L"off") == 0) return false;
            if (wcscmp(buf, L"on") == 0) return true;
        }
        return GetModuleHandleW(L"zeachify.dll") != nullptr;
    }

    void GlLayer::leave(std::unique_ptr<GlLayer> layer) {
        if (!layer || !GetModuleHandleW(L"zeachify.dll")) return;
        static_cast<Impl *>(layer.release())->quiet();
    }

    std::unique_ptr<GlLayer> GlLayer::open(void *gameWindow, std::string &why) {
        try {
            auto layer = std::make_unique<Impl>();
            if (!loadCore(layer->gl)) {
                why = "cannot load opengl32";
                return nullptr;
            }
            layer->gameWindow = (HWND)gameWindow;
            WNDCLASSW wc{};
            wc.lpfnWndProc = helperProc;
            wc.hInstance = GetModuleHandleW(nullptr);
            wc.lpszClassName = L"at_overlay_gl_helper";
            if (RegisterClassW(&wc)) {
                layer->classRegistered = true;
            } else if (GetLastError() != ERROR_CLASS_ALREADY_EXISTS) {
                why = "cannot register helper window class";
                return nullptr;
            }
            layer->hwnd = CreateWindowExW(0, L"at_overlay_gl_helper", L"", WS_CHILD, 0, 0, 16, 16,
                layer->gameWindow, nullptr, wc.hInstance, nullptr);
            if (!layer->hwnd) {
                why = "cannot create helper window";
                return nullptr;
            }
            layer->hdc = GetDC(layer->hwnd);
            if (!layer->hdc) {
                why = "cannot get helper DC";
                return nullptr;
            }
            PIXELFORMATDESCRIPTOR pfd{};
            pfd.nSize = sizeof(pfd);
            pfd.nVersion = 1;
            pfd.dwFlags = PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER;
            pfd.iPixelType = PFD_TYPE_RGBA;
            pfd.cColorBits = 32;
            pfd.cAlphaBits = 8;
            pfd.cDepthBits = 24;
            pfd.cStencilBits = 8;
            pfd.iLayerType = PFD_MAIN_PLANE;
            int fmt = ChoosePixelFormat(layer->hdc, &pfd);
            if (!fmt) {
                why = "no pixel format";
                return nullptr;
            }
            if (!SetPixelFormat(layer->hdc, fmt, &pfd)) {
                why = "cannot set pixel format";
                return nullptr;
            }
            layer->ctx = layer->gl.wglCreateContext(layer->hdc);
            if (!layer->ctx) {
                why = "cannot create OpenGL context";
                return nullptr;
            }
            if (!layer->gl.wglMakeCurrent(layer->hdc, layer->ctx)) {
                why = "cannot make OpenGL context current";
                return nullptr;
            }
            loadExtensions(layer->gl);
            if (layer->gl.wglSwapIntervalEXT) layer->gl.wglSwapIntervalEXT(0); // never wait for the screen here
            layer->watchInput();
            if (!layer->makeProgram(why)) return nullptr;
            const GLubyte *renderer = layer->gl.glGetString(GL_RENDERER);
            if (renderer) layer->gpu = reinterpret_cast<const char *>(renderer);

            const GLubyte *ext = layer->gl.glGetString(GL_EXTENSIONS);
            bool hasMem = false, hasMemWin = false, hasSem = false, hasSemWin = false;
            if (ext) {
                std::string e(reinterpret_cast<const char *>(ext));
                hasMem = e.find("GL_EXT_memory_object") != std::string::npos;
                hasMemWin = e.find("GL_EXT_memory_object_win32") != std::string::npos;
                hasSem = e.find("GL_EXT_semaphore") != std::string::npos;
                hasSemWin = e.find("GL_EXT_semaphore_win32") != std::string::npos;
            }
            bool funcs = layer->gl.glCreateMemoryObjectsEXT && layer->gl.glDeleteMemoryObjectsEXT &&
                layer->gl.glMemoryObjectParameterivEXT && layer->gl.glImportMemoryWin32HandleEXT &&
                layer->gl.glGenSemaphoresEXT && layer->gl.glDeleteSemaphoresEXT &&
                layer->gl.glImportSemaphoreWin32HandleEXT && layer->gl.glSignalSemaphoreEXT &&
                layer->gl.glGetUnsignedBytevEXT &&
                (layer->gl.glTextureStorageMem2DEXT || layer->gl.glTexStorageMem2DEXT);
            if (hasMem && hasMemWin && hasSem && hasSemWin && funcs) {
                layer->gl.glGetUnsignedBytevEXT(GL_DEVICE_LUID_EXT, layer->luid);
                layer->shareSupported = true;
            }
            return layer;
        } catch (...) {
            why = "out of memory";
            return nullptr;
        }
    }
} // namespace at::overlay

#else

namespace at::overlay {
    void (*GlLayer::swapForTest)(void *dc) = nullptr;

    bool GlLayer::programLoaded() {
        return false;
    }

    void GlLayer::leave(std::unique_ptr<GlLayer>) {}

    std::unique_ptr<GlLayer> GlLayer::open(void *gameWindow, std::string &why) {
        (void)gameWindow;
        why = "OpenGL overlay is Windows only";
        return nullptr;
    }
} // namespace at::overlay

#endif
