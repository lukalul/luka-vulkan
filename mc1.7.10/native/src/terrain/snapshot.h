#pragma once

#include "core/common.h"

#include <cstddef>
#include <algorithm>
#include <memory>
#include <vector>

namespace at::terrain {
    struct SectionClone {
        u16 states[4096];
        u8 blockLight[2048];
        u8 skyLight[2048];
        bool sky;
    };

    struct alignas(64) Snapshot {
        static constexpr u32 SKY = 1;
        static constexpr u32 URGENT = 2;
        static constexpr u32 SECTIONS = 27;
        static constexpr u32 COLUMNS = 9;

        static constexpr u8 MODEL = 1;
        static constexpr u8 FACES = 2;
        static constexpr u8 TINT = 4;
        static constexpr u8 FLOW = 8;
        static constexpr u8 SKIP = 16;
        static constexpr u8 CTM = 32;

        i32 sectionX;
        i32 sectionY;
        i32 sectionZ;
        u32 version;
        u32 flags;
        u32 presentMask;
        u32 skyMask;
        u32 loadedMask;
        u64 sequence;
        u8 header[24];

        u16 states[SECTIONS][4096];
        u8 blockLight[SECTIONS][2048];
        u8 skyLight[SECTIONS][2048];
        i32 heightMaps[COLUMNS][256];
        u8 overrides[4096];
        u8 faces[4096];
        u32 models[4096];
        u32 tints[4096];
        float flows[4096];
        u16 ctm[4096][6]; // luka: connected texture tile per face, 0 keeps the normal texture
        std::shared_ptr<const SectionClone> clones[SECTIONS];

        /*
         * luka (2026-12-02): quads of this build that are not in the model table, in section coordinates of their block
         * (sign text baked into the chunk). Set by the build thread after copyClones, which empties it.
         */
        struct ExtraQuad {
            float position[4][3];
            float uv[4][2];
            u32 color; // 0xAABBGGRR, as the model table's colours
            u32 index; // the block: y << 8 | z << 4 | x
        };
        std::vector<ExtraQuad> extras;

        void copyClones() {
            extras.clear();
            for (u32 slot = 0; slot < SECTIONS; slot++) {
                const std::shared_ptr<const SectionClone> &clone = clones[slot];
                if (!clone) continue;
                std::copy_n(clone->states, 4096, states[slot]);
                std::copy_n(clone->blockLight, 2048, blockLight[slot]);
                if (clone->sky) std::copy_n(clone->skyLight, 2048, skyLight[slot]);
                clones[slot].reset();
            }
        }

        void dropClones() {
            for (auto &clone: clones) clone.reset();
        }
    };

    static_assert(offsetof(Snapshot, states) == 64);
    static_assert(offsetof(Snapshot, blockLight) == 221248);
    static_assert(offsetof(Snapshot, skyLight) == 276544);
    static_assert(offsetof(Snapshot, heightMaps) == 331840);
    static_assert(offsetof(Snapshot, overrides) == 341056);
    static_assert(offsetof(Snapshot, faces) == 345152);
    static_assert(offsetof(Snapshot, models) == 349248);
    static_assert(offsetof(Snapshot, tints) == 365632);
    static_assert(offsetof(Snapshot, flows) == 382016);
    static_assert(offsetof(Snapshot, ctm) == 398400);

} // namespace at::terrain
