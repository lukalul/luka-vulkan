#pragma once

#include "core/common.h"
#include "terrain/occlusion.h"
#include "terrain/tables.h"
#include "terrain/vertex.h"
#include "vulkan/staging_pool.h"

#include <atomic>
#include <memory>
#include <vector>

namespace at::terrain {
    // luka (2026-12-01): greedy meshing, only while fullbright makes light the same everywhere. Set by the game
    // (Native.terrainGreedy) together with a full terrain rebuild, so no section mixes both kinds of solid mesh.
    inline std::atomic<bool> greedyMeshing{false};

    struct Snapshot;

    enum class SortMode : u8 { DISTANCE, NONE, PLANES };

    struct LayerMesh {
        std::vector<Vertex> vertices;
        u32 bucketQuads[BUCKETS] = {};
        std::vector<float> centroids;
        SortMode sortMode = SortMode::DISTANCE;
        std::vector<float> planes[3];
        StagedData staged;
        u32 count = 0;
        StagedData indices;
        u32 indexCount = 0;
    };

    u32 planeSignature(const std::vector<float> (&planes)[3], float x, float y, float z);

    /** luka (2026-12-02): one quad as the mesher wrote it, for the mesh viewer (Terrain::requestMeshDump). */
    struct DumpQuad {
        float position[4][3]; // in the section, blocks
        u32 color;            // 0xAABBGGRR
        u8 layer;             // 0 solid, 1 cutout mipped, 2 cutout, 3 translucent
        u8 bucket;            // facing group (0..5 down up north south west east, else unassigned)
        u8 width, height;     // greedy merge size in blocks (1 x 1 = not merged)
    };

    struct MeshResult {
        i32 x = 0, y = 0, z = 0;
        u32 version = 0;
        LayerMesh layers[LAYERS];
        Visibility visibility = 0;
        OpaqueMask opaque{};
        std::vector<u32> occluders; // luka (2026-12-02): boxes of opaque blocks for the raster occlusion test (raster.h)
        std::shared_ptr<std::vector<DumpQuad> > dump; // luka (2026-12-02): only while a mesh dump wants this section
        bool empty = true;
        bool urgent = false;
        u64 sequence = 0;
        u32 units = 1;
        bool leafPairs = false; // luka (2026-12-09): has leaf faces that touch other leaves (far-leaves rule)
        bool farLeaves = false; // built with those faces left out
        bool hasLeaves = false; // has leaf blocks (LEAF_CULL)
    };

    std::unique_ptr<MeshResult> mesh(const Tables &tables, const Snapshot &snapshot, float cameraX, float cameraY,
                                     float cameraZ, bool dump = false, bool farLeaves = false);

    void sortQuads(std::vector<Vertex> &vertices, std::vector<float> &centroids, float cameraX, float cameraY,
                   float cameraZ, u32 units);
} // namespace at::terrain
