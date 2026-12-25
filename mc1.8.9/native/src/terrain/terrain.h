#pragma once

#include "core/common.h"
#include "core/vk.h"
#include "memory/range_allocator.h"
#include "render/commands.h"
#include "terrain/culling.h"
#include "terrain/mesher.h"
#include "terrain/occlusion.h"
#include "terrain/raster.h"
#include "terrain/snapshot.h"
#include "terrain/tables.h"
#include "vulkan/staging_pool.h"
#include "vulkan/memory.h"

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <thread>
#include <unordered_map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace at {
    class Renderer;

    namespace terrain {
        struct Snapshot;

        class VertexArena {
        public:
            static constexpr u64 BUFFER_VERTICES = 4ull << 20;

            explicit VertexArena(Renderer &renderer, u64 elementSize = sizeof(Vertex), u64 capacity = BUFFER_VERTICES,
                                 VkBufferUsageFlags usage = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)
                : renderer(renderer), elementSize(elementSize), capacity(capacity), usage(usage) {
            }

            ~VertexArena();

            /** False when it does not fit: too large, or no video memory for another buffer. The caller goes on without it. */
            bool allocate(u32 count, u32 &buffer, u32 &first);

            void release(u32 buffer, u32 first, u32 count) const;

            VkBuffer handle(u32 buffer) const;

            u32 bufferCount() const { return static_cast<u32>(buffers.size()); }

            u64 usedVertices() const;

        private:
            struct Block {
                std::unique_ptr<GpuBuffer> buffer;
                RangeAllocator ranges;

                explicit Block(u64 capacity) : ranges(capacity) {
                }
            };

            Renderer &renderer;
            u64 elementSize;
            u64 capacity;
            VkBufferUsageFlags usage;
            std::vector<std::unique_ptr<Block> > buffers;
            std::chrono::steady_clock::time_point fullUntil{}; // the card had no memory: not asked again before this
        };

        struct SectionLayer {
            u32 buffer = 0;
            u32 first = 0;
            u32 vertices = 0;
            u32 bucketQuads[BUCKETS] = {};
            u32 indexBuffer = 0;
            u32 indexFirst = 0;
            u32 indexCount = 0;
            std::shared_ptr<const std::vector<float> > centroids;
            float sortedX = 0, sortedY = 0, sortedZ = 0;
            SortMode sortMode = SortMode::DISTANCE;
            std::vector<float> planes[3];
            u32 signature = 0;
            u32 sortToken = 0;
            bool sorting = false;
        };

        struct Section {
            i32 x = 0, y = 0, z = 0;
            bool valid = false;
            u32 version = 1;
            u32 builtVersion = 0;
            u32 buildingVersion = 0;
            bool building = false;
            bool dirty = true;
            bool important = false;
            bool compiled = false;
            bool unfit = false; // built, but there was no video memory for (all of) it: see Terrain::retryUnfit
            Visibility visibility = 0;
            std::unique_ptr<OpaqueMask> opaque;
            std::vector<u32> occluders; // luka (2026-12-02): see raster.h
            SectionLayer layers[LAYERS];
            u32 frame = 0;
            u64 dirtySequence = 0;
            bool leafPairs = false; // luka (2026-12-09): far-leaves rule, see Terrain::checkLeaves
            bool farLeaves = false;
            bool hasLeaves = false;
        };

        struct SetupParameters {
            double x, y, z;
            double eyeHeight;
            i32 frame;
            i32 lookFace;
            bool smartCull;
            bool spectator;
            bool cameraInOpaque;
            bool frustumCull = true;
        };

        class Terrain {
        public:
            explicit Terrain(Renderer &renderer);

            ~Terrain();

            void setTables(std::shared_ptr<const Tables> next);

            void configure(i32 distance);

            void clear();

            void markDirty(i32 minX, i32 minY, i32 minZ, i32 maxX, i32 maxY, i32 maxZ, bool important, u64 sequence);

            /*
             * luka: for a 3D mesh viewer that shows what is meshed with what; rebuilds the
             * sections within `radius` of the camera once more, keeps every quad the mesher writes for them (with its
             * layer, facing group and greedy merge size), their buffer places and occluder boxes, and writes it all to
             * `path` for tools/luka/meshview.html. Any thread; started by the render thread at its next setup.
             */
            void requestMeshDump(const std::string &path, i32 radius);

            /** 0 nothing, 1 running, 2 written, 3 written with sections missing (they were not rebuilt within 5 s), 4 failed. */
            i32 meshDumpStatus() const { return dumpStatus.load(std::memory_order_acquire); }

            /** The status, and back to 0 once it is a final one (2, 3, 4). */
            i32 takeMeshDumpStatus() {
                i32 status = dumpStatus.load(std::memory_order_acquire);
                if (status >= 2) dumpStatus.compare_exchange_strong(status, 0);
                return status;
            }

            u64 nextDirtySequence() { return ++dirtyCounter; }

            [[nodiscard]] u64 dirtySequence() const { return dirtyCounter; }

            void invalidateClones(i32 minX, i32 minY, i32 minZ, i32 maxX, i32 maxY, i32 maxZ);

            void publish(u32 scheduleCap);

            u32 takeVisible();

            [[nodiscard]] const i32 *visibleData() const { return gameVisible.data(); }

            u32 takeSchedule(i32 *out, u32 max);

            std::string debugText();

            void setDrawn(u32 layer, u32 count) { drawnLayers[layer].store(count, std::memory_order_relaxed); }

            [[nodiscard]] u32 drawn(u32 layer) const { return drawnLayers[layer].load(std::memory_order_relaxed); }

            [[nodiscard]] bool extendedVertices() const { return arenaUnits == EXTENDED_UNITS; }

            void setup(const SetupParameters &parameters);

            u32 schedule(i32 *out, u32 max);

            void abort(i32 x, i32 y, i32 z, u32 version);

            u32 upload(u64 budget, u64 budgetNanos);

            u32 draw(u32 layerIndex);
            u32 drawLayer(u32 layerIndex);

            void reserveDraw(u32 layerIndex);

            void beginShadowView(double x, double y, double z, const op::ShadowCulling &culling);

            void endShadowView();

            u32 sortTranslucent(u32 limit);

            std::string debug() const;

            Snapshot *acquireSnapshot();

            void releaseSnapshot(Snapshot *snapshot);

            void build(Snapshot *snapshot);

            u32 attachClones(Snapshot *snapshot, i32 x, i32 y, i32 z, u32 present);

            void commitClones(Snapshot *snapshot, u32 copied, u32 sky);

        private:
            Section *at(i32 x, i32 y, i32 z);

            Section *slot(i32 x, i32 y, i32 z);

            void recenter(double x, double z);

            void reset(Section &section, i32 x, i32 y, i32 z);

            std::size_t slotIndex(const Section &section) const;

            void submitCull(i32 originX, i32 originY, i32 originZ, bool smart);

            bool acceptCull(std::unique_ptr<CullResult> result);

            const std::vector<u32> *candidates(i32 originX, i32 originY, i32 originZ) const;

            void releaseGeometry(Section &section);

            void refresh(const Section &section);

            void forget(u32 layerIndex, u32 buffer, u32 first, u32 slot);

            void settle(u32 layerIndex);

            bool frustumVisible(const Section &section) const;

            bool frustumVisible(const Section &section, double originX, double originY, double originZ) const;

            void computeFrustum();

            void apply(MeshResult &result);

            /*
             * luka: sections that were built while the card had no memory left stay empty. They are built again in small
             * groups, nearest first, so the holes close once something was freed (a smaller render distance, another
             * program closed) and the first ones close from what the replaced sections themselves gave back.
             */
            void retryUnfit();

            struct Unfit {
                i32 x, y, z;
            };

            std::vector<Unfit> unfit;
            std::chrono::steady_clock::time_point unfitAt{};
            std::size_t unfitRound = 0;
            bool unfitFailed = false;

            Renderer &renderer;
            std::unique_ptr<VertexArena> arena;
            u32 arenaUnits = 1;
            std::unique_ptr<StagingPool> staging;
            std::unique_ptr<VertexArena> indexArena;

            struct SortJob {
                i32 x, y, z;
                u32 token;
                std::shared_ptr<const std::vector<float> > centroids;
                float cameraX, cameraY, cameraZ;
            };

            struct SortResult {
                i32 x, y, z;
                u32 token;
                u32 indexCount;
                StagedData indices;
            };

            void sortWork();

            void applySorts();

            std::mutex sortLock;
            std::condition_variable sortWake;
            std::deque<SortJob> sortJobs;
            std::vector<SortResult> sortResults;
            bool sortStopping = false;
            u32 sortGeneration = 0;
            std::thread sortThread;

            struct CloneEntry {
                std::shared_ptr<const SectionClone> data;
                u64 serial;
            };

            static constexpr std::size_t MAX_CLONES = 4096;
            std::unordered_map<u64, CloneEntry> clones;
            std::deque<std::pair<u64, u64> > cloneOrder;
            u64 cloneSerial = 0;
            u64 dirtyCounter = 0;

            std::mutex publishLock;
            std::vector<i32> publishedVisible;
            std::vector<i32> gameVisible;
            std::vector<i32> publishedSchedule;
            std::vector<i32> scheduleScratch;
            std::string publishedDebug;
            std::atomic<bool> debugWanted{false};
            std::atomic<u32> drawnLayers[LAYERS]{};
            std::shared_ptr<const Tables> tables;
            mutable std::mutex tablesLock;

            i32 viewDistance = 0;
            i32 size = 0;
            std::vector<Section> sections;
            i32 centerX = INT32_MIN, centerZ = INT32_MIN;

            double cameraX = 0, cameraY = 0, cameraZ = 0;
            double eyeX = 0, eyeY = 0, eyeZ = 0;
            float planes[6][4] = {};
            u32 frame = 0;

            std::vector<Section *> visible; // no longer filled; visibleSlots is the list
            std::vector<Section *> layerVisible[LAYERS];
            std::vector<Section *> shadowLayers[LAYERS];
            bool shadowView = false;
            double shadowX = 0, shadowY = 0, shadowZ = 0;
            std::vector<i32> visibleCoordinates;
            std::vector<GraphNode> graphNodes;
            u64 graphVersion = 1;
            u64 submittedVersion = 0;
            i32 submittedX = INT32_MIN, submittedY = INT32_MIN, submittedZ = INT32_MIN;
            i32 leafX = INT32_MIN, leafZ = INT32_MIN, leafDistance = -1, leafCull = -1; // luka (2026-12-09): checkLeaves
            void checkLeaves(i32 originX, i32 originZ);
            bool submittedSmart = true;
            bool listDirty = true;
            std::unique_ptr<CullResult> cullResult;
            struct DrawRange {
                u32 buffer;
                u32 first;
                u32 count;
            };
            static constexpr u32 BRIDGE_VERTICES = 1024;
            std::vector<DrawRange> drawRanges;

            // What the per-frame passes read about a section, kept apart from Section so those passes stay in cache.
            struct Hot {
                i32 x = 0, z = 0;
                u32 drawnFrame = 0; // the setup pass (Terrain::frame) that last found this section visible
                u8 y = 0;
                u8 valid = 0;
                u8 layers = 0; // bit per layer that has vertices
                u8 pending = 0; // dirty and not being built: the scheduler should take it
            };

            // One opaque layer of one section, in vertex buffer order, so draws come out already sorted.
            struct Ordered {
                u32 buffer;
                u32 first;
                u32 slot; // DEAD once the geometry was released
                u32 quads[BUCKETS];
            };

            static constexpr u32 DEAD = ~0u;
            static constexpr std::size_t SETTLE_TAIL = 48;
            static constexpr u32 SETTLE_DEAD = 256;
            std::vector<Hot> hot;
            std::vector<u32> visibleSlots;
            std::vector<Ordered> ordered[LAYERS]; // sorted up to orderedSorted, then recent uploads in any order
            std::vector<Ordered> orderedScratch;
            std::size_t orderedSorted[LAYERS] = {};
            u32 orderedDead[LAYERS] = {};
            bool scheduleStale = true;
            std::atomic<i32> buildSize{0};
            const std::vector<u32> *activeList = nullptr;
            float lastClip[16] = {};
            SetupParameters lastParameters{};

            std::mutex resultsLock;
            std::vector<std::unique_ptr<MeshResult> > results;
            std::mutex snapshotsLock;
            std::vector<Snapshot *> snapshots;
            std::mutex cameraLock;
            float buildCamera[3] = {};

            u32 drawnLastFrame = 0;
            u64 uploadedBytes = 0;
            Culler culler;
            // luka (2026-12-02): raster occlusion test on the frustum-visible list (raster.h); ASTATINE_RASTER_CULL=off
            OcclusionRaster raster;

            // luka (2026-12-02): mesh dump (requestMeshDump)
            void startMeshDump();
            void collectMeshDump(const Section &section, std::size_t slot, const MeshResult &result);
            void finishMeshDump(bool partial);
            std::mutex dumpRequestLock;
            std::string dumpRequestPath;
            i32 dumpRequestRadius = 0;
            bool dumpRequested = false;
            std::atomic<bool> dumpActive{false};
            std::atomic<i32> dumpStatus{0};
            i32 dumpX = 0, dumpY = 0, dumpZ = 0, dumpRadius = 0;
            std::string dumpPath;
            std::vector<u8> dumpWaiting;
            u32 dumpRemaining = 0, dumpSections = 0;
            std::vector<u8> dumpBytes;
            std::chrono::steady_clock::time_point dumpDeadline;
            float rasterYield = 0.1f;
            u32 rasterPause = 0;
            unsigned seenFlags = 0; // flags::generation when the visible list was last built
            // tuning by frame time (Terrain::rasterTune)
            void rasterTune();
            std::chrono::steady_clock::time_point tuneLast{}, tuneHoldUntil{};
            double tuneSum = 0.0, tuneWith = 0.0;
            u32 tuneFrames = 0;
            int tunePhase = 0;
            bool tuneUseRaster = false, rasterTuned = true;
        };
    } // namespace terrain

    using terrain::Terrain;
} // namespace at
