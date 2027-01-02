#pragma once

#include <cstdlib>

#include "core/flags.h"
#include "core/common.h"
#include "core/vk.h"
#include "render/blocks.h"
#include "render/poses.h"
#include "render/primitives.h"
#include "render/state.h"
#include "render/vertex_layout.h"
#include "vulkan/presenter.h"

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <functional>
#include <mutex>
#include <thread>
#include <memory>
#include <string>
#include <unordered_set>
#include <vector>

namespace at {
    class Instance;
    class Device;
    class MemoryAllocator;
    class ShaderLibrary;
    class Pipelines;
    class Samplers;
    class TextureTable;
    class GeometryArena;
    class FrameResources;
    class FrameStream;
    class GpuBuffer;
    class GpuImage;
    class RenderPassType;
    class Swapchain;
    class DrawTarget;
    class Framebuffer;
    class SurfaceTarget;

    namespace terrain {
        class Terrain;
    }

    struct Mesh;
    struct GeometryPool;

    struct Context {
        std::unique_ptr<Device> device;
        std::unique_ptr<MemoryAllocator> allocator;
        std::unique_ptr<ShaderLibrary> shaders;
        std::unique_ptr<Pipelines> pipelines;
        std::unique_ptr<Samplers> samplers;
        std::unique_ptr<TextureTable> textures;
        std::unique_ptr<GeometryArena> geometry;

        Context();

        ~Context();
    };

    using WindowSizeFunction = bool (*)(void *window, int *width, int *height);

    struct WindowSystem {
        void *window;

        const char *const* (*getInstanceExtensions)(u32 *count);

        bool (*createSurface)(void *window, VkInstance instance, const VkAllocationCallbacks *allocator,
                              VkSurfaceKHR *surface);

        void (*destroySurface)(VkInstance instance, VkSurfaceKHR surface, const VkAllocationCallbacks *allocator);

        PFN_vkGetInstanceProcAddr (*getInstanceProcAddr)();

        WindowSizeFunction windowSize;
        void *nativeWindow;
    };

    class Renderer {
    public:
        // Frames the CPU may have recorded and not yet seen finished by the GPU. luka: three, so a fast game is not
        // held up by the GPU finishing the frame two back (7 to 12 % more frames while flying). See
        // LOW_DELAY_NANOS for when the third one is not used. ASTATINE_FRAMES=2 is the old behaviour.
        // A fourth keeps the GPU fed above some 2,000 frames a second (+6 % at 1080p); see SHORT_NANOS.
        static inline const u32 FRAMES = [] {
            const char *value = std::getenv("ASTATINE_FRAMES");
            unsigned long frames = value ? std::strtoul(value, nullptr, 10) : 4;
            return static_cast<u32>(frames < 2 ? 2 : frames > 4 ? 4 : frames);
        }();
        static constexpr u64 STREAM_SIZE = 32ull << 20;
        static constexpr u64 RECORDS_PER_FRAME = 1ull << 16;
        static constexpr u64 ENVIRONMENTS_PER_FRAME = 1ull << 13;
        static constexpr u64 SECTIONS_PER_FRAME = 1ull << 19;
        static constexpr u32 MAX_QUADS = 1u << 16;
        static constexpr u32 BATCH_SIZE = 4096;
        static constexpr u32 INDIRECT_STRIDE = 20;

        static Renderer &get() { return *instance; }
        static bool ready() { return instance != nullptr; }

        // luka: see Native.setReplayRendering
        void setReplayRendering(bool on) {
            replayRendering.store(on, std::memory_order_relaxed);
            directKeepNanos.store(on ? 0 : directKeepDefault);
        }

        static const Instance &vulkan();

        static void initialize(const WindowSystem &system, bool validation, std::string cacheFile);

        static void initializeSteps(const WindowSystem &system, bool validation, std::string cacheFile);

        static void shutdown();

        Renderer(VkSurfaceKHR surfaceHandle, const WindowSystem &system, std::string cacheFile);

        ~Renderer();

        Context &context() const { return *contextValue; }

        void defer(std::function<void()> release);

        void track(class Texture *texture);

        // luka: readies a tracked picture now, because it is about to lose its image (see finishSetup)
        void settle(class Texture *texture);

        void trackDepth(GpuImage *image);

        void clear(i32 mask);

        void draw(u32 layout, i32 mode, const u8 *source, u32 count);

        void drawMesh(const Mesh *mesh, i32 mode);

        Mesh *uploadMesh(u32 layout, const u8 *source, u32 count);

        void releaseMesh(Mesh *mesh);

        void allocateTexture(Texture *texture, u32 levels, u32 width, u32 height);

        // runs one native command; a failure that costs only a picture or an effect skips the command (skipNative)
        void runNative(u32 code, const u8 *data, u32 bytes);

        void skipNative(u32 code, const char *reason);

        // leaves a picture that could not be made empty, counts it in skippedPictures and prints the reason
        void skipPicture(Texture *texture, u32 width, u32 height, const char *reason);

        /** luka: pictures that could not be made (the PC ran out of memory) and were skipped instead of crashing. */
        std::atomic<u32> skippedPictures{0};

        void uploadTexture(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source,
                           u32 rowLength);

        /*
         * luka: a new picture that is filled in small pieces (the block sheet: one piece per block picture and mip
         * level, over ten thousand with connected textures) is put together in memory first and then sent in a few big
         * copies. Sent piece by piece, Qualcomm's driver needs seconds and then fails (vkEndCommandBuffer VkResult -1,
         * or an access violation inside it). Only for a picture nothing was written to yet; any other command sends it.
         */
        struct Sheet {
            struct Free { void operator()(u8 *at) const { std::free(at); } };

            Texture *texture = nullptr;
            GpuImage *image = nullptr;
            std::unique_ptr<u8, Free> pixels;
            u64 offsets[17] = {};
            u32 top[17] = {}, bottom[17] = {}; // the rows written so far
            u32 pieces = 0;
            u64 bytes = 0;
            std::vector<u8> changed[17];       // a kept sheet: the cells written since it was last sent
            bool waiting = false;              // any of them set
        };

        bool addToSheet(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source);

        void finishSheet();

        void dropSheet(const Texture *texture) {
            if (sheet.texture == texture) { sheet = {}; sheetOpen.store(false); }
            std::erase_if(kept, [texture](const Sheet &one) { return one.texture == texture; });
        }

        /*
         * luka: moving block pictures are written again on every game tick, one small copy per picture and mip level,
         * and a frame after a long wait runs ten ticks: with a pack whose connected textures move that is again
         * thousands of copies, which the same driver does not survive. There a sheet stays in memory after it was sent,
         * later pieces go into that copy, and what changed is sent in squares of SHEET_CELL before the next command
         * that can use the picture. WHOLE_SHEETS: 1 = kept on Qualcomm only, 2 = kept everywhere.
         */
        bool keepsSheets() const;

        bool addToKept(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source);

        void sendKept();

        struct SheetPart {
            u32 level, x, y, width, height;
        };

        void copyParts(const Sheet &from, const std::vector<SheetPart> &parts);

        static void writeSheet(Sheet &into, u32 level, i32 x, i32 y, u32 width, u32 height, const u8 *source);

        void copyFromTarget(Texture *texture, u32 level, i32 destinationX, i32 destinationY, i32 x, i32 y, u32 width,
                            u32 height);

        void read(const Texture *texture, u8 *destination);

        // Asynchronous read-back: begin queues a copy into the command stream and returns a ticket; finish waits only for
        // that copy and converts the pixels to a GL format. Both are called from the game thread.
        u64 readbackBegin(const Texture *texture, i32 x, i32 y, i32 width, i32 height);

        bool readbackFinish(u64 ticket, i32 format, i32 alignment, u8 *destination);

        void recordReadback(u64 ticket, const Texture *texture, i32 x, i32 y, i32 width, i32 height);

        Framebuffer *createFramebuffer(u32 width, u32 height, bool depth, bool floating = false);

        void releaseFramebuffer(Framebuffer *framebuffer);

        void bindTarget(DrawTarget *next);

        void bindSurface();

        void present();

        bool blitToSurface(Framebuffer *source, u32 width, u32 height);

        // luka: glBlitFramebuffer; null is the window, rectangles are x0, y0, x1, y1 from the bottom left
        void copyFramebuffer(Framebuffer *source, Framebuffer *destination, const i32 (&sourceRect)[4],
                             const i32 (&destinationRect)[4], bool linear);

        // luka: render scale. Between these two the game's main picture is drawn into a picture of percent
        // of its size, which renderScaleEnd stretches over it; see renderer.cpp
        void renderScaleBegin(Framebuffer *picture, u32 percent, bool nearest);

        void renderScaleEnd();

        void flush();

        // luka (2026-12-02): sends what the frame has so far before the window image is first needed (see .cpp)
        void splitSubmit();
        bool splitAllowed = true;

        void setVsync(bool enabled) const;

        void drain();

        void publish();

        void waitIdle();
        // luka: low-latency mode, see commands.cpp
        void latencyWait();
        void traceLatency(u64 number, u64 started);

        void beginCapture();

        void endCapture();

        void finishFrame();

        void startThread();

        void stopThread();

        std::mutex texturesLock;

        u8 *append(u32 code, u32 bytes);

        template<typename T>
        void command(u32 code, const T &header, const void *extra = nullptr, u32 extraBytes = 0) {
            u8 *at = append(code, static_cast<u32>(sizeof(T)) + extraBytes);
            std::memcpy(at, &header, sizeof(T));
            if (extraBytes) std::memcpy(at + sizeof(T), extra, extraBytes);
        }

        u8 *streamCell() { return reinterpret_cast<u8 *>(&streamCellValue); }

        [[nodiscard]] bool canBlitSurface() const;

        bool prepare(u64 bytes, u64 sectionBytes = 0);

        // luka: room in this frame's rings now, so a draw issued right after does not flush mid-way (see Terrain::reserveDraw)
        void reserveRoom(u64 bytes, u64 sectionBytes) { reserve(bytes, sectionBytes); }

        bool bindState(const VertexLayout &layout, u32 topology);

        u32 record();

        void flushBatch();

        void bindQuadIndices(bool flat);

        void bindIndexBuffer(VkBuffer buffer) { bindIndices(buffer, 0); }

        void setVertexBuffers(VkBuffer first, u64 firstOffset, VkBuffer second, u64 secondOffset);

        u8 *stage(u64 bytes, VkBuffer &buffer, u64 &offset);

        VkCommandBuffer setupCommands();

        VkCommandBuffer transferCommands();

        void markSetupTransfers() { setupTransfers = true; }
        VkCommandBuffer commands() const { return main; }

        u64 submitCount() const { return submissions; } // luka
        bool growWanted = false;  // give the draw tables their full size before the next frame
        FrameStream &sectionStream() const { return *sections; }
        FrameStream &recordStream() const { return *records; }
        FrameStream &environmentStream() const { return *environments; }
        [[nodiscard]] u32 currentFrame() const { return frameIndex; }
        RenderPassType &offscreenPass(bool depth) const { return depth ? *offscreenDepthPass : *offscreenColorPass; }

        void endCurrentPass() {
            ensureRecording();
            endPass();
        }

        void bindFramebufferTarget(Framebuffer *framebuffer);
        void holdSurfaceClear();
        void restoreSurfaceClear();
        void switchTarget(DrawTarget *next);
        void updateDirect(bool shown);
        void directResolve();
        void directCopyBack();

        void takePicture(u32 width, u32 height, bool elsewhere);

        void endTaken();

        void forgetBindings();

        [[nodiscard]] u64 presentedFrames() {
            std::lock_guard guard(queueLock);
            return framesPresented;
        }

        // luka: presents the game thread asked for and presents the render thread finished (overlay image reuse)
        std::atomic<u64> presentsAsked{0};
        std::atomic<u64> presentsFinished{0};

        // luka: moves freshly attached overlay images from UNDEFINED to the layout the renderer samples in
        void transitionOverlayImages(GpuImage *const *images, u32 count);


        i32 terrainLayer = -1;
        // luka: set by Terrain::draw around bindState while it draws the greedy-meshed solid layer (key::TERRAIN_GREEDY)
        bool terrainGreedy = false;
        bool externalPass = false;
        // luka: re-opens a shader pack's (external) render pass on a fresh command buffer, keeping what it drew. Set while
        // such a pass is open. A mid-frame submit (flush(): the upload stream ran full, which replay renders do as they
        // draw the world once per subframe) ends the pass first and calls this after recording starts again.
        std::function<void(VkCommandBuffer)> externalResume;
        const char *submitWhy = "?"; // luka: debug, who submitted
        FrameStream &dataStream() const { return *stream; }
        DrawTarget &currentTarget() const { return *target; }

        void ensureRecording();

        static void replaceBarrier(VkCommandBuffer commands, VkImage image);

        static void imageBarrier(VkCommandBuffer commands, VkImage image, VkImageAspectFlags aspect, u32 levels,
                                 VkImageLayout oldLayout,
                                 VkImageLayout newLayout);

        RenderState state;
        VertexLayouts layouts;
        std::unordered_set<class Texture *> textures;
        std::unordered_set<Framebuffer *> framebuffers;
        u64 serial = 0;
        std::unique_ptr<terrain::Terrain> terrain;

    private:
        static constexpr u32 CLEAR_COLOR = 1;
        static constexpr u32 CLEAR_DEPTH = 2;
        static constexpr u32 CHUNK_SIZE = 4u << 20;

        static Renderer *instance;

        void beginRecording();

        void submit(const SubmitSync &sync);

        void finishSetup();

        void reserve(u64 bytes, u64 sectionBytes = 0);

        bool beginPass();

        void endPass();

        void clearAttachments(u32 attachments) const;

        void clearMasked();

        u64 writeIndices(u64 bytes) const;

        void resolveTextures();

        i32 allocateEnvironment(EnvironmentBlock *&block, u32 extraBlocks = 0);

        // luka: the blocks a mod's GLSL program needs behind its environment block (writeProgramData)
        [[nodiscard]] u32 programBlocks() const;

        void writeProgramData(EnvironmentBlock *block, bool flipY);

        // What has to be set before a captured draw; draws with the same one can go out together.
        struct PacketState {
            VkPipeline pipeline;
            VkBuffer buffers[2];
            u64 offsets[2];
            u32 dynamic;
            bool flat;

            bool operator==(const PacketState &) const = default;
        };

        struct Packet {
            u32 state; // in packetStates
            u32 indexCount;
            u32 vertexOffset;
            u32 record;
            bool ordered;
            bool addsLight; // ordered, but only adds to the picture: a run of these gives the same picture in any order
        };

        struct DynamicState {
            VkViewport viewport;
            VkRect2D scissor;
            float lineWidth;
            float biasUnits;
            float biasFactor;
        };

        void capture(const VertexLayout &layout, u32 topology, VkBuffer first, u64 firstOffset, VkBuffer second,
                     u64 secondOffset, u32 firstVertex, u32 vertices, bool flat);

        DynamicState currentDynamicState() const;

        void emitPackets();

        void submitBatch();

        bool capturing = false;
        bool emitting = false;
        std::vector<Packet> packets;
        std::vector<DynamicState> dynamicStates;
        std::vector<u32> packetOrder;
        std::vector<PacketState> packetStates;

        // the last captured draw's state, for a draw that changed nothing but the matrix (nearly every part of a player)
        struct LastCapture {
            bool valid = false;
            const void *target = nullptr;
            u32 layoutId = 0, topology = 0;
            VkBuffer first = VK_NULL_HANDLE, second = VK_NULL_HANDLE;
            u64 firstOffset = 0, secondOffset = 0;
            bool flat = false;
            u64 pipelineState = 0;
            bool ordered = false, addsLight = false;
        };

        LastCapture lastCapture;

        // Whether a draw keeps its place among the others, and whether it only adds light.
        static void drawOrder(u64 pipelineState, bool &ordered, bool &addsLight);

        Poses poses;

        void poseBegin(u32 id);
        void poseDraw(Mesh *mesh, u32 topology, u32 vertices, bool flat);
        void poseEnd(i32 which, bool good);
        void poseShow(u32 id, float x, float y, float z, float share);
        void poseFree(u32 id);
        void poseLeaveTable(Poses::Body &body);
        bool poseEnterTable(Poses::Body &body);
        void poseTableLost();
        void poseForget(const Texture *texture);
        u32 posePacketState(u32 index);
        u32 lastPacketState = 0;
        std::vector<u32> stateStarts;  // scratch of groupByState
        std::vector<u32> stateSorted;

        // Puts packetOrder from this place on into groups of the same state, each group in the order it was.
        void groupByState(size_t from);

        [[nodiscard]] VkRect2D currentScissor() const;

        [[nodiscard]] VkViewport currentViewport() const;

        // luka: render scale (renderScaleBegin). scaleSource is the game's main picture while the world is being drawn
        // into scaleTarget instead, null otherwise; scaleTarget lives on while the scale stays below or above 100 %.
        Framebuffer *scaleSource = nullptr;
        Framebuffer *scaleTarget = nullptr;
        std::chrono::steady_clock::time_point scaleRetryAt{};

        void scaleResize(u32 width, u32 height);
        bool scaleNearest = false;

        void bindPipeline(VkPipeline pipeline);

        void bindFixedSets();


        void useFixedSets();

        bool fixedSetsBound = true;

        void bindMesh(const GeometryPool *pool);

        void bindIndices(VkBuffer buffer, u64 offset);

        void issue(u32 record, u32 firstVertex, VkBuffer indexBuffer, u64 indexOffset);

        static constexpr u32 SHEET_PIXELS = 512 * 512;       // smaller pictures are sent as they come
        static constexpr u64 SHEET_BYTES = 256ull << 20;     // larger ones too: they would need too much memory
        static constexpr u64 SHEET_STRIP = 4ull << 20;
        static constexpr u32 PIECES_PER_SUBMIT = 1024;       // uploads put into one submission before it is sent
        Sheet sheet;                                         // render thread only
        std::atomic<bool> sheetOpen{false};
        static constexpr u32 SHEET_CELL = 256;
        std::vector<Sheet> kept;                             // render thread only
        u32 setupCopies = 0, mainCopies = 0;                 // picture copies in the open command buffers

        void endCommands(VkCommandBuffer commands, u32 which);

        void noteCopies();
        u32 piecesRecorded = 0;

        void copyStaged(Texture *texture, u32 level, i32 x, i32 y, u32 width, u32 height, VkBuffer buffer, u64 offset);

        void copyFromSurface(const GpuImage *image, u32 level, i32 destinationX, i32 destinationY, i32 x, i32 y, u32 width,
                             u32 height) const;

        void uploadQuadIndices();

        void createFrameSet();
        void writeFrameSet();
        void createTables(bool full);
        void growTables();
        bool smallTables = false; // some of the draw tables have the small size

        void writeEnvironment(EnvironmentBlock *block, bool flipY);

        void writeRecord(DrawRecord *drawRecord, u32 flags, i32 texture0, i32 texture1);

        void execute(const u8 *cursor, const u8 *end);

        std::unique_ptr<Context> contextValue;
        std::unique_ptr<RenderPassType> offscreenDepthPass;
        std::unique_ptr<RenderPassType> offscreenColorPass;
        std::unique_ptr<RenderPassType> offscreenFloatPass;
        std::unique_ptr<RenderPassType> surfacePass;
        std::unique_ptr<Presenter> presenter;
        std::unique_ptr<SurfaceTarget> surface;
        std::vector<std::unique_ptr<FrameResources> > frames;
        std::unique_ptr<FrameStream> stream;
        std::unique_ptr<FrameStream> records;
        std::unique_ptr<FrameStream> sections;
        std::unique_ptr<FrameStream> environments;
        std::unique_ptr<GpuBuffer> quadIndices;
        std::unique_ptr<class Texture> fallback;
        class Texture *defaultNormals = nullptr;
        class Texture *defaultSpecular = nullptr;

        i32 companionHandle(class Texture *companion, class Texture *fallbackCompanion);
        struct Chunk {
            u8 *data = nullptr;
            u32 capacity = 0;
        };

        void executeChunk(const Chunk &chunk);

        void flushDedicated();

        void enqueue(const Chunk &chunk);

        Chunk takeChunk();

        void recycle(const Chunk &chunk);

        void threadLoop();

        void rethrow();

        void executeNative(u32 code, const u8 *data, u32 bytes);

        Chunk writing;
        Chunk pendingDedicated;
        u64 streamCellValue = 0;

        static constexpr u64 FRAMES_AHEAD = 1;
        std::mutex queueLock;
        std::condition_variable queueReady;
        std::condition_variable queueIdle;
        std::deque<Chunk> queue;
        std::vector<Chunk> freeChunks;
        bool executing = false;
        bool stopping = false;
        bool threaded = false;
        u64 framesSubmitted = 0;
        u64 framesPresented = 0;
        // luka: low-latency mode, see commands.cpp
        static constexpr u32 LATENCY_KEPT = 8;
        u32 latencySlots[LATENCY_KEPT] = {};       // which frame slot the last frames used; under queueLock
        bool latencyShort = false;                 // game thread: frames are short enough for one more in line
        std::string threadError;
        std::thread renderThread;

        FrameResources *frame = nullptr;
        VkCommandBuffer setup = VK_NULL_HANDLE;
        VkCommandBuffer main = VK_NULL_HANDLE;
        DrawTarget *target = nullptr;
        VkDescriptorPool framePool = VK_NULL_HANDLE;
        VkDescriptorSet frameSet = VK_NULL_HANDLE;
        u32 frameIndex = 0;
        bool firstFramePresented = false;
        // luka: a frame further in flight is a frame of extra delay when the GPU is the slow side. While frames take
        // longer than this, only two are allowed in flight (the frame two back is waited for).
        static constexpr u64 LOW_DELAY_NANOS = 1'000'000;
        // and only three while they take longer than this: the fourth is for frames so short that it adds no delay to speak of
        static constexpr u64 SHORT_NANOS = 500'000;
        // luka (2026-12-05): below this frame time a frame whose window image is not free yet is drawn but not shown
        // (Swapchain::acquireOrDefer); the next frame, at most this much later and newer, is shown instead
        static constexpr u64 PRESENT_DEFER_NANOS = 1'000'000;
        // and never once nothing was shown for this long: then the frame waits for its image, as before
        static constexpr u64 MAX_UNSHOWN_NANOS = 2'000'000;
        // luka: whether PRESENT_GAP_US applies now: frames faster than the gap, outside VSync and replay rendering
        [[nodiscard]] bool presentGapActive() const;
        // luka: a wait for the screen alone (GPU idle) longer than this means it takes images only at its refresh:
        // frames in between go unshown instead of waiting, for SCREEN_HOLD_FRAMES frames, then it is looked at again
        static constexpr u64 SCREEN_HELD_NANOS = 300'000;
        static constexpr u32 SCREEN_HOLD_FRAMES = 1000;
        // and never once nothing was shown for this long (longer than a 60 Hz screen's refresh)
        static constexpr u64 SCREEN_UNSHOWN_NANOS = 40'000'000;
        static constexpr u32 SCREEN_WAITS = 4; // so many shown frames in a row, not one stray wait
        u32 screenWaits = 0;
        u32 screenHold = 0;
        bool screenHoldLogged = false;
        u64 lastShown = 0;
        u64 lastFrameEnd = 0;
        u64 frameNanos = 0;
        bool recording = false;

        struct Readback {
            std::shared_ptr<GpuBuffer> buffer;
            u64 ticket = 0;
            u64 submission = 0;
            u32 frame = 0;
            i32 width = 0;
            u32 copiedWidth = 0, copiedHeight = 0, skipColumns = 0, skipRows = 0;
        };

        static constexpr u32 READBACK_SLOTS = 8;
        Readback readbacks[READBACK_SLOTS];
        u64 readbackTicket = 0;
        u64 submissions = 0;
        std::string traceName; // luka: see flags::TRACE_DRAWS
        void traceDraw(const std::string &name);
        int zoneKind = 0; // luka profiler: kind of GPU work recorded since the last zone timestamp

        void zone(int kind);
        bool setupTransfers = false;
        std::vector<class Texture *> pendingTextures;
        std::vector<GpuImage *> pendingDepth;
        std::vector<VkSemaphore> pendingOverlayWaits; // render thread only

        bool passActive = false;
        u32 pendingClear = 0;
        // A clear of the window that the game left behind without drawing anything (see holdSurfaceClear)
        u32 heldClear = 0;
        float heldClearColor[4] = {};
        float heldClearDepth = 1.0f;
        // Drawing the game's own full-window picture straight into the window (see updateDirect)
        Framebuffer *direct = nullptr;
        Framebuffer *directNext = nullptr;
        // The picture an effect takes in the middle of each frame (takePicture): it is drawn as itself up to there and
        // straight into the window from there on. takenAs: the effect's texture, which takenFrom's picture stands in for
        // until the frame ends
        Framebuffer *splitPicture = nullptr;
        Texture *takenAs = nullptr;
        Framebuffer *takenFrom = nullptr;
        bool takenThisFrame = false;
        DrawTarget *requested = nullptr;
        u32 directHold = 0;
        u32 frameBlits = 0;
        // When the picture was last brought up to date from the window, and how often that happens (see blitToSurface)
        u64 directKeptAt = 0;
        // luka: atomic, Native.setDirectKeep changes it from the game thread (0 while SubFrame renders a replay)
        std::atomic<u64> directKeepNanos{4'000'000};
        u64 directKeepDefault = 4'000'000;
        bool directAllowed = true;

    public:
        // Set once raw handles of a framebuffer leave the renderer: its picture can then be used behind our back
        std::atomic<bool> directBlocked{false};
        // luka: SubFrame is rendering a replay (no direct drawing: the frame it reads back must be the one just drawn)
        std::atomic<bool> replayRendering{false};
        // Whether a frame can end up drawn straight into the window (readers of the game's picture ask this)
        [[nodiscard]] bool directPossible() const { return flags::get(flags::DIRECT) && !directBlocked.load(std::memory_order_relaxed); }

    private:
        float clearColorValue[4] = {};
        float clearDepthValue = 1.0f;

        PrimitivePlan plan;
        VkPipeline boundPipeline = VK_NULL_HANDLE;
        i64 recordIndex = -1;
        i32 recordBlend[4] = {0, 0, 0, 0};
        bool irisFogOff = false;
        bool irisFogDisabled = false;
        i32 irisRenderStage = 0;
        bool recordFogOff = false;
        i32 recordStage = 0;
        static constexpr u32 FOG_OFF_FLAG = 1u << 30;
        i32 currentEnvironment = 0;
        u32 textureFlags = 0;
        // luka: units 2 to 5 are read only by a mod's own GLSL program (custom_programs.h)
        u64 textureHandles[6] = {~0ull, ~0ull, ~0ull, ~0ull, ~0ull, ~0ull};
        u64 boundSets[2] = {};
        VkBuffer boundVertexBuffers[2] = {};
        u64 boundVertexOffsets[2] = {};
        VkBuffer boundIndexBuffer = VK_NULL_HANDLE;
        u64 boundIndexOffset = ~0ull;

        u32 batchCount = 0;
        const void *batchSource = nullptr;

        struct ImmediateRegion {
            u32 layout = ~0u;
            u64 serial = 0;
            u64 positions = 0;
            u64 attributes = 0;
            u32 capacity = 0;
            u32 used = 0;
        };

        static constexpr u32 REGION_MIN_VERTICES = 1024;
        static constexpr u32 REGION_MAX_VERTICES = 65536;
        static constexpr u32 REGION_SLOTS = 16;
        ImmediateRegion regions[REGION_SLOTS];
        u64 regionUses[REGION_SLOTS] = {};
        u64 regionClock = 0;

        bool drawBatched(const VertexLayout &layout, const u8 *source);
        bool batchFlat = false;
        u32 batchIndexCounts[BATCH_SIZE];
        u32 batchVertexOffsets[BATCH_SIZE];
        u32 batchRecords[BATCH_SIZE];

        VkBuffer stagingBuffer = VK_NULL_HANDLE;
        u64 stagingOffset = 0;
    };
} // namespace at
