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
    // luka (2026-12-01): greedy meshing, only while fullbright makes light the same everywhere (Native.terrainGreedy).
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

    struct MeshResult {
        i32 x = 0, y = 0, z = 0;
        u32 version = 0;
        LayerMesh layers[LAYERS];
        Visibility visibility = 0;
        OpaqueMask opaque{};
        std::vector<u32> occluders; // luka (2026-12-02): boxes of opaque blocks for the raster occlusion test (raster.h)
        bool empty = true;
        bool urgent = false;
        u64 sequence = 0;
        u32 units = 1;
    };

    std::unique_ptr<MeshResult> mesh(const Tables &tables, const Snapshot &snapshot, float cameraX, float cameraY,
                                     float cameraZ);

    // luka 1.7.10: a section whose geometry was produced by the game's own block renderer. Each layer holds
    // Tesselator records of 32 bytes: position xyz, uv, ABGR colour, normal, lightmap (quads of four vertices).
    // With a shader pack (tables->vertexUnits == EXTENDED_UNITS) the normal int carries the block instead (see
    // appendCapturedQuad) and the extended vertices are written; tables may be null.
    std::unique_ptr<MeshResult> meshCaptured(i32 sectionX, i32 sectionY, i32 sectionZ, u32 version,
                                             const u8 *const data[LAYERS], const u32 counts[LAYERS],
                                             const OpaqueMask &opaque, int opaqueCount,
                                             float cameraX, float cameraY, float cameraZ, const Tables *tables);


    void sortQuads(std::vector<Vertex> &vertices, std::vector<float> &centroids, float cameraX, float cameraY,
                   float cameraZ, u32 units);
} // namespace at::terrain
