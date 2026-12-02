#pragma once

#include "core/common.h"
#include "terrain/occlusion.h"

#include <vector>

namespace at::terrain {
    /*
     * luka (2026-12-02, owner: "port the occlusion culling features (including rasterized occlusion culling) from
     * Celeritas"): Celeritas draws each visible section's solid blocks, as a few boxes, into a small software buffer and
     * skips a section whose box is covered there. The graph search (culling.cpp) already has Celeritas' outward-only
     * and angle rules; this is the raster part, done per frame on the frustum-visible list.
     *
     * Differences from Celeritas, on purpose: the buffer keeps a depth per pixel (the far end of the nearest occluder),
     * so the result does not depend on drawing front to back (Celeritas keeps coverage only and counts the mistakes);
     * a section is only tested within the distance where one block still covers a buffer pixel (their sizing rule, so
     * a one-block hole stays open), and the box test uses the dilated screen rectangle of the box instead of its
     * silhouette (a little less culling, never more).
     */

    /** Disjoint boxes of opaque blocks, largest first, at most 32, none under 8 blocks; packed x0 y0 z0 (x1-1) (y1-1) (z1-1), 4 bits each. */
    std::vector<u32> findOccluders(const OpaqueMask &opaque);

    class OcclusionRaster {
    public:
        /** clip: projection x model-view for camera-relative positions; projection: for the field of view. */
        void begin(const float clip[16], const float projection[16], float renderDistanceBlocks);

        /** True when the camera-relative box is covered by nearer occluders everywhere on the buffer. */
        bool hidden(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) const;

        /**
         * Draws a section's boxes (findOccluders) with its camera-relative corner at (x, y, z). Like Celeritas, a far
         * section only draws its big boxes: under minVolume blocks they are left out (they are sorted largest first).
         */
        void occlude(float x, float y, float z, const std::vector<u32> &boxes, int minVolume = 0);

        /** Sections further than this (block distance of their centre) are not tested. */
        float testDistance = 0.0f;

    private:
        bool project(float x, float y, float z, float &px, float &py, float &w) const;

        void fill(const float (&points)[4][2], u16 depth);

        /** The farthest depth of a tile's 8 x 8 pixels (worked out again only after the tile was drawn into). */
        u16 tileFarthest(i32 tx, i32 ty) const;

        float m[16] = {};
        i32 width = 0, height = 0, tilesX = 0, tilesY = 0;
        std::vector<u16> depth;
        mutable std::vector<u16> tileMax;
        mutable std::vector<u8> tileDirty;
        /** Per tile: the far end of the nearest face that covers all 64 pixels (written instead of the pixels). */
        std::vector<u16> tileCover;
    };
} // namespace at::terrain
