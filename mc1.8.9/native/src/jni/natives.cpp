#include "jni/jvm.h"

#include "core/error.h"
#include "overlay/overlay_host.h"
#include "render/commands.h"
#include "render/custom_programs.h"
#include "render/pipelines.h"
#include "render/geometry.h"
#include "render/renderer.h"
#include "render/targets.h"
#include "render/texture.h"
#include "render/vertex_layout.h"
#include "terrain/terrain.h"
#include "terrain/mesher.h"
#include "vulkan/device.h"
#include "vulkan/frame.h"
#include "vulkan/instance.h"

#include <algorithm>
#include <cstring>
#include <cstdlib>
#include <initializer_list>

using namespace at;

#define RENDERER()            \
    Renderer& renderer = Renderer::get(); \
    renderer.drain()

AT_EXPORT(void, initialize)(JNIEnv *env, jclass, jlong window, jlong getInstanceExtensions, jlong createSurface,
                            jlong destroySurface,
                            jlong getInstanceProcAddr, jlong windowSize, jlong nativeWindow, jboolean validation,
                            jstring cacheFile) {
    jvm::handled(env, [&] {
        WindowSystem system{};
        system.window = pointer<void>(window);
        system.getInstanceExtensions = reinterpret_cast<decltype(system.getInstanceExtensions)>(getInstanceExtensions);
        system.createSurface = reinterpret_cast<decltype(system.createSurface)>(createSurface);
        system.destroySurface = reinterpret_cast<decltype(system.destroySurface)>(destroySurface);
        system.getInstanceProcAddr = reinterpret_cast<decltype(system.getInstanceProcAddr)>(getInstanceProcAddr);
        system.windowSize = reinterpret_cast<WindowSizeFunction>(windowSize);
        system.nativeWindow = pointer<void>(nativeWindow);
        Renderer::initialize(system, validation, jvm::string(env, cacheFile));
    });
}

AT_EXPORT(void, setAnisotropy)(JNIEnv *, jclass, jint level) {
    Texture::anisotropy = static_cast<float>(level);
}

AT_EXPORT(void, shutdown)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] {
        overlay::OverlayHost::get().close("shutdown");
        Renderer::shutdown();
    });
}

AT_EXPORT(jlong, streamAddress)(JNIEnv *
                                ,
                                jclass) {
    return handle(Renderer::get().streamCell());
}

// luka (2026-12-01): a shader pack's passes and raw image handles stop the game from drawing straight into the window
// for good (directBlocked). Once the pack is switched off nothing holds them any more, so drawing straight into the window
// may start again instead of copying every frame until the next restart.
AT_EXPORT(void, allowDirect)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] {
        if (Renderer::ready()) Renderer::get().directBlocked.store(false, std::memory_order_relaxed);
    });
}

// luka: greedy meshing of the solid layer (fullbright only); the caller rebuilds all terrain right after a change
AT_EXPORT(void, terrainGreedy)(JNIEnv *, jclass, jboolean on) {
    at::terrain::greedyMeshing.store(on != JNI_FALSE, std::memory_order_relaxed);
}

// luka: merged faces need the fast terrain shader (bindless textures, not ASTATINE_TERRAIN_SHADER=generic)
AT_EXPORT(jboolean, terrainGreedyPossible)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&]() -> jboolean {
        if (!Renderer::ready()) return JNI_FALSE;
        const char *shader = std::getenv("ASTATINE_TERRAIN_SHADER");
        if (shader && std::strcmp(shader, "generic") == 0) return JNI_FALSE;
        return Renderer::get().context().textures->bindless() ? JNI_TRUE : JNI_FALSE;
    });
}

AT_EXPORT(void, latencyWait)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] {
        if (Renderer::ready()) Renderer::get().latencyWait();
    });
}

AT_EXPORT(void, flush)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] {
        if (Renderer::ready()) Renderer::get().publish();
    });
}

AT_EXPORT(void, present)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] {
        Renderer &renderer = Renderer::get();
        renderer.presentsAsked.fetch_add(1, std::memory_order_release);
        renderer.command(op::PRESENT, op::Flag{0, 0});
        renderer.finishFrame();
    });
}

// luka: OpenGL overlay host (overlay/overlay_host.cpp)
AT_EXPORT(jint, overlayFrame)(JNIEnv *env, jclass, jlong window, jint width, jint height) {
    return jvm::handled(env, [&]() -> jint {
        if (!Renderer::ready()) return -1;
        return static_cast<jint>(overlay::OverlayHost::get().frame(
            pointer<void>(window), static_cast<u32>(width < 0 ? 0 : width), static_cast<u32>(height < 0 ? 0 : height)));
    });
}

AT_EXPORT(jlong, overlayTexture)(JNIEnv *env, jclass, jint index) {
    return jvm::handled(env, [&]() -> jlong {
        if (!Renderer::ready()) return 0;
        return static_cast<jlong>(overlay::OverlayHost::get().texture(index));
    });
}

AT_EXPORT(jlong, overlayBackdrop)(JNIEnv *env, jclass, jint width, jint height) {
    return jvm::handled(env, [&]() -> jlong {
        if (!Renderer::ready() || width <= 0 || height <= 0) return 0;
        return static_cast<jlong>(overlay::OverlayHost::get().backdrop(static_cast<u32>(width), static_cast<u32>(height)));
    });
}

AT_EXPORT(void, overlayClose)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] { overlay::OverlayHost::get().close("closed"); });
}

AT_EXPORT(void, beginCapture)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] { Renderer::get().command(op::BEGIN_CAPTURE, op::Flag{0, 0}); });
}

// luka: recorded bodies (render/poses.h)
AT_EXPORT(jboolean, posesPossible)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&]() -> jboolean {
        return Renderer::ready() && Renderer::get().context().textures->bindless() ? JNI_TRUE : JNI_FALSE;
    });
}

AT_EXPORT(void, poseBegin)(JNIEnv *env, jclass, jint id) {
    jvm::handled(env, [&] { Renderer::get().command(op::POSE_BEGIN, op::Flag{static_cast<u32>(id), 0}); });
}

AT_EXPORT(void, poseEnd)(JNIEnv *env, jclass, jint which, jboolean good) {
    jvm::handled(env, [&] { Renderer::get().command(op::POSE_END, op::PoseEnd{which, good ? 1u : 0u}); });
}

AT_EXPORT(void, poseShow)(JNIEnv *env, jclass, jint id, jfloat x, jfloat y, jfloat z, jfloat share) {
    jvm::handled(env, [&] { Renderer::get().command(op::POSE_SHOW, op::PoseShow{static_cast<u32>(id), x, y, z, share, 0}); });
}

AT_EXPORT(void, poseFree)(JNIEnv *env, jclass, jint id) {
    jvm::handled(env, [&] { Renderer::get().command(op::POSE_FREE, op::Flag{static_cast<u32>(id), 0}); });
}

AT_EXPORT(void, endCapture)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] { Renderer::get().command(op::END_CAPTURE, op::Flag{0, 0}); });
}

// luka: SubFrame renders a replay (luka.rendering). It reads every frame back right after drawing it; with the frame
// drawn straight into the window, the game's framebuffer held the frame before (a render ran one frame late, or now and
// then repeated a frame). So no direct drawing while it renders.
AT_EXPORT(void, setReplayRendering)(JNIEnv *env, jclass, jboolean on) {
    jvm::handled(env, [&] { Renderer::get().setReplayRendering(on); });
}

AT_EXPORT(void, setVsync)(JNIEnv *env, jclass, jboolean enabled) {
    jvm::handled(env, [&] { Renderer::get().command(op::SET_VSYNC, op::Flag{enabled ? 1u : 0u, 0}); });
}

AT_EXPORT(jstring, deviceName)(JNIEnv *env
                               ,
                               jclass) {
    if (!Renderer::ready()) return env->NewStringUTF("");
    return env->NewStringUTF(Renderer::get().context().device->name.c_str());
}

AT_EXPORT(jlongArray, vulkanHandles)(JNIEnv *env, jclass) {
    const Context &context = Renderer::get().context();
    jlong values[7] = {
        reinterpret_cast<jlong>(Renderer::vulkan().handle), reinterpret_cast<jlong>(context.device->physical),
        reinterpret_cast<jlong>(context.device->handle), reinterpret_cast<jlong>(context.device->queue),
        static_cast<jlong>(context.device->queueFamily), static_cast<jlong>(Renderer::vulkan().apiVersion),
        reinterpret_cast<jlong>(Renderer::vulkan().getInstanceProcAddr)
    };
    jlongArray array = env->NewLongArray(7);
    env->SetLongArrayRegion(array, 0, 7, values);
    return array;
}

static jobjectArray strings(JNIEnv *env, const std::vector<std::string> &values) {
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(values.size()), env->FindClass("java/lang/String"), nullptr);
    for (std::size_t i = 0; i < values.size(); i++) {
        jstring value = env->NewStringUTF(values[i].c_str());
        env->SetObjectArrayElement(array, static_cast<jsize>(i), value);
        env->DeleteLocalRef(value);
    }
    return array;
}

AT_EXPORT(jobjectArray, vulkanInstanceExtensions)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&] { return strings(env, Renderer::vulkan().enabledExtensions); });
}

AT_EXPORT(jobjectArray, vulkanDeviceFeatures)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&] { return strings(env, Renderer::get().context().device->enabledFeatures); });
}

AT_EXPORT(jobjectArray, vulkanDeviceExtensions)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&] { return strings(env, Renderer::get().context().device->enabledExtensions); });
}

AT_EXPORT(jlong, borrowCommands)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&]() -> jlong {
        Renderer &renderer = Renderer::get();
        renderer.waitIdle();
        if (renderer.externalPass) {
            renderer.ensureRecording();
            renderer.flushBatch();
        } else {
            renderer.endCurrentPass();
        }
        renderer.forgetBindings();
        return reinterpret_cast<jlong>(renderer.commands());
    });
}

AT_EXPORT(void, externalPass)(JNIEnv *env, jclass, jboolean inside) {
    jvm::handled(env, [&] {
        Renderer &renderer = Renderer::get();
        renderer.externalPass = inside;
        if (inside) renderer.directBlocked.store(true, std::memory_order_relaxed);
        renderer.state.dirty |= RenderState::ENVIRONMENT | RenderState::VIEWPORT;
    });
}

AT_EXPORT(void, irisDrawState)(JNIEnv *env, jclass, jint stage, jint flags) {
    jvm::handled(env, [&] {
        Renderer::get().command(op::IRIS_DRAW_STATE, op::Flag{static_cast<u32>(stage), static_cast<u32>(flags)});
    });
}

AT_EXPORT(void, renderThread)(JNIEnv *env, jclass, jboolean enabled) {
    jvm::handled(env, [&] {
        Renderer &renderer = Renderer::get();
        if (enabled) {
            renderer.startThread();
        } else {
            renderer.stopThread();
        }
    });
}

AT_EXPORT(jlong, presentedFrames)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&]() -> jlong { return static_cast<jlong>(Renderer::get().presentedFrames()); });
}

// luka: how many pictures were skipped because the PC was out of memory (Motion Blur gives up when this goes up)
AT_EXPORT(jint, skippedPictures)(JNIEnv *, jclass) {
    return Renderer::ready() ? static_cast<jint>(Renderer::get().skippedPictures.load()) : 0;
}

AT_EXPORT(jint, framesInFlight)(JNIEnv *, jclass) {
    return static_cast<jint>(Renderer::FRAMES);
}

AT_EXPORT(jint, maxColorAttachments)(JNIEnv *, jclass) {
    return static_cast<jint>(Renderer::get().context().device->maxColorAttachments);
}

AT_EXPORT(jboolean, tessellationShaders)(JNIEnv *, jclass) {
    return Renderer::get().context().device->tessellationShader ? JNI_TRUE : JNI_FALSE;
}

AT_EXPORT(jboolean, shaderStores)(JNIEnv *, jclass) {
    return Renderer::get().context().device->shaderStores ? JNI_TRUE : JNI_FALSE;
}

AT_EXPORT(jint, vendorId)(JNIEnv *
                          ,
                          jclass) {
    if (!Renderer::ready()) return 0;
    return static_cast<jint>(Renderer::get().context().device->vendorId);
}

AT_EXPORT(jint, apiVersion)(JNIEnv *
                            ,
                            jclass) {
    if (!Renderer::ready()) return 0;
    return static_cast<jint>(Renderer::get().context().device->apiVersion);
}

AT_EXPORT(jint, maxTextureSize)(JNIEnv *
                                ,
                                jclass) {
    return static_cast<jint>(Renderer::get().context().device->maxImageDimension);
}

AT_EXPORT(jint, driverVersion)(JNIEnv *, jclass) {
    return static_cast<jint>(Renderer::get().context().device->driverVersion);
}

AT_EXPORT(jboolean, gpuTimestamps)(JNIEnv *, jclass) {
    return Renderer::get().context().device->timestampMask != 0;
}

AT_EXPORT(jlong, gpuTime)(JNIEnv *, jclass) {
    return static_cast<jlong>(Renderer::get().context().device->gpuNanos);
}

AT_EXPORT(jint, registerLayout)(JNIEnv *env
                                ,
                                jclass,
                                jlong elements, jint count, jint vertexSize
) {
    return jvm::handled(env, [&]() -> jint {
        Renderer::get().waitIdle();
        return static_cast<jint>(Renderer::get().layouts.registerFormat(pointer<const i32>(elements),
                                                                        static_cast<u32>(count),
                                                                        static_cast<u32>(vertexSize)));
    });
}

AT_EXPORT(void, draw)(JNIEnv *env, jclass, jint layout, jint mode, jlong source, jint count) {
    jvm::handled(env, [&] {
        Renderer &renderer = Renderer::get();
        u32 bytes = static_cast<u32>(count) * renderer.layouts[static_cast<u32>(layout)].stride;
        renderer.command(op::DRAW, op::Draw{static_cast<u32>(layout), mode, static_cast<u32>(count), bytes},
                         pointer<const u8>(source), bytes);
    });
}

AT_EXPORT(void, drawMesh)(JNIEnv *env, jclass, jlong mesh, jint mode) {
    jvm::handled(env, [&] {
        Renderer::get().command(op::DRAW_MESH, op::DrawMesh{static_cast<u64>(mesh), mode, 0});
    });
}

AT_EXPORT(jlong, uploadMesh)(JNIEnv *env
                             ,
                             jclass,
                             jint layout, jlong source, jint count
) {
    return jvm::handled(env, [&]() -> jlong {
        RENDERER();
        return handle(renderer.uploadMesh(static_cast<u32>(layout), pointer<const u8>(source),
                                          static_cast<u32>(count)));
    });
}

AT_EXPORT(jlong, textureCreate)(JNIEnv *env
                                ,
                                jclass) {
    return jvm::handled(env, [&] { return handle(new Texture()); });
}

AT_EXPORT(void, textureAllocate)(JNIEnv *env, jclass, jlong texture, jint width, jint height) {
    jvm::handled(env, [&] {
        if (!texture) return;
        Renderer::get().command(op::TEXTURE_ALLOCATE, op::TextureAllocate{
                                    static_cast<u64>(texture), static_cast<u32>(width), static_cast<u32>(height)
                                });
    });
}

AT_EXPORT(void, textureUpload)(JNIEnv *env, jclass, jlong texture, jint level, jint x, jint y, jint width, jint height,
                               jlong source) {
    jvm::handled(env, [&] {
        if (!texture) return;
        u32 bytes = static_cast<u32>(width) * static_cast<u32>(height) * 4;
        Renderer::get().command(op::TEXTURE_UPLOAD, op::TextureUpload{
                                    static_cast<u64>(texture), static_cast<u32>(level), x, y, static_cast<u32>(width),
                                    static_cast<u32>(height), 0
                                }, pointer<const u8>(source), bytes);
    });
}

AT_EXPORT(void, textureAllocateActive)(JNIEnv *env, jclass, jint width, jint height) {
    jvm::handled(env, [&] {
        Renderer::get().command(op::TEXTURE_ALLOCATE, op::TextureAllocate{
                                    0, static_cast<u32>(width), static_cast<u32>(height)
                                });
    });
}

AT_EXPORT(void, textureUploadActive)(JNIEnv *env, jclass, jint level, jint x, jint y, jint width, jint height,
                                     jlong source) {
    jvm::handled(env, [&] {
        u32 bytes = static_cast<u32>(width) * static_cast<u32>(height) * 4;
        Renderer::get().command(op::TEXTURE_UPLOAD, op::TextureUpload{
                                    0, static_cast<u32>(level), x, y, static_cast<u32>(width),
                                    static_cast<u32>(height), 0
                                }, pointer<const u8>(source), bytes);
    });
}

AT_EXPORT(void, textureCompanions)(JNIEnv *env, jclass, jlong texture, jlong normals, jlong specular) {
    jvm::handled(env, [&] {
        if (!Renderer::ready()) return;
        Renderer::get().command(op::TEXTURE_COMPANIONS, op::TextureCompanions{
                                    static_cast<u64>(texture), static_cast<u64>(normals), static_cast<u64>(specular)
                                });
    });
}

AT_EXPORT(void, textureDetach)(JNIEnv *env, jclass, jlong texture) {
    jvm::handled(env, [&] {
        if (!Renderer::ready()) return;
        Renderer::get().command(op::TEXTURE_DETACH, op::Handle{static_cast<u64>(texture)});
    });
}

AT_EXPORT(jint, textureWidth)(JNIEnv *env
                              ,
                              jclass,
                              jlong texture
) {
    return jvm::handled(env, [&] {
        Renderer::get().waitIdle();
        return static_cast<jint>(pointer<Texture>(texture)->width());
    });
}

AT_EXPORT(jint, textureHeight)(JNIEnv *env
                               ,
                               jclass,
                               jlong texture
) {
    return jvm::handled(env, [&] {
        Renderer::get().waitIdle();
        return static_cast<jint>(pointer<Texture>(texture)->height());
    });
}

AT_EXPORT(jlong, activeTexture)(JNIEnv *env
                                ,
                                jclass) {
    return jvm::handled(env, [&]() -> jlong {
        RENDERER();
        return handle(renderer.state.activeBoundTexture());
    });
}

AT_EXPORT(void, readTexture)(JNIEnv *env, jclass, jlong texture, jlong destination) {
    jvm::handled(env, [&] {
        RENDERER();
        renderer.read(pointer<Texture>(texture), pointer<u8>(destination));
    });
}

AT_EXPORT(jlong, readbackBegin)(JNIEnv *env, jclass, jlong texture, jint x, jint y, jint width, jint height) {
    return jvm::handled(env, [&]() -> jlong {
        if (!Renderer::ready()) return 0;
        return static_cast<jlong>(Renderer::get().readbackBegin(pointer<Texture>(texture), x, y, width, height));
    });
}

AT_EXPORT(jboolean, readbackFinish)(JNIEnv *env, jclass, jlong ticket, jint format, jint alignment, jlong destination) {
    return jvm::handled(env, [&]() -> jboolean {
        RENDERER();
        return renderer.readbackFinish(static_cast<u64>(ticket), format, alignment, pointer<u8>(destination)) ? JNI_TRUE
                                                                                                              : JNI_FALSE;
    });
}

AT_EXPORT(void, copyFromTarget)(JNIEnv *env, jclass, jint level, jint destinationX, jint destinationY, jint x, jint y,
                                jint width,
                                jint height) {
    jvm::handled(env, [&] {
        Renderer::get().command(op::COPY_FROM_TARGET, op::CopyFromTarget{
                                    static_cast<u32>(level), destinationX, destinationY, x, y,
                                    static_cast<u32>(width), static_cast<u32>(height), 0
                                });
    });
}

AT_EXPORT(void, takePicture)(JNIEnv *env, jclass, jint width, jint height, jboolean elsewhere) {
    jvm::handled(env, [&] {
        Renderer::get().command(op::COPY_FROM_TARGET, op::CopyFromTarget{0, 0, 0, 0, 0, static_cast<u32>(width),
                                                                         static_cast<u32>(height), elsewhere ? 2u : 1u});
    });
}

AT_EXPORT(jlong, framebufferCreate)(JNIEnv *env
                                    ,
                                    jclass,
                                    jint width, jint height, jboolean depth
) {
    return jvm::handled(env, [&]() -> jlong {
        RENDERER();
        return handle(renderer.createFramebuffer(static_cast<u32>(width), static_cast<u32>(height), depth));
    });
}

// luka: 16-bit float colour target, no depth
AT_EXPORT(jlong, framebufferCreateFloat)(JNIEnv *env, jclass, jint width, jint height) {
    return jvm::handled(env, [&]() -> jlong {
        RENDERER();
        return handle(renderer.createFramebuffer(static_cast<u32>(width), static_cast<u32>(height), false, true));
    });
}

AT_EXPORT(void, framebufferRelease)(JNIEnv *env, jclass, jlong framebuffer) {
    jvm::handled(env, [&] {
        if (!Renderer::ready()) return;
        Renderer::get().command(op::FRAMEBUFFER_RELEASE, op::Handle{static_cast<u64>(framebuffer)});
    });
}

AT_EXPORT(jboolean, directPossible)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&]() -> jboolean { return static_cast<jboolean>(Renderer::get().directPossible()); });
}

AT_EXPORT(jboolean, framebufferBlit)(JNIEnv *env, jclass, jlong framebuffer, jint width, jint height) {
    return jvm::handled(env, [&]() -> jboolean {
        Renderer &renderer = Renderer::get();
        if (!framebuffer || !renderer.canBlitSurface()) return static_cast<jboolean>(false);
        renderer.command(op::FRAMEBUFFER_BLIT, op::Blit{
                             static_cast<u64>(framebuffer), static_cast<u32>(width), static_cast<u32>(height)
                         });
        return static_cast<jboolean>(true);
    });
}

// luka: glBlitFramebuffer between two framebuffers (0 = the window), rectangles from OpenGL's bottom left
AT_EXPORT(void, framebufferCopy)(JNIEnv *env, jclass, jlong source, jlong destination, jint sourceX0, jint sourceY0,
                                 jint sourceX1, jint sourceY1, jint destinationX0, jint destinationY0,
                                 jint destinationX1, jint destinationY1, jboolean linear) {
    jvm::handled(env, [&] {
        op::FramebufferCopy command{
            static_cast<u64>(source), static_cast<u64>(destination), {sourceX0, sourceY0, sourceX1, sourceY1},
            {destinationX0, destinationY0, destinationX1, destinationY1}, linear ? 1u : 0u, 0
        };
        Renderer::get().command(op::FRAMEBUFFER_COPY, command);
    });
}

// luka: render scale around the world pass (Renderer::renderScaleBegin; the Java side is render/RenderScale)
AT_EXPORT(void, renderScaleBegin)(JNIEnv *env, jclass, jlong framebuffer, jint percent, jboolean nearest) {
    jvm::handled(env, [&] {
        if (!Renderer::ready()) return;
        Renderer::get().command(op::RENDER_SCALE_BEGIN, op::RenderScale{
                                    static_cast<u64>(framebuffer), static_cast<u32>(std::max(percent, 0)),
                                    nearest ? 1u : 0u
                                });
    });
}

AT_EXPORT(void, renderScaleEnd)(JNIEnv *env, jclass) {
    jvm::handled(env, [&] {
        if (!Renderer::ready()) return;
        Renderer::get().command(op::RENDER_SCALE_END, op::Flag{0, 0});
    });
}

// luka: a mod's GLSL program, already rewritten as Vulkan GLSL by GLCompat. Returns its id, or 0 with the reason
// in programLog.
static std::string programFailure;

AT_EXPORT(jint, programCreate)(JNIEnv *env, jclass, jstring vertex, jstring fragment) {
    return jvm::handled(env, [&]() -> jint {
        Renderer &renderer = Renderer::get();
        if (!renderer.context().device->bindless) {
            programFailure = "GLSL programs need a GPU with descriptor indexing";
            return 0;
        }
        programFailure.clear();
        return static_cast<jint>(renderer.context().shaders->custom().create(
            jvm::string(env, vertex), jvm::string(env, fragment), programFailure));
    });
}

AT_EXPORT(jstring, programLog)(JNIEnv *env, jclass) {
    return env->NewStringUTF(programFailure.c_str());
}

static jlongArray longs(JNIEnv *env, std::initializer_list<jlong> values) {
    jlongArray array = env->NewLongArray(static_cast<jsize>(values.size()));
    env->SetLongArrayRegion(array, 0, static_cast<jsize>(values.size()), values.begin());
    return array;
}

AT_EXPORT(jlongArray, framebufferImages)(JNIEnv *env, jclass, jlong framebuffer) {
    return jvm::handled(env, [&]() -> jlongArray {
        auto *target = pointer<Framebuffer>(framebuffer);
        if (!target || !target->color) return nullptr;
        Renderer::get().directBlocked.store(true, std::memory_order_relaxed);
        GpuImage &color = *target->color;
        return longs(env, {
                         reinterpret_cast<jlong>(color.handle), reinterpret_cast<jlong>(color.view),
                         static_cast<jlong>(color.format), static_cast<jlong>(color.width),
                         static_cast<jlong>(color.height), static_cast<jlong>(color.levels)
                     });
    });
}

AT_EXPORT(jlongArray, drawBuffers)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&]() -> jlongArray {
        Renderer &renderer = Renderer::get();
        renderer.ensureRecording();
        renderer.growWanted = true; // a shader pack draws the world several times
        FrameStream &environments = renderer.environmentStream();
        FrameStream &records = renderer.recordStream();
        FrameStream &sections = renderer.sectionStream();
        return longs(env, {
                         reinterpret_cast<jlong>(environments.handle()), static_cast<jlong>(environments.buffer->size),
                         reinterpret_cast<jlong>(records.handle()), static_cast<jlong>(records.buffer->size),
                         reinterpret_cast<jlong>(sections.handle()), static_cast<jlong>(sections.buffer->size)
                     });
    });
}

AT_EXPORT(jintArray, layoutAttributes)(JNIEnv *env, jclass, jint layout) {
    return jvm::handled(env, [&]() -> jintArray {
        const VertexLayout &value = Renderer::get().layouts[static_cast<u32>(layout)];
        std::vector<jint> data = {
            value.terrain ? 1 : 0, value.split ? 1 : 0, static_cast<jint>(value.stride), static_cast<jint>(value.attributeStride),
            value.tangents ? 1 : 0, static_cast<jint>(value.tangentOffset), static_cast<jint>(value.attributes.size())
        };
        for (const VertexAttribute &attribute: value.attributes) {
            data.push_back(static_cast<jint>(attribute.location));
            data.push_back(static_cast<jint>(attribute.binding));
            data.push_back(static_cast<jint>(attribute.format));
            data.push_back(static_cast<jint>(attribute.offset));
        }
        jintArray array = env->NewIntArray(static_cast<jsize>(data.size()));
        env->SetIntArrayRegion(array, 0, static_cast<jsize>(data.size()), data.data());
        return array;
    });
}

AT_EXPORT(jint, meshLayout)(JNIEnv *env, jclass, jlong mesh) {
    return jvm::handled(env, [&]() -> jint {
        auto *value = pointer<Mesh>(mesh);
        return value && value->layout ? static_cast<jint>(value->layout->id) : 0;
    });
}

AT_EXPORT(jint, terrainLayout)(JNIEnv *env, jclass) {
    return jvm::handled(env, [&]() -> jint {
        Renderer &renderer = Renderer::get();
        return static_cast<jint>(renderer.terrain && renderer.terrain->extendedVertices() ? renderer.layouts.extendedTerrainLayout()
                                                                                         : renderer.layouts.terrainLayout());
    });
}

AT_EXPORT(jint, textureSampling)(JNIEnv *env, jclass, jlong texture) {
    return jvm::handled(env, [&]() -> jint {
        auto *value = pointer<Texture>(texture);
        if (!value) return 0;
        return static_cast<jint>((value->linear() ? 1 : 0) | (value->mipmapped() ? 2 : 0) | (value->clampFlags() << 2));
    });
}

AT_EXPORT(jlong, textureSampler)(JNIEnv *env, jclass, jlong texture) {
    return jvm::handled(env, [&]() -> jlong {
        Renderer::get().waitIdle();
        auto *target = pointer<Texture>(texture);
        return target && target->image ? reinterpret_cast<jlong>(target->sampler()) : 0;
    });
}

AT_EXPORT(jlong, textureImageHandle)(JNIEnv *env, jclass, jlong texture) {
    return jvm::handled(env, [&]() -> jlong {
        Renderer::get().waitIdle();
        auto *target = pointer<Texture>(texture);
        return target && target->image ? reinterpret_cast<jlong>(target->sampledView()) : 0;
    });
}

AT_EXPORT(jlongArray, textureImage)(JNIEnv *env, jclass, jlong texture) {
    return jvm::handled(env, [&]() -> jlongArray {
        Renderer::get().waitIdle();
        auto *target = pointer<Texture>(texture);
        if (!target || !target->image) return nullptr;
        GpuImage &image = *target->image;
        return longs(env, {
                         reinterpret_cast<jlong>(image.handle), reinterpret_cast<jlong>(target->sampledView()),
                         static_cast<jlong>(image.format), static_cast<jlong>(image.width),
                         static_cast<jlong>(image.height), static_cast<jlong>(target->sampledLevels()),
                         static_cast<jlong>(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                     });
    });
}

AT_EXPORT(jlong, framebufferTexture)(JNIEnv *
                                     ,
                                     jclass,
                                     jlong framebuffer
) {
    return handle(&pointer<Framebuffer>(framebuffer)->texture);
}

AT_EXPORT(void, getMatrix)(JNIEnv *env, jclass, jint name, jlong destination) {
    jvm::handled(env, [&] {
        RENDERER();
        RenderState &state = renderer.state;
        const float *matrix = nullptr;
        switch (name) {
            case 0x0BA6: matrix = state.modelView.top();
                break;
            case 0x0BA7: matrix = state.projection.top();
                break;
            case 0x0BA8: matrix = state.texture(state.activeUnit).top();
                break;
            default: return;
        }
        std::memcpy(pointer<void>(destination), matrix, 64);
    });
}

AT_EXPORT(void, getViewport)(JNIEnv *env, jclass, jlong destination) {
    jvm::handled(env, [&] {
        RENDERER();
        RenderState &state = renderer.state;
        i32 values[4] = {state.viewportX, state.viewportY, state.viewportWidth, state.viewportHeight};
        std::memcpy(pointer<void>(destination), values, sizeof(values));
    });
}
