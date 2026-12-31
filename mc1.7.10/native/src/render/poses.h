#pragma once

#include "render/blocks.h"
#include "render/geometry.h"

#include <unordered_map>
#include <vector>

namespace at {
    class Texture;

    /**
     * Entities drawn from recordings. The game draws a body once per tick, as it will stand at the tick's end, into a
     * recording instead of the picture. Every frame in between only says where the body is and how far the tick has gone; the
     * vertex shader moves each part from its place at the tick's start to its place at the tick's end.
     */
    struct Poses {
        static constexpr u32 MAX_DRAWS = 128;           // of one body: seven bits of the instance number
        static constexpr u32 MAX_ENVIRONMENTS = 8;      // of one body: what fits in its record of the frame
        static constexpr u32 BIT = 1u << 30;            // in the instance number: a part of a recorded body
        static constexpr u32 ORDINAL_SHIFT = 23;
        static constexpr u32 TABLE_RECORDS = 1u << 14;  // behind the frames' own records

        // What a draw needs set, without anything of the frame it is drawn in.
        struct State {
            u64 pipelineState;
            const VertexLayout *layout;
            u32 topology;
            VkBuffer buffers[2];
            bool flat, ordered, addsLight;
            float lineWidth, biasUnits, biasFactor;

            bool operator==(const State &) const = default;
        };

        struct Draw {
            Mesh *mesh;
            u32 state;
            u32 vertices;
            Texture *textures[2];
        };

        struct Recording {
            std::vector<Draw> draws;
            std::vector<DrawRecord> records; // as captured: matrices from the body's own origin
            std::vector<EnvironmentBlock> environments;

            void clear() {
                draws.clear();
                records.clear();
                environments.clear();
            }
        };

        struct Body {
            bool live = false;
            bool ready = false;    // holds something to draw
            Recording end;         // at the tick's end
            std::vector<DrawRecord> start; // at the tick's start; the same parts in the same order
            std::vector<EnvironmentBlock> startEnvironments;
            std::vector<u64> environmentKeys; // 0: moves within the tick, written for this body alone
            float slide[MAX_ENVIRONMENTS][2]{};  // how far each texture moved over the last tick
            std::vector<DrawRecord> packed;
            u32 base = ~0u, block = 0;  // its place in the table, ~0 = not there
            u32 tableAge = 0;
        };

        std::vector<Body> bodies;
        std::vector<State> states;
        std::vector<u32> resolved;       // packet state of each state, for packets of this age
        std::vector<u32> resolvedAge;
        u32 packetAge = 1;

        struct Written {
            u64 key;
            i32 index;
        };
        std::vector<Written> written;    // environments this frame already holds
        u32 writtenAge = 0;
        EnvironmentBlock now{};          // the frame's own part of every environment

        // the table: blocks of 8, 16, 32, 64 and 128 records
        std::vector<u32> freeBlocks[5];
        u32 tableUsed = 0;
        u32 tableAge = 1;

        Body *recording = nullptr;
        Recording taken;
        u32 heldDirty = 0;
        bool environmentKnown = false;
        bool failed = false;

        static int blockSize(u32 count) {
            int size = 0;
            while ((8u << size) < count) size++;
            return size;
        }
    };
} // namespace at
