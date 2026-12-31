#pragma once

#include <atomic>
#include <string>

namespace at::flags {
    /*
     * luka: A/B switches that can change while the game runs
     * (Native.setFlag / RigFlags), so a comparison runs as A, B, A, B in one game instead of one game per setting. Each
     * starts from its ASTATINE_* environment variable, as before.
     */
    enum Id : int {
        RASTER_CULL,      // ASTATINE_RASTER_CULL: 0 off, 1 on (default), 2 tuned by frame time
        RASTER_BUDGET_US, // ASTATINE_RASTER_BUDGET_US: the raster pass's cap per frame (default 1500)
        SPLIT,            // ASTATINE_SPLIT: 1 = the frame goes to the GPU in two parts (default), 0 = one
        DIRECT,           // ASTATINE_DIRECT: 1 = draw straight into the window when possible (default)
        NEAR_FIRST,       // ASTATINE_ORDER: 1 = solid sections nearest first (default), 0 = buffer order ("buffer")
        PRESENT_EVERY,    // ASTATINE_PRESENT_EVERY: diagnostic, show only every Nth frame (default 1)
        PRESENT_DEFER,    // ASTATINE_PRESENT_DEFER: 0 = every frame is shown (default), 1 = a fast frame whose window image is not free yet is not shown
        FAIL_PICTURES,    // rig test: the next N pictures of 512x512 or more made for mods fail as if the PC were out of memory
        LEAF_CULL,        // ASTATINE_LEAF_CULL: 1 = leaf faces get the normal face test (default), 0 = all drawn as before
        FAR_GRASS,        // ASTATINE_FAR_GRASS: 1 = past LEAF_LOD, greedy-meshed blocks with random variants use the first (default)
        LEAF_LOD,         // ASTATINE_LEAF_LOD: sections from the camera where leaves stop drawing faces between leaves (default 5, 0 off)
        FAIL_TERRAIN,     // rig test: the next N new terrain buffers fail as if the graphics card were out of memory
        FAIL_SCALE,       // rig test: the next N render scale pictures fail the same way
        CIRCLE,           // ASTATINE_CIRCLE: 1 = no terrain past the render distance in any direction (default), 0 = the whole square
        PRESENT_GAP_US,   // ASTATINE_PRESENT_GAP_US: with PRESENT_DEFER=1 fast frames are shown at most once per this many us (default 1000, 0 off)
        GROUP_LIGHT,      // ASTATINE_GROUP_LIGHT: 1 = neighbouring draws that only add light (glint) are sorted by state (default), 0 = drawn as they came
        SOLID_FACES,      // ASTATINE_SOLID_FACES: 1 = faces without holes of see-through blocks join the solid layer (default); meshes built later
        MERGE_NEAR,       // ASTATINE_MERGE_NEAR: 1 = equal solid faces are joined at any distance, 0 = only past LEAF_LOD (default); meshes built later
        TRACE_DRAWS,      // diagnostic (needs ASTATINE_PROFILE): N = print the card time of every single draw of N frames
        WHOLE_SHEETS,     // ASTATINE_WHOLE_SHEETS: 1 = a big picture filled in small pieces is put together first and sent whole (default), 2 = and later pieces are collected too (always so on Qualcomm)
        LATENCY,          // ASTATINE_LATENCY, what low latency waits for before input is read: 1 = the frame two back (default), 0 = everything, 2 = nothing (to compare)
        LATENCY_TRACE,    // diagnostic: 1 = print the time from a frame's start to the card being done with it (needs low latency on)
        SCREEN_HOLD,      // ASTATINE_SCREEN_HOLD: 1 = no waiting for a screen that takes images only at its refresh (default), 0 = wait (to compare)
        SCREEN_US,        // rig test: act like a screen that gives images back every N us (0 = off)
        FAST_SMALL,       // ASTATINE_FAST_SMALL: 1 = small draws cheaper: state found once, record written once, quick sines (default)
        COUNT
    };

    extern std::atomic<int> values[COUNT];
    /** Goes up on every set(): users that cache work done under the old values (the visible list) redo it. */
    extern std::atomic<unsigned> generation;

    inline int get(Id id) {
        return values[id].load(std::memory_order_relaxed);
    }

    /** Sets a flag by name (case-insensitive, with or without ASTATINE_); false if there is none of that name. */
    bool set(const std::string &name, int value);

    /** "NAME=value ..." for every flag. */
    std::string describe();
} // namespace at::flags
