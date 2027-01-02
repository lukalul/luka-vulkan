#include "render/commands.h"

#include "core/crash.h"
#include "core/error.h"
#include "core/flags.h"
#include "core/prof.h"
#include "render/geometry.h"
#include "render/renderer.h"
#include "render/targets.h"
#include "render/texture.h"
#include "vulkan/device.h"
#include "vulkan/frame.h"
#include "terrain/terrain.h"

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <ctime>
#include <filesystem>
#include <string>

namespace {
    /*
     * luka (Intel Arc: the game exited with code 1 on joining a server and no reason
     * anywhere in the logs): the game ends at once after a render-thread failure, so the reason only reached the
     * console, which SEND LOGS did not include. It is also written as a crash report in the game folder (the working
     * directory), which SEND LOGS includes and the launcher reads to explain the crash.
     */
    void writeCrashNote(const char *what) {
        std::time_t now = std::time(nullptr);
        std::tm local{};
#ifdef _WIN32
        localtime_s(&local, &now);
#else
        localtime_r(&now, &local);
#endif
        char name[96];
        std::strftime(name, sizeof(name), "crash-reports/crash-%Y-%m-%d_%H.%M.%S-luka-renderer.txt", &local);
        std::error_code ignored;
        std::filesystem::create_directories("crash-reports", ignored);
        if (FILE *file = std::fopen(name, "w")) {
            std::fprintf(file, "---- luka Vulkan renderer crash ----\nRender thread failed: %s\n", what ? what : "?");
            std::fclose(file);
        }
    }

    const char *nativeName(at::u32 code) {
        using namespace at;
        switch (code) {
            case op::DRAW: return "draw";
            case op::DRAW_MESH: return "draw mesh";
            case op::TEXTURE_ALLOCATE: return "texture allocate";
            case op::TEXTURE_UPLOAD: return "texture upload";
            case op::TEXTURE_DETACH: return "texture detach";
            case op::COPY_FROM_TARGET: return "copy from target";
            case op::FRAMEBUFFER_RELEASE: return "framebuffer release";
            case op::FRAMEBUFFER_BLIT: return "framebuffer blit";
            case op::PRESENT: return "present";
            case op::TEXTURE_COMPANIONS: return "texture companions";
            case op::READBACK: return "readback";
            case op::FRAMEBUFFER_COPY: return "framebuffer copy";
            case op::RENDER_SCALE_BEGIN: return "render scale begin";
            case op::RENDER_SCALE_END: return "render scale end";
            case op::OVERLAY_WAIT: return "overlay wait";
            case op::OVERLAY_ATTACH: return "overlay attach";
            case op::OVERLAY_DETACH: return "overlay detach";
            default: return "native command";
        }
    }

    // Commands whose failure costs one picture or one effect: the command is skipped and the game goes on. Anything
    // else (presenting, terrain, a submission) still ends the game with a report.
    bool skippable(at::u32 code, const at::Error &error) {
        using namespace at;
        // a shader the driver died on: what it draws is missing, whatever command asked for it
        if (code != op::PRESENT && std::strncmp(error.what(), "vkCreateGraphicsPipelines", 25) == 0) return true;
        switch (code) {
            case op::DRAW:
            case op::DRAW_MESH:
            case op::TEXTURE_ALLOCATE:
            case op::TEXTURE_UPLOAD:
            case op::TEXTURE_COMPANIONS:
            case op::COPY_FROM_TARGET:
            case op::FRAMEBUFFER_BLIT:
            case op::FRAMEBUFFER_COPY:
            case op::READBACK:
            case op::OVERLAY_WAIT:
            case op::OVERLAY_ATTACH:
            case op::OVERLAY_DETACH:
                break;
            default:
                return false;
        }
        const char *what = error.what();
        for (const char *broken: {"vkQueueSubmit", "vkBeginCommandBuffer", "vkEndCommandBuffer", "vkQueuePresent",
                                  "vkWaitForFences", "vkResetFences"}) {
            if (std::strncmp(what, broken, std::strlen(broken)) == 0) return false;
        }
        return true;
    }
} // namespace

namespace at {
    void Renderer::drain() {
        waitIdle();
    }

    Renderer::Chunk Renderer::takeChunk() {
        {
            std::lock_guard guard(queueLock);
            if (!freeChunks.empty()) {
                Chunk chunk = freeChunks.back();
                freeChunks.pop_back();
                return chunk;
            }
        }
        Chunk chunk{static_cast<u8 *>(std::calloc(1, CHUNK_SIZE)), CHUNK_SIZE};
        if (!chunk.data) fail("Out of memory for a command chunk");
        return chunk;
    }

    void Renderer::recycle(const Chunk &chunk) {
        if (chunk.capacity != CHUNK_SIZE) {
            std::free(chunk.data);
            return;
        }
        store<u32>(chunk.data, 0);
        freeChunks.push_back(chunk);
    }

    void Renderer::enqueue(const Chunk &chunk) {
        {
            std::lock_guard guard(queueLock);
            queue.push_back(chunk);
        }
        queueReady.notify_one();
    }

    void Renderer::rethrow() {
        std::string message;
        {
            std::lock_guard guard(queueLock);
            message.swap(threadError);
        }
        if (!message.empty()) fail("Render thread failed: " + message);
    }

    void Renderer::threadLoop() {
        crash::threadStart("luka-render");
        while (true) {
            Chunk chunk;
            {
                prof::Scope idle(prof::IDLE);
                std::unique_lock guard(queueLock);
                queueReady.wait(guard, [this] { return stopping || !queue.empty(); });
                if (queue.empty()) return;
                chunk = queue.front();
                queue.pop_front();
                executing = true;
            }
            try {
                prof::Scope executing(prof::EXECUTE);
                executeChunk(chunk);
            } catch (const std::exception &error) {
                std::fprintf(stderr, "Render thread failed: %s\n", error.what());
                std::fflush(stderr);
                writeCrashNote(error.what());
                std::string reason = std::string("render thread failed: ") + error.what();
                crash::fatal(reason.c_str());
                std::_Exit(1);
            } catch (...) {
                std::fprintf(stderr, "Render thread failed: unknown native error\n");
                std::fflush(stderr);
                writeCrashNote("unknown native error");
                crash::fatal("render thread failed: unknown native error");
                std::_Exit(1);
            }
            {
                std::lock_guard guard(queueLock);
                executing = false;
                recycle(chunk);
            }
            queueIdle.notify_all();
        }
    }

    void Renderer::startThread() {
        if (threaded) return;
        stopping = false;
        threaded = true;
        renderThread = std::thread([this] { threadLoop(); });
    }

    void Renderer::stopThread() {
        if (!threaded) return;
        publish();
        {
            std::lock_guard guard(queueLock);
            stopping = true;
        }
        queueReady.notify_all();
        renderThread.join();
        threaded = false;
    }

    void Renderer::waitIdle() {
        publish();
        if (threaded) {
            std::unique_lock guard(queueLock);
            queueIdle.wait(guard, [this] { return (queue.empty() && !executing) || !threadError.empty(); });
        }
        rethrow();
        // whoever waits may use pictures directly: none may still be in the making
        if (sheetOpen.load()) {
            append(op::FINISH_SHEET, 0);
            waitIdle();
        }
    }

    /*
     * luka: a Reflex-style mode. Called by the game before it reads input for a frame.
     *
     * Waiting for everything to be done before a frame is started gives the least delay, but then the game and the
     * graphics card never work at the same time, and the frame rate falls by a third to more than a half when the card is
     * busy. What delays a frame most is not that overlap but the time it stands in line behind finished ones. The game waits for
     * the frame two back anyway, only later: after it has read the input. Waiting for it here, before the input, takes that time out of
     * the delay (a sixth to two fifths less with a busy card) and costs next to no frame rate.
     */
    void Renderer::latencyWait() {
        const int mode = flags::get(flags::LATENCY);
        if (mode && FRAMES > 2) {
            // frames this short (over 2,000 a second) may have one more in line: it adds next to no delay and keeps the card fed
            if (latencyShort ? frameNanos > SHORT_NANOS * 5 / 4 : frameNanos < SHORT_NANOS * 4 / 5) latencyShort = !latencyShort;
            const u32 back = FRAMES > 3 && latencyShort && threaded ? 3 : 2;
            u64 number;
            u32 slot;
            {
                std::lock_guard guard(queueLock);
                number = framesSubmitted;
                if (number <= back || framesPresented + 1 < number) return;
                slot = latencySlots[(number - back) % LATENCY_KEPT];
            }
            if (mode == 1) {
                prof::Scope timed(prof::FENCE_WAIT);
                waitFence(*contextValue->device, frames[slot]->fence, "an earlier frame (low latency)");
            }
            if (flags::get(flags::LATENCY_TRACE)) traceLatency(number, prof::now());
            return;
        }
        waitIdle();
        if (frames.empty()) return;
        {
            prof::Scope timed(prof::FENCE_WAIT);
            waitFence(*contextValue->device, frames[(frameIndex + FRAMES - 1) % FRAMES]->fence, "the last frame (low latency)");
        }
        if (flags::get(flags::LATENCY_TRACE)) traceLatency(framesSubmitted, prof::now());
    }

    // Diagnostic: a thread of its own waits for the card to be done with each frame and prints how long that took.
    void Renderer::traceLatency(u64 number, u64 started) {
        struct Entry { u64 number, started; };
        static std::mutex lock;
        static std::condition_variable ready;
        static std::deque<Entry> entries;
        static bool running = false;
        std::lock_guard guard(lock);
        entries.push_back({number, started});
        ready.notify_one();
        if (running) return;
        running = true;
        std::thread([this] {
            std::vector<u64> took;
            u64 printed = prof::now();
            while (true) {
                Entry entry{};
                {
                    std::unique_lock wait(lock);
                    ready.wait(wait, [] { return !entries.empty(); });
                    entry = entries.front();
                    entries.pop_front();
                }
                u32 slot = 0;
                bool old = false;
                {
                    std::unique_lock wait(queueLock);
                    queueIdle.wait(wait, [&] { return framesPresented > entry.number; });
                    old = framesPresented > entry.number + FRAMES - 1;
                    slot = latencySlots[entry.number % LATENCY_KEPT];
                }
                if (old) continue; // the slot is another frame's already
                vkWaitForFences(contextValue->device->handle, 1, &frames[slot]->fence, VK_TRUE, 1'000'000'000ull);
                const u64 now = prof::now();
                {
                    std::lock_guard wait(queueLock);
                    if (framesPresented > entry.number + FRAMES - 1) continue;
                }
                took.push_back(now - entry.started);
                if (now - printed < 2'000'000'000ull || took.size() < 20) continue;
                std::sort(took.begin(), took.end());
                u64 sum = 0;
                for (u64 one: took) sum += one;
                std::fprintf(stderr, "[latency] mode %d: %zu frames, start to done %.0f us, middle %.0f, slowest 1%% %.0f\n",
                             flags::get(flags::LATENCY), took.size(), static_cast<double>(sum) / static_cast<double>(took.size()) / 1000.0,
                             static_cast<double>(took[took.size() / 2]) / 1000.0, static_cast<double>(took[took.size() * 99 / 100]) / 1000.0);
                std::fflush(stderr);
                took.clear();
                printed = now;
            }
        }).detach();
    }

    void Renderer::finishFrame() {
        framesSubmitted++;
        publish();
        if (threaded) {
            std::unique_lock guard(queueLock);
            queueIdle.wait(guard, [this] {
                return framesSubmitted - framesPresented <= FRAMES_AHEAD || !threadError.empty() ||
                       (queue.empty() && !executing);
            });
        }
        rethrow();
    }

    void Renderer::executeChunk(const Chunk &chunk) {
        u32 used = load<u32>(chunk.data);
        if (used == 0) return;
        store<u32>(chunk.data, 0);
        execute(chunk.data + op::HEADER, chunk.data + op::HEADER + used);
    }

    void Renderer::publish() {
        if (pendingDedicated.data) flushDedicated();
        if (!threaded) {
            executeChunk(writing);
            return;
        }
        if (load<u32>(writing.data) == 0) return;
        enqueue(writing);
        writing = takeChunk();
        streamCellValue = static_cast<u64>(reinterpret_cast<std::uintptr_t>(writing.data));
    }

    u8 *Renderer::append(u32 code, u32 bytes) {
        u32 padded = (bytes + 3u) & ~3u;
        u32 total = 8 + padded;
        if (op::HEADER + total > writing.capacity) {
            publish();
            Chunk dedicated{static_cast<u8 *>(std::calloc(1, op::HEADER + total)), op::HEADER + total};
            if (!dedicated.data) fail("Out of memory for a command of " + std::to_string(bytes) + " bytes");
            store<u32>(dedicated.data, total);
            u8 *at = dedicated.data + op::HEADER;
            store<u32>(at, code);
            store<u32>(at + 4, padded);
            pendingDedicated = dedicated;
            return at + 8;
        }
        if (pendingDedicated.data) flushDedicated();
        u32 used = load<u32>(writing.data);
        if (op::HEADER + used + total > writing.capacity) {
            publish();
            used = 0;
        }
        u8 *at = writing.data + op::HEADER + used;
        store<u32>(at, code);
        store<u32>(at + 4, padded);
        store<u32>(writing.data, used + total);
        return at + 8;
    }

    void Renderer::flushDedicated() {
        Chunk dedicated = pendingDedicated;
        pendingDedicated = {};
        if (threaded) {
            enqueue(dedicated);
            return;
        }
        try {
            executeChunk(dedicated);
        } catch (...) {
            std::free(dedicated.data);
            throw;
        }
        std::free(dedicated.data);
    }

    bool Renderer::canBlitSurface() const {
        return presenter && presenter->blitTarget.load(std::memory_order_relaxed);
    }

    void Renderer::runNative(u32 code, const u8 *data, u32 bytes) {
        crash::opcode(code);
        try {
            executeNative(code, data, bytes);
        } catch (const VulkanError &error) {
            if (error.result == VK_ERROR_DEVICE_LOST || !skippable(code, error)) throw;
            skipNative(code, error.what());
        } catch (const Error &error) {
            if (!skippable(code, error)) throw;
            skipNative(code, error.what());
        }
        crash::opcode(0);
    }

    void Renderer::skipNative(u32 code, const char *reason) {
        // a skipped copy or allocation leaves a picture empty: mods watching skippedPictures shrink or stop their effect
        if (code != op::DRAW && code != op::DRAW_MESH && code != op::TERRAIN_DRAW) skippedPictures.fetch_add(1);
        crash::note("skipped a command", code);
        static std::atomic<u64> printed{0};
        u64 bit = 1ull << ((code - op::FIRST_NATIVE) & 63);
        if (!(printed.fetch_or(bit) & bit)) {
            std::fprintf(stderr, "[luka-vulkan] skipped a %s command (shown once): %s\n", nativeName(code), reason);
            std::fflush(stderr);
        }
    }

    /** The first corner of a small draw, to tell which one it is. */
    static std::string traceCorner(const u8 *source) {
        float at[3];
        std::memcpy(at, source, sizeof(at));
        char text[64];
        std::snprintf(text, sizeof(text), " at %.0f %.0f %.0f", at[0], at[1], at[2]);
        return text;
    }

    void Renderer::executeNative(u32 code, const u8 *data, u32 bytes) {
        int bucket = prof::NATIVE + static_cast<int>(code) - static_cast<int>(op::FIRST_NATIVE);
        prof::Scope timed(bucket >= prof::NATIVE && bucket < prof::ZONE ? bucket : prof::NATIVE);
        if (prof::enabled) {
            switch (code) {
                case op::TERRAIN_DRAW: {
                    u32 layer = load<op::Flag>(data).value & 3;
                    zone(layer == 0 ? prof::ZONE_TERRAIN : layer == 3 ? prof::ZONE_TERRAIN_TRANSLUCENT : prof::ZONE_TERRAIN_CUTOUT);
                    break;
                }
                case op::DRAW_MESH: zone(prof::ZONE_MESHES); break;
                case op::DRAW: zone(prof::ZONE_IMMEDIATE); break;
                case op::FRAMEBUFFER_BLIT:
                case op::FRAMEBUFFER_COPY:
                case op::RENDER_SCALE_END:
                case op::COPY_FROM_TARGET: zone(prof::ZONE_COPIES); break;
                case op::PRESENT: zone(prof::ZONE_PRESENT); break;
                default: break;
            }
        }
        if (flags::get(flags::TRACE_DRAWS) > 0) {
            Texture *bound = state.boundTexture(0);
            std::string at = " tex " + (bound ? std::to_string(bound->width()) + "x" + std::to_string(bound->height()) : std::string("-")) +
                             (state.blending() ? " blend" : "") + (state.depthTesting() ? "" : " nodepth");
            if (code == op::DRAW) {
                auto command = load<op::Draw>(data);
                traceDraw("draw mode " + std::to_string(command.mode) + " verts " + std::to_string(command.count) + at +
                          (command.count <= 8 ? traceCorner(data + sizeof(op::Draw)) : ""));
            } else if (code == op::DRAW_MESH) traceDraw("mesh" + at);
            else if (code == op::TERRAIN_DRAW) traceDraw("terrain layer " + std::to_string(load<op::Flag>(data).value & 3));
            else if (code == op::PRESENT) {
                traceDraw("present");
                flags::values[flags::TRACE_DRAWS].fetch_sub(1);
            } else traceDraw("other " + std::to_string(code));
        }
        if (sheet.texture && code != op::TEXTURE_UPLOAD) finishSheet();
        if (!kept.empty() && code != op::TEXTURE_UPLOAD && code != op::TEXTURE_ALLOCATE && code != op::TERRAIN_UPLOAD) sendKept();
        switch (code) {
            case op::FINISH_SHEET: break;
            case op::POSE_BEGIN:
                poseBegin(load<op::Flag>(data).value);
                break;
            case op::POSE_END: {
                auto command = load<op::PoseEnd>(data);
                poseEnd(command.which, command.good != 0);
                break;
            }
            case op::POSE_SHOW: {
                auto command = load<op::PoseShow>(data);
                poseShow(command.id, command.x, command.y, command.z, command.share);
                break;
            }
            case op::POSE_FREE:
                poseFree(load<op::Flag>(data).value);
                break;
            case op::DRAW: {
                auto command = load<op::Draw>(data);
                draw(command.layout, command.mode, data + sizeof(op::Draw), command.count);
                break;
            }
            case op::DRAW_MESH: {
                auto command = load<op::DrawMesh>(data);
                drawMesh(reinterpret_cast<Mesh *>(command.mesh), command.mode);
                break;
            }
            case op::TEXTURE_ALLOCATE: {
                auto command = load<op::TextureAllocate>(data);
                endTaken();
                Texture *target = command.texture ? reinterpret_cast<Texture *>(command.texture) : state.activeBoundTexture();
                if (!target) break;
                u32 levels = static_cast<u32>(std::max(target->maxLevel, 0)) + 1;
                allocateTexture(target, std::min(levels, 17u), command.width, command.height);
                break;
            }
            case op::TEXTURE_UPLOAD: {
                auto command = load<op::TextureUpload>(data);
                if (!command.texture) endTaken();
                Texture *target = command.texture ? reinterpret_cast<Texture *>(command.texture) : state.activeBoundTexture();
                if (!target) break;
                uploadTexture(target, command.level, command.x, command.y, command.width, command.height,
                              data + sizeof(op::TextureUpload), command.width);
                break;
            }
            case op::TEXTURE_COMPANIONS: {
                auto command = load<op::TextureCompanions>(data);
                auto *normals = reinterpret_cast<Texture *>(command.normals);
                auto *specular = reinterpret_cast<Texture *>(command.specular);
                if (command.texture) {
                    auto *texture = reinterpret_cast<Texture *>(command.texture);
                    texture->normals = normals;
                    texture->specular = specular;
                } else {
                    defaultNormals = normals;
                    defaultSpecular = specular;
                }
                recordIndex = -1;
                break;
            }
            case op::TEXTURE_DETACH:
                if (reinterpret_cast<Texture *>(load<op::Handle>(data).value) == takenAs) endTaken();
                reinterpret_cast<Texture *>(load<op::Handle>(data).value)->detach();
                break;
            case op::COPY_FROM_TARGET: {
                auto command = load<op::CopyFromTarget>(data);
                if (command.take) {
                    takePicture(command.width, command.height, command.take == 2);
                } else if (Texture *texture = state.activeBoundTexture()) {
                    copyFromTarget(texture, command.level, command.destinationX, command.destinationY, command.x,
                                   command.y, command.width, command.height);
                }
                break;
            }
            case op::FRAMEBUFFER_RELEASE:
                releaseFramebuffer(reinterpret_cast<Framebuffer *>(load<op::Handle>(data).value));
                break;
            case op::FRAMEBUFFER_BLIT: {
                auto command = load<op::Blit>(data);
                blitToSurface(reinterpret_cast<Framebuffer *>(command.framebuffer), command.width, command.height);
                break;
            }
            case op::FRAMEBUFFER_COPY: {
                auto command = load<op::FramebufferCopy>(data);
                copyFramebuffer(reinterpret_cast<Framebuffer *>(command.source),
                                reinterpret_cast<Framebuffer *>(command.destination), command.sourceRect,
                                command.destinationRect, command.linear != 0);
                break;
            }
            case op::RENDER_SCALE_BEGIN: {
                auto command = load<op::RenderScale>(data);
                renderScaleBegin(reinterpret_cast<Framebuffer *>(command.framebuffer), command.percent,
                                 command.nearest != 0);
                break;
            }
            case op::RENDER_SCALE_END:
                renderScaleEnd();
                break;
            case op::PRESENT:
                present();
                {
                    std::lock_guard guard(queueLock);
                    latencySlots[framesPresented % LATENCY_KEPT] = (frameIndex + FRAMES - 1) % FRAMES;
                    framesPresented++;
                }
                presentsFinished.fetch_add(1, std::memory_order_release);
                prof::frame();
                queueIdle.notify_all();
                break;
            case op::SET_VSYNC:
                setVsync(load<op::Flag>(data).value != 0);
                break;
            case op::BEGIN_CAPTURE:
                beginCapture();
                break;
            case op::END_CAPTURE:
                endCapture();
                break;
            case op::TERRAIN_SETUP: {
                auto command = load<op::TerrainSetup>(data);
                terrain::SetupParameters parameters{
                    .x = command.x, .y = command.y, .z = command.z, .eyeHeight = command.eyeHeight,
                    .frame = command.frame, .lookFace = command.lookFace, .smartCull = (command.flags & 1) != 0,
                    .spectator = (command.flags & 2) != 0, .cameraInOpaque = (command.flags & 4) != 0,
                    .frustumCull = (command.flags & 8) == 0
                };
                terrain->setup(parameters);
                terrain->publish(command.scheduleCap);
                break;
            }
            case op::TERRAIN_MARK_DIRTY: {
                auto command = load<op::TerrainBox>(data);
                terrain->markDirty(command.minX, command.minY, command.minZ, command.maxX, command.maxY, command.maxZ,
                                   command.important != 0, command.sequence);
                break;
            }
            case op::TERRAIN_ABORT: {
                auto command = load<op::TerrainAbort>(data);
                terrain->abort(command.x, command.y, command.z, command.version);
                break;
            }
            case op::TERRAIN_UPLOAD: {
                auto command = load<op::TerrainUpload>(data);
                terrain->upload(command.budget, command.nanos);
                break;
            }
            case op::TERRAIN_SORT:
                terrain->sortTranslucent(load<op::Flag>(data).value);
                break;
            case op::IRIS_DRAW_STATE: {
                auto command = load<op::Flag>(data);
                flushBatch();
                irisRenderStage = static_cast<i32>(command.value);
                bool fogOff = (command.pad & 1) != 0;
                bool fogDisabled = (command.pad & 2) != 0;
                if (fogDisabled != irisFogDisabled) state.dirty |= RenderState::ENVIRONMENT;
                irisFogOff = fogOff;
                irisFogDisabled = fogDisabled;
                break;
            }
            case op::READBACK: {
                auto command = load<op::Readback>(data);
                recordReadback(command.ticket, reinterpret_cast<const Texture *>(command.texture), command.x, command.y,
                               command.width, command.height);
                break;
            }
            case op::TERRAIN_SHADOW_VIEW: {
                auto command = load<op::TerrainShadowView>(data);
                flushBatch();
                if (terrain) terrain->beginShadowView(command.camera[0], command.camera[1], command.camera[2], command.culling);
                break;
            }
            case op::TERRAIN_SHADOW_VIEW_END:
                flushBatch();
                if (terrain) terrain->endShadowView();
                break;
            case op::TERRAIN_DRAW: {
                u32 layer = load<op::Flag>(data).value & 3;
                terrain->setDrawn(layer, terrain->draw(layer));
                break;
            }
            case op::OVERLAY_WAIT: {
                auto command = load<op::OverlayWait>(data);
                pendingOverlayWaits.push_back(reinterpret_cast<VkSemaphore>(static_cast<std::uintptr_t>(command.semaphore)));
                break;
            }
            case op::OVERLAY_ATTACH: {
                auto command = load<op::OverlayAttach>(data);
                auto *texture = reinterpret_cast<Texture *>(command.texture);
                auto *image = reinterpret_cast<GpuImage *>(command.image);
                if (texture && image) texture->attach(image, false);
                break;
            }
            case op::OVERLAY_DETACH: {
                auto command = load<op::OverlayDetach>(data);
                auto *texture = reinterpret_cast<Texture *>(command.texture);
                VkSemaphore semaphore = reinterpret_cast<VkSemaphore>(static_cast<std::uintptr_t>(command.semaphore));
                if (semaphore) {
                    std::erase(pendingOverlayWaits, semaphore);
                    VkDevice device = contextValue->device->handle;
                    defer([device, semaphore] { vkDestroySemaphore(device, semaphore, nullptr); });
                }
                if (texture) texture->detach();
                break;
            }
            default:
                fail("Corrupt command stream, native opcode " + std::to_string(code) + " with " +
                     std::to_string(bytes) + " bytes");
        }
    }

    void Renderer::execute(const u8 *cursor, const u8 *end) {
        RenderState &s = state;
        auto i = [&](int slot) { return load<i32>(cursor + 4 + slot * 4); };
        auto f = [&](int slot) { return load<float>(cursor + 4 + slot * 4); };
        auto p = [&](int slot) { return load<u64>(cursor + 4 + slot * 4); };
        while (cursor < end) {
            u32 code = load<u32>(cursor);
            u32 slots = 0;
            switch (code) {
                case op::ENABLE: s.setCapability(i(0), true);
                    slots = 1;
                    break;
                case op::DISABLE: s.setCapability(i(0), false);
                    slots = 1;
                    break;
                case op::ALPHA_FUNC: s.alphaFunction(i(0), f(1));
                    slots = 2;
                    break;
                case op::COLOR_MATERIAL: s.colorMaterial(i(0));
                    slots = 1;
                    break;
                case op::DEPTH_FUNC: s.depthFunction(i(0));
                    slots = 1;
                    break;
                case op::DEPTH_MASK: s.depthMask(i(0) != 0);
                    slots = 1;
                    break;
                case op::BLEND_FUNC: s.blendFunction(i(0), i(1), i(2), i(3));
                    slots = 4;
                    break;
                case op::FOG_MODE: s.fogMode(i(0));
                    slots = 1;
                    break;
                case op::FOG_DENSITY: s.fogDensity(f(0));
                    slots = 1;
                    break;
                case op::FOG_START: s.fogStart(f(0));
                    slots = 1;
                    break;
                case op::FOG_END: s.fogEnd(f(0));
                    slots = 1;
                    break;
                case op::FOG_COLOR: s.fogColor(f(0), f(1), f(2), f(3));
                    slots = 4;
                    break;
                case op::FOG_RADIAL: s.fogRadial(i(0) != 0);
                    slots = 1;
                    break;
                case op::CULL_FACE: s.cullFace(i(0));
                    slots = 1;
                    break;
                case op::POLYGON_OFFSET: s.polygonOffset(f(0), f(1));
                    slots = 2;
                    break;
                case op::LOGIC_OP: s.logicOp(i(0));
                    slots = 1;
                    break;
                case op::COLOR_MASK: s.colorMask(static_cast<u32>(i(0)));
                    slots = 1;
                    break;
                case op::TEXGEN_MODE: s.texGenMode(i(0), i(1));
                    slots = 2;
                    break;
                case op::TEXGEN_PLANE: s.texGenPlane(i(0), i(1), f(2), f(3), f(4), f(5));
                    slots = 6;
                    break;
                case op::ACTIVE_TEXTURE: s.activeTexture(i(0));
                    slots = 1;
                    break;
                case op::BIND_TEXTURE:
                    if (direct && reinterpret_cast<Texture *>(p(0)) == &direct->texture) directResolve();
                    s.bindTexture(takenAs && reinterpret_cast<Texture *>(p(0)) == takenAs ? &takenFrom->texture
                                                                                        : reinterpret_cast<Texture *>(p(0)));
                    slots = 2;
                    break;
                case op::SHADE_MODEL: s.shadeModel(i(0));
                    slots = 1;
                    break;
                case op::VIEWPORT: s.viewport(i(0), i(1), i(2), i(3));
                    slots = 4;
                    break;
                case op::SCISSOR: s.scissor(i(0), i(1), i(2), i(3));
                    slots = 4;
                    break;
                case op::BLEND_EQUATION: s.blendEquation(i(0) != 0);
                    slots = 1;
                    break;
                case op::PROGRAM: s.program(i(0));
                    slots = 1;
                    break;
                case op::PROGRAM_PARAMETERS: s.programParameters(f(0), f(1), f(2));
                    slots = 3;
                    break;
                case op::CUSTOM_PROGRAM: s.customProgram(static_cast<u32>(i(0)));
                    slots = 1;
                    break;
                case op::PROGRAM_DATA: {
                    auto count = static_cast<u32>(i(0));
                    s.programData(reinterpret_cast<const u32 *>(cursor + 8), count);
                    slots = 1 + count;
                    break;
                }
                case op::LINE_WIDTH: s.lineWidth(f(0));
                    slots = 1;
                    break;
                case op::CLEAR_COLOR: s.clearColor(f(0), f(1), f(2), f(3));
                    slots = 4;
                    break;
                case op::CLEAR_DEPTH: s.clearDepth(f(0));
                    slots = 1;
                    break;
                case op::COLOR: s.color(f(0), f(1), f(2), f(3));
                    slots = 4;
                    break;
                case op::NORMAL: s.normal(f(0), f(1), f(2));
                    slots = 3;
                    break;
                case op::TEXCOORD: s.texCoord(i(0), f(1), f(2));
                    slots = 3;
                    break;
                case op::OVERLAY: s.overlay(f(0), f(1), f(2), f(3));
                    slots = 4;
                    break;
                case op::CLEAR_OVERLAY: s.clearOverlay();
                    break;
                case op::PUSH_ATTRIB: s.pushAttributes();
                    break;
                case op::POP_ATTRIB: s.popAttributes();
                    break;
                case op::MATRIX_MODE: s.matrixMode(i(0));
                    slots = 1;
                    break;
                case op::LOAD_IDENTITY:
                    s.current().identity();
                    s.transformChanged();
                    break;
                case op::PUSH_MATRIX: s.current().push();
                    break;
                case op::POP_MATRIX:
                    if (s.current().pop()) s.transformChanged();
                    break;
                case op::ORTHO:
                    mat4::ortho(s.current().top(), f(0), f(1), f(2), f(3), f(4), f(5));
                    s.transformChanged();
                    slots = 6;
                    break;
                case op::ROTATE:
                    mat4::rotate(s.current().top(), f(0), f(1), f(2), f(3));
                    s.transformChanged();
                    slots = 4;
                    break;
                case op::PART_TRANSFORM:
                    mat4::partTransform(s.modelView.top(), f(0), f(1), f(2), f(3), f(4), f(5));
                    s.transformChanged();
                    slots = 6;
                    break;
                case op::SCALE:
                    mat4::scale(s.current().top(), f(0), f(1), f(2));
                    s.transformChanged();
                    slots = 3;
                    break;
                case op::TRANSLATE:
                    mat4::translate(s.current().top(), f(0), f(1), f(2));
                    s.transformChanged();
                    slots = 3;
                    break;
                case op::MULT_MATRIX: {
                    float matrix[16];
                    std::memcpy(matrix, cursor + 4, 64);
                    mat4::multiply(s.current().top(), matrix);
                    s.transformChanged();
                    slots = 16;
                    break;
                }
                case op::PERSPECTIVE:
                    mat4::perspective(s.current().top(), f(0), f(1), f(2), f(3));
                    s.transformChanged();
                    slots = 4;
                    break;
                case op::LIGHT: s.light(i(0), i(1), f(2), f(3), f(4), f(5));
                    slots = 6;
                    break;
                case op::LIGHT_MODEL_AMBIENT: s.lightModelAmbient(f(0), f(1), f(2), f(3));
                    slots = 4;
                    break;
                case op::TEXTURE_PARAMETER: {
                    Texture *texture = s.activeBoundTexture();
                    if (texture && texture->parameter(i(0), f(1))) s.texturesChanged();
                    slots = 2;
                    break;
                }
                case op::CLEAR: if (flags::get(flags::TRACE_DRAWS) > 0) traceDraw("clear " + std::to_string(i(0)));
                    clear(i(0));
                    slots = 1;
                    break;
                case op::BIND_FRAMEBUFFER: {
                    if (auto *framebuffer = reinterpret_cast<Framebuffer *>(p(0))) bindTarget(framebuffer);
                    else bindSurface();
                    slots = 2;
                    break;
                }
                case op::RELEASE_MESH: releaseMesh(reinterpret_cast<Mesh *>(p(0)));
                    slots = 2;
                    break;
                case op::DRAW_IDS: s.drawIds(i(0), i(1), i(2));
                    slots = 3;
                    break;
                default:
                    if (code >= op::FIRST_NATIVE) {
                        u32 bytes = load<u32>(cursor + 4);
                        runNative(code, cursor + 8, bytes);
                        slots = 1 + bytes / 4;
                        break;
                    }
                    fail("Corrupt command stream, opcode " + std::to_string(code));
            }
            cursor += 4 + slots * 4;
        }
    }
} // namespace at
