#include "terrain/raster.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <utility>

namespace at::terrain {
    // depth in the buffer: distance along the view (clip w) in 1/32 block, 0xFFFF = nothing drawn
    static constexpr float DEPTH_SCALE = 32.0f;
    static constexpr u32 EMPTY = 0xFFFF;
    static constexpr float NEAR = 0.05f;

    static AT_INLINE bool opaqueBit(const OpaqueMask &mask, int x, int y, int z) {
        int index = y << 8 | z << 4 | x;
        return (mask[static_cast<std::size_t>(index >> 6)] >> (index & 63)) & 1;
    }

    static AT_INLINE void clearBit(OpaqueMask &mask, int x, int y, int z) {
        int index = y << 8 | z << 4 | x;
        mask[static_cast<std::size_t>(index >> 6)] &= ~(1ull << (index & 63));
    }

    std::vector<u32> findOccluders(const OpaqueMask &opaque) {
        std::vector<std::pair<int, u32> > found;
        OpaqueMask left = opaque;
        for (int index = 0; index < 4096; index++) {
            if (!((left[static_cast<std::size_t>(index >> 6)] >> (index & 63)) & 1)) continue;
            int x0 = index & 15, z0 = (index >> 4) & 15, y0 = index >> 8;
            // grow along x, then whole rows along z, then whole layers along y
            int x1 = x0 + 1;
            while (x1 < 16 && opaqueBit(left, x1, y0, z0)) x1++;
            int z1 = z0 + 1;
            for (; z1 < 16; z1++) {
                bool full = true;
                for (int x = x0; x < x1 && full; x++) full = opaqueBit(left, x, y0, z1);
                if (!full) break;
            }
            int y1 = y0 + 1;
            for (; y1 < 16; y1++) {
                bool full = true;
                for (int z = z0; z < z1 && full; z++) {
                    for (int x = x0; x < x1 && full; x++) full = opaqueBit(left, x, y1, z);
                }
                if (!full) break;
            }
            for (int y = y0; y < y1; y++) {
                for (int z = z0; z < z1; z++) {
                    for (int x = x0; x < x1; x++) clearBit(left, x, y, z);
                }
            }
            int volume = (x1 - x0) * (y1 - y0) * (z1 - z0);
            if (volume < 8) continue;
            u32 packed = static_cast<u32>(x0) | static_cast<u32>(y0) << 4 | static_cast<u32>(z0) << 8 |
                         static_cast<u32>(x1 - 1) << 12 | static_cast<u32>(y1 - 1) << 16 | static_cast<u32>(z1 - 1) << 20;
            found.emplace_back(volume, packed);
        }
        std::ranges::stable_sort(found, [](const auto &a, const auto &b) { return a.first > b.first; });
        std::vector<u32> boxes;
        boxes.reserve(std::min<std::size_t>(found.size(), 32));
        for (std::size_t i = 0; i < found.size() && i < 32; i++) boxes.push_back(found[i].second);
        return boxes;
    }

    void OcclusionRaster::begin(const float clip[16], const float projection[16], float renderDistanceBlocks) {
        std::copy_n(clip, 16, m);
        float tanX = projection[0] != 0.0f ? std::abs(1.0f / projection[0]) : 1.0f;
        float tanY = projection[5] != 0.0f ? std::abs(1.0f / projection[5]) : 1.0f;
        // one block at the tested distance should still cover a pixel (Celeritas' sizing), within 256..512 wide (rig
        // 2026-12-02: 1024 wide at distance 16 made the pass ~4 ms a frame; past 512 px sections are simply not tested)
        float wanted = 2.0f * renderDistanceBlocks * tanX;
        i32 w = std::clamp(static_cast<i32>(std::ceil(wanted / 8.0f)) * 8, 256, 512);
        i32 h = std::clamp(static_cast<i32>(std::lround(static_cast<double>(w) * tanY / tanX)), 64, 1024);
        if (w != width || h != height) {
            width = w;
            height = h;
            depth.assign(static_cast<std::size_t>(width) * height, static_cast<u16>(EMPTY));
            tilesX = (width + 7) / 8;
            tilesY = (height + 7) / 8;
            tileMax.assign(static_cast<std::size_t>(tilesX) * tilesY, static_cast<u16>(EMPTY));
            tileDirty.assign(static_cast<std::size_t>(tilesX) * tilesY, 0);
            tileCover.assign(static_cast<std::size_t>(tilesX) * tilesY, static_cast<u16>(EMPTY));
        } else {
            std::fill(tileCover.begin(), tileCover.end(), static_cast<u16>(EMPTY));
            std::fill(depth.begin(), depth.end(), static_cast<u16>(EMPTY));
            std::fill(tileMax.begin(), tileMax.end(), static_cast<u16>(EMPTY));
            std::fill(tileDirty.begin(), tileDirty.end(), static_cast<u8>(0));
        }
        testDistance = std::min(renderDistanceBlocks, static_cast<float>(width) / (2.0f * tanX));
    }

    bool OcclusionRaster::project(float x, float y, float z, float &px, float &py, float &w) const {
        w = m[3] * x + m[7] * y + m[11] * z + m[15];
        if (!(w >= NEAR)) return false;
        float cx = m[0] * x + m[4] * y + m[8] * z + m[12];
        float cy = m[1] * x + m[5] * y + m[9] * z + m[13];
        px = (cx / w * 0.5f + 0.5f) * static_cast<float>(width);
        py = (cy / w * 0.5f + 0.5f) * static_cast<float>(height);
        return true;
    }

    bool OcclusionRaster::hidden(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) const {
        if (width == 0) return false;
        float lowX = 1e30f, lowY = 1e30f, highX = -1e30f, highY = -1e30f, nearest = 1e30f;
        for (int corner = 0; corner < 8; corner++) {
            float px, py, w;
            if (!project(corner & 1 ? maxX : minX, corner & 2 ? maxY : minY, corner & 4 ? maxZ : minZ, px, py, w)) return false;
            lowX = std::min(lowX, px);
            highX = std::max(highX, px);
            lowY = std::min(lowY, py);
            highY = std::max(highY, py);
            nearest = std::min(nearest, w);
        }
        // every pixel the box touches, one more on each side
        i32 x0 = std::max(0, static_cast<i32>(std::floor(lowX)) - 1);
        i32 x1 = std::min(width - 1, static_cast<i32>(std::floor(highX)) + 1);
        i32 y0 = std::max(0, static_cast<i32>(std::floor(lowY)) - 1);
        i32 y1 = std::min(height - 1, static_cast<i32>(std::floor(highY)) + 1);
        if (x0 > x1 || y0 > y1) return false;
        float scaled = nearest * DEPTH_SCALE;
        if (scaled >= static_cast<float>(EMPTY)) return false;
        auto limit = static_cast<u16>(scaled); // rounded down: an occluder must end strictly nearer
        // the middle first: a visible section usually shows there
        {
            i32 cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
            u16 middle = std::min(depth[static_cast<std::size_t>(cy) * width + cx], tileCover[static_cast<std::size_t>(cy >> 3) * tilesX + (cx >> 3)]);
            if (middle >= limit) return false;
        }
        // then tile by tile: a whole tile inside the rectangle is answered by its farthest pixel
        for (i32 ty = y0 >> 3; ty <= y1 >> 3; ty++) {
            i32 rowTop = ty << 3, rowBottom = std::min(rowTop + 7, height - 1);
            bool rowsInside = rowTop >= y0 && rowBottom <= y1;
            for (i32 tx = x0 >> 3; tx <= x1 >> 3; tx++) {
                i32 colLeft = tx << 3, colRight = std::min(colLeft + 7, width - 1);
                u16 cover = tileCover[static_cast<std::size_t>(ty) * tilesX + tx];
                if (cover < limit) continue; // a face nearer than the box covers the whole tile
                if (rowsInside && colLeft >= x0 && colRight <= x1) {
                    if (tileFarthest(tx, ty) >= limit) return false;
                    continue;
                }
                for (i32 y = std::max(rowTop, y0); y <= std::min(rowBottom, y1); y++) {
                    const u16 *row = depth.data() + static_cast<std::size_t>(y) * width;
                    for (i32 x = std::max(colLeft, x0); x <= std::min(colRight, x1); x++) {
                        if (row[x] >= limit) return false;
                    }
                }
            }
        }
        return true;
    }

    u16 OcclusionRaster::tileFarthest(i32 tx, i32 ty) const {
        std::size_t at = static_cast<std::size_t>(ty) * tilesX + tx;
        if (!tileDirty[at]) return tileMax[at];
        u16 farthest = 0;
        i32 yEnd = std::min((ty << 3) + 8, height), xEnd = std::min((tx << 3) + 8, width);
        for (i32 y = ty << 3; y < yEnd; y++) {
            const u16 *row = depth.data() + static_cast<std::size_t>(y) * width;
            for (i32 x = tx << 3; x < xEnd; x++) farthest = std::max(farthest, row[x]);
        }
        tileMax[at] = farthest;
        tileDirty[at] = 0;
        return farthest;
    }

    void OcclusionRaster::fill(const float (&points)[4][2], u16 value) {
        float top = points[0][1], bottom = points[0][1];
        for (int i = 1; i < 4; i++) {
            top = std::min(top, points[i][1]);
            bottom = std::max(bottom, points[i][1]);
        }
        // pixel centres inside the quad (half open, so neighbouring faces leave no gap and do not overlap)
        i32 r0 = std::max(0, static_cast<i32>(std::ceil(top - 0.5f)));
        i32 r1 = std::min(height - 1, static_cast<i32>(std::ceil(bottom - 0.5f)) - 1);
        if (r0 > r1) return;
        auto span = [&](i32 r, i32 &c0, i32 &c1) {
            float yc = static_cast<float>(r) + 0.5f;
            float left = 1e30f, right = -1e30f;
            for (int i = 0; i < 4; i++) {
                const float *a = points[i];
                const float *b = points[(i + 1) & 3];
                float ya = a[1], yb = b[1];
                if (ya == yb) continue;
                if (yc < std::min(ya, yb) || yc >= std::max(ya, yb)) continue;
                float x = a[0] + (yc - ya) * (b[0] - a[0]) / (yb - ya);
                left = std::min(left, x);
                right = std::max(right, x);
            }
            if (left > right) {
                c0 = 1;
                c1 = 0;
                return;
            }
            c0 = std::max(0, static_cast<i32>(std::ceil(left - 0.5f)));
            c1 = std::min(width - 1, static_cast<i32>(std::ceil(right - 0.5f)) - 1);
        };
        // a band of 8 rows at a time: the tiles the face covers whole get one value, the rest pixel by pixel
        for (i32 ty = r0 >> 3; ty <= r1 >> 3; ty++) {
            i32 lo[8], hi[8];
            i32 inLo = 0, inHi = width - 1;
            bool whole = true;
            for (i32 k = 0; k < 8; k++) {
                i32 r = (ty << 3) + k;
                if (r < r0 || r > r1) {
                    lo[k] = 1;
                    hi[k] = 0;
                    whole = false;
                    continue;
                }
                span(r, lo[k], hi[k]);
                if (lo[k] > hi[k]) whole = false;
                inLo = std::max(inLo, lo[k]);
                inHi = std::min(inHi, hi[k]);
            }
            i32 fullFrom = 1, fullTo = 0;
            if (whole && inLo <= inHi) {
                fullFrom = (inLo + 7) >> 3;
                fullTo = ((inHi + 1) >> 3) - 1;
                u16 *cover = tileCover.data() + static_cast<std::size_t>(ty) * tilesX;
                for (i32 t = fullFrom; t <= fullTo; t++) cover[t] = std::min(cover[t], value);
            }
            i32 skipFrom = fullFrom <= fullTo ? fullFrom << 3 : width, skipTo = fullFrom <= fullTo ? (fullTo << 3) + 7 : -1;
            u8 *dirty = tileDirty.data() + static_cast<std::size_t>(ty) * tilesX;
            for (i32 k = 0; k < 8; k++) {
                if (lo[k] > hi[k]) continue;
                u16 *row = depth.data() + static_cast<std::size_t>((ty << 3) + k) * width;
                for (i32 c = lo[k]; c <= hi[k]; c++) {
                    if (c == skipFrom) {
                        c = skipTo;
                        continue;
                    }
                    row[c] = std::min(row[c], value);
                }
                for (i32 t = lo[k] >> 3; t <= hi[k] >> 3; t++) {
                    if (t < fullFrom || t > fullTo) dirty[t] = 1;
                }
            }
        }
    }

    void OcclusionRaster::occlude(float x, float y, float z, const std::vector<u32> &boxes, int minVolume) {
        if (width == 0) return;
        static const float minFace = [] {
            const char *value = std::getenv("ASTATINE_RASTER_MIN_FACE");
            return value ? static_cast<float>(std::atof(value)) : 1.0f;
        }();
        for (u32 box: boxes) {
            int volume = static_cast<int>(((box >> 12 & 15) - (box & 15) + 1) * ((box >> 16 & 15) - (box >> 4 & 15) + 1) *
                                          ((box >> 20 & 15) - (box >> 8 & 15) + 1));
            if (volume < minVolume) break; // largest first: the rest are smaller still
            float x0 = x + static_cast<float>(box & 15), y0 = y + static_cast<float>(box >> 4 & 15),
                  z0 = z + static_cast<float>(box >> 8 & 15);
            float x1 = x + static_cast<float>((box >> 12 & 15) + 1), y1 = y + static_cast<float>((box >> 16 & 15) + 1),
                  z1 = z + static_cast<float>((box >> 20 & 15) + 1);
            // the faces turned to the camera (at the origin), as quads going round
            float faces[3][4][3];
            int count = 0;
            auto face = [&](float ax, float ay, float az, float bx, float by, float bz, float cx, float cy, float cz,
                            float dx, float dy, float dz) {
                float (&f)[4][3] = faces[count++];
                f[0][0] = ax; f[0][1] = ay; f[0][2] = az;
                f[1][0] = bx; f[1][1] = by; f[1][2] = bz;
                f[2][0] = cx; f[2][1] = cy; f[2][2] = cz;
                f[3][0] = dx; f[3][1] = dy; f[3][2] = dz;
            };
            if (x0 > 0.0f) face(x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1);
            else if (x1 < 0.0f) face(x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1);
            if (y0 > 0.0f) face(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
            else if (y1 < 0.0f) face(x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1);
            if (z0 > 0.0f) face(x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
            else if (z1 < 0.0f) face(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
            for (int i = 0; i < count; i++) {
                float points[4][2];
                float farthest = 0.0f;
                bool ok = true;
                for (int v = 0; v < 4 && ok; v++) {
                    float w;
                    ok = project(faces[i][v][0], faces[i][v][1], faces[i][v][2], points[v][0], points[v][1], w);
                    farthest = std::max(farthest, w);
                }
                // a face crossing the near plane is left out (fewer occluders is always safe)
                if (!ok) continue;
                // a face that covers no pixel centre changes nothing
                float lowX = points[0][0], highX = lowX, lowY = points[0][1], highY = lowY;
                for (int v = 1; v < 4; v++) {
                    lowX = std::min(lowX, points[v][0]);
                    highX = std::max(highX, points[v][0]);
                    lowY = std::min(lowY, points[v][1]);
                    highY = std::max(highY, points[v][1]);
                }
                if (highX - lowX < minFace || highY - lowY < minFace || highX < 0.0f || highY < 0.0f ||
                    lowX > static_cast<float>(width) || lowY > static_cast<float>(height)) continue;
                float scaled = std::ceil(farthest * DEPTH_SCALE);
                if (scaled >= static_cast<float>(EMPTY - 1)) continue;
                fill(points, static_cast<u16>(scaled));
            }
        }
    }
} // namespace at::terrain
