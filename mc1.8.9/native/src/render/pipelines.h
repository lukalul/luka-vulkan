#pragma once

#include "core/common.h"
#include "core/vk.h"
#include "memory/u64_map.h"

#include <atomic>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace at {
    class Device;
    class PipelineCache;
    class RenderPassType;
    class VertexLayouts;
    struct VertexLayout;

    class CustomPrograms;

    class ShaderLibrary {
    public:
        explicit ShaderLibrary(const Device &device);

        ~ShaderLibrary();

        // luka: mods' own GLSL programs
        CustomPrograms &custom() { return *customPrograms; }

        VkShaderModule vertex(u32 mask, bool flat);

        VkShaderModule fragment(bool flat, bool bindless, bool noDiscard = false);

        VkShaderModule program(u32 kind, bool bindless);

        VkShaderModule terrainVertex();

        VkShaderModule terrainFastVertex(bool greedy = false);

        VkShaderModule terrainFastFragment(bool noDiscard, bool greedy = false);

        void preload(bool bindless);

    private:
        VkShaderModule module(const std::string &module_name);

        const Device &device;
        // the pipeline workers and the render thread both create modules
        std::mutex modulesLock;
        std::unordered_map<std::string, VkShaderModule> modules;
        std::unique_ptr<CustomPrograms> customPrograms;
    };

    class Pipelines {
    public:
        Pipelines(const Device &device, ShaderLibrary &shaders, std::string cacheFile);

        ~Pipelines();

        AT_INLINE VkPipeline get(u64 key, const VertexLayout &vertexLayout, RenderPassType &pass) {
            u64 found = pipelines.get(key);
            if (AT_LIKELY(found != 0)) return reinterpret_cast<VkPipeline>(found);
            return create(key, vertexLayout, pass);
        }

        void prewarm(VertexLayouts &layouts, RenderPassType *const (&passes)[3]);

        void save() const;

        void stop();

        /** The file the pipelines are kept in; a shader pack's go into another one beside it. */
        [[nodiscard]] const std::string &file() const { return cacheFile; }

        VkDescriptorSetLayout frameSetLayout = VK_NULL_HANDLE;
        VkDescriptorSetLayout textureSetLayout = VK_NULL_HANDLE;
        VkPipelineLayout layout = VK_NULL_HANDLE;

    private:
        struct Recipe {
            u64 key;
            const VertexLayout *layout;
            RenderPassType *pass;
        };

        AT_NOINLINE VkPipeline create(u64 key, const VertexLayout &vertexLayout, RenderPassType &pass);

        VkPipeline compile(u64 key, const VertexLayout &vertexLayout, RenderPassType &pass) const;

        void saveKeys();

        void integrate();

        void work();

        const Device &device;
        ShaderLibrary &shaders;
        std::string cacheFile;
        std::unique_ptr<PipelineCache> cache;
        std::vector<char> savedKeys;
        U64Map pipelines{256};

        mutable std::mutex lock;
        std::condition_variable compiled;
        std::condition_variable queued;
        std::deque<Recipe> queue;
        std::unordered_set<u64> pending;
        std::vector<std::pair<u64, VkPipeline> > ready;
        std::atomic<bool> hasReady{false};
        std::vector<u64> known;
        std::unordered_set<u64> knownSet;
        std::unordered_map<u32, const VertexLayout *> knownLayouts; // the vertex layouts the known keys name
        std::unordered_set<u64> dead; // render thread: the driver cannot make these, not tried again every frame
        bool stopping = false;
        std::vector<std::thread> workers;
    };
} // namespace at
