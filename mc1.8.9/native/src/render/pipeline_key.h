#pragma once

#include "core/common.h"

namespace at::key {
    constexpr u64 BLEND = 1ull;
    constexpr u32 SOURCE_COLOR_SHIFT = 1;
    constexpr u32 DESTINATION_COLOR_SHIFT = 6;
    constexpr u32 SOURCE_ALPHA_SHIFT = 11;
    constexpr u32 DESTINATION_ALPHA_SHIFT = 16;
    constexpr u64 DEPTH_TEST = 1ull << 21;
    constexpr u64 DEPTH_WRITE = 1ull << 22;
    constexpr u32 COMPARE_SHIFT = 23;
    constexpr u32 CULL_SHIFT = 26;
    constexpr u32 COLOR_MASK_SHIFT = 28;
    constexpr u64 LOGIC_OP = 1ull << 32;
    constexpr u32 LOGIC_OP_SHIFT = 33;
    constexpr u64 FLAT = 1ull << 37;
    constexpr u64 OFFSET_FILL = 1ull << 38;
    constexpr u64 OFFSET_LINE = 1ull << 39;
    constexpr u32 TOPOLOGY_SHIFT = 40;
    constexpr u32 PASS_SHIFT = 43;
    // luka: alpha test is off, so the fragment shader cannot discard and the GPU can depth-test before shading
    constexpr u64 NO_DISCARD = 1ull << 45;
    constexpr u64 BLEND_MAX = 1ull << 46; // luka: glBlendEquation(GL_MAX)
    constexpr u32 PROGRAM_SHIFT = 47;     // luka: built-in replacement for a mod's GLSL program (2 bits)
    // luka: a mod's own GLSL program, compiled at run time (custom_programs.h); 0 for none
    constexpr u32 CUSTOM_PROGRAM_SHIFT = 49;
    constexpr u32 CUSTOM_PROGRAM_BITS = 5;
    // luka: terrain pipelines never use a custom program, so their first custom-program bit says "greedy-meshed solid
    // layer": the terrain_fast shaders built with GREEDY. Every other terrain draw uses the plain build (2026-12-02).
    constexpr u64 TERRAIN_GREEDY = 1ull << CUSTOM_PROGRAM_SHIFT;
    constexpr u32 LAYOUT_SHIFT = 54;
    constexpr u32 LAYOUT_BITS = 10;

    constexpr u64 draw(u64 state, u32 topology, u32 pass, u32 layout) {
        return state | (static_cast<u64>(topology) << TOPOLOGY_SHIFT) | (static_cast<u64>(pass) << PASS_SHIFT) | (
                   static_cast<u64>(layout) << LAYOUT_SHIFT);
    }

    constexpr u32 field(u64 key, u32 shift, u32 bits) {
        return static_cast<u32>((key >> shift) & ((1ull << bits) - 1));
    }

    constexpr bool has(u64 key, u64 flag) {
        return (key & flag) != 0;
    }
} // namespace at::key
