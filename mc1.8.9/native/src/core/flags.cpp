#include "core/flags.h"

#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <cstring>

namespace at::flags {
    namespace {
        const char *const NAMES[COUNT] = {"RASTER_CULL", "RASTER_BUDGET_US", "SPLIT", "DIRECT", "NEAR_FIRST", "PRESENT_EVERY", "PRESENT_DEFER", "FAIL_PICTURES", "LEAF_CULL", "FAR_GRASS", "LEAF_LOD", "FAIL_TERRAIN", "FAIL_SCALE", "CIRCLE", "PRESENT_GAP_US", "GROUP_LIGHT", "SOLID_FACES", "MERGE_NEAR", "TRACE_DRAWS", "WHOLE_SHEETS", "LATENCY", "LATENCY_TRACE", "SCREEN_HOLD", "SCREEN_US"};

        int initial(Id id) {
            auto env = [](const char *name) -> const char * { return std::getenv(name); };
            switch (id) {
                case RASTER_CULL: {
                    // off by default (2026-12-03): with the camera moving, the pass cost more than it saved (1.7.10 rig,
                    // distance 12, camera turning: 2,289 FPS on vs 2,664 off; a Linux player lost ~2K FPS in 1.9.2).
                    // ASTATINE_RASTER_CULL=on forces it, auto = the frame-time tuner.
                    const char *v = env("ASTATINE_RASTER_CULL");
                    if (!v) return 0;
                    if (std::strcmp(v, "off") == 0 || std::strcmp(v, "0") == 0) return 0;
                    if (std::strcmp(v, "auto") == 0 || std::strcmp(v, "2") == 0) return 2;
                    return 1;
                }
                case RASTER_BUDGET_US: {
                    const char *v = env("ASTATINE_RASTER_BUDGET_US");
                    return v && *v ? std::max(10, std::atoi(v)) : 1500;
                }
                case SPLIT: {
                    const char *v = env("ASTATINE_SPLIT");
                    return v && std::strcmp(v, "0") == 0 ? 0 : 1;
                }
                case DIRECT: {
                    const char *v = env("ASTATINE_DIRECT");
                    return v && std::strcmp(v, "0") == 0 ? 0 : 1;
                }
                case NEAR_FIRST: {
                    const char *v = env("ASTATINE_ORDER");
                    return v && std::strcmp(v, "buffer") == 0 ? 0 : 1;
                }
                case PRESENT_EVERY: {
                    const char *v = env("ASTATINE_PRESENT_EVERY");
                    return v ? std::max(std::atoi(v), 1) : 1;
                }
                case PRESENT_DEFER: {
                    // Windows only by default (2026-12-09): it was measured there, where the screen gives a window
                    // image back ~190 us after showing it. Its fence path makes the CPU wait for that image every
                    // frame, and on Linux (NVIDIA) frame rates dropped with the build that first brought it there.
                    // Linux keeps the plain acquire, where only the GPU waits. ASTATINE_PRESENT_DEFER=1 or 0 forces it.
                    const char *v = env("ASTATINE_PRESENT_DEFER");
                    if (v && std::strcmp(v, "0") == 0) return 0;
                    if (v && *v) return 1;
#ifdef _WIN32
                    return 1;
#else
                    return 0;
#endif
                }
                case LEAF_CULL: {
                    const char *v = env("ASTATINE_LEAF_CULL");
                    return v && (std::strcmp(v, "0") == 0 || std::strcmp(v, "off") == 0) ? 0 : 1;
                }
                case FAR_GRASS: {
                    const char *v = env("ASTATINE_FAR_GRASS");
                    return v && (std::strcmp(v, "0") == 0 || std::strcmp(v, "off") == 0) ? 0 : 1;
                }
                case LEAF_LOD: {
                    const char *v = env("ASTATINE_LEAF_LOD");
                    if (!v || !*v) return 5;
                    if (std::strcmp(v, "off") == 0) return 0;
                    return std::max(0, std::atoi(v));
                }
                case PRESENT_GAP_US: {
                    // Windows charges every shown frame ~150-300 us on the GPU queue (windowed present), so above a
                    // few thousand FPS showing every frame becomes the frame rate's ceiling (~5,000). Frames are still
                    // drawn at full speed; only the newest one in each gap reaches the screen. Capped below
                    // MAX_UNSHOWN_NANOS. 0 = every frame the window gives an image for is shown, as before.
                    const char *v = env("ASTATINE_PRESENT_GAP_US");
                    if (!v || !*v) return 1000;
                    return std::clamp(std::atoi(v), 0, 1500);
                }
                case GROUP_LIGHT: {
                    const char *v = env("ASTATINE_GROUP_LIGHT");
                    return v && (std::strcmp(v, "0") == 0 || std::strcmp(v, "off") == 0) ? 0 : 1;
                }
                case SOLID_FACES: {
                    const char *v = env("ASTATINE_SOLID_FACES");
                    return v && (std::strcmp(v, "0") == 0 || std::strcmp(v, "off") == 0) ? 0 : 1;
                }
                case MERGE_NEAR: {
                    const char *v = env("ASTATINE_MERGE_NEAR");
                    return v && (std::strcmp(v, "1") == 0 || std::strcmp(v, "on") == 0) ? 1 : 0;
                }
                case SCREEN_HOLD: {
                    const char *v = env("ASTATINE_SCREEN_HOLD");
                    return v && (std::strcmp(v, "0") == 0 || std::strcmp(v, "off") == 0) ? 0 : 1;
                }
                case SCREEN_US: {
                    const char *v = env("ASTATINE_SCREEN_US");
                    return v ? std::max(0, std::atoi(v)) : 0;
                }
                case WHOLE_SHEETS: {
                    const char *v = env("ASTATINE_WHOLE_SHEETS");
                    return v ? (std::strcmp(v, "off") == 0 ? 0 : std::max(0, std::min(std::atoi(v), 2))) : 1;
                }
                case LATENCY: {
                    const char *v = env("ASTATINE_LATENCY");
                    return v && *v ? std::clamp(std::atoi(v), 0, 2) : 1;
                }
                case CIRCLE: {
                    const char *v = env("ASTATINE_CIRCLE");
                    return v && (std::strcmp(v, "0") == 0 || std::strcmp(v, "off") == 0) ? 0 : 1;
                }
                case FAIL_TERRAIN: {
                    const char *v = env("ASTATINE_FAIL_TERRAIN");
                    return v ? std::max(0, std::atoi(v)) : 0;
                }
                default: return 0;
            }
        }

        struct Init {
            Init() {
                for (int i = 0; i < COUNT; i++) values[i].store(initial(static_cast<Id>(i)), std::memory_order_relaxed);
            }
        };
    } // namespace

    std::atomic<int> values[COUNT];
    std::atomic<unsigned> generation{0};
    static Init init;

    bool set(const std::string &name, int value) {
        std::string key;
        for (char c: name) key += static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
        if (key.rfind("ASTATINE_", 0) == 0) key = key.substr(9);
        if (key == "ORDER") key = "NEAR_FIRST";
        for (int i = 0; i < COUNT; i++) {
            if (key == NAMES[i]) {
                values[i].store(value, std::memory_order_relaxed);
                generation.fetch_add(1, std::memory_order_relaxed);
                return true;
            }
        }
        return false;
    }

    std::string describe() {
        std::string out;
        for (int i = 0; i < COUNT; i++) {
            if (!out.empty()) out += ' ';
            out += NAMES[i];
            out += '=';
            out += std::to_string(values[i].load(std::memory_order_relaxed));
        }
        return out;
    }
} // namespace at::flags
