#pragma once

#include "core/common.h"
#include "core/vk.h"

#include <string>
#include <vector>

namespace at {
    class Instance;

    inline constexpr u32 QUALCOMM = 0x5143; // vendor id

    class Device {
    public:
        Device(const Instance &instance, VkSurfaceKHR surface);

        ~Device();

        Device(const Device &) = delete;

        Device &operator=(const Device &) = delete;

        u32 memoryType(u32 typeBits, VkMemoryPropertyFlags required, VkMemoryPropertyFlags preferred = 0) const;

        /**
         * What memory written every frame should be, besides visible and coherent. On Qualcomm: cached. The game runs
         * translated from x64 there, and small writes to uncached memory are very slow then.
         * ASTATINE_CACHED_STREAMS: 0 = never, 1 = on Qualcomm (default), 2 = always, system memory too (for tests).
         */
        [[nodiscard]] VkMemoryPropertyFlags streamMemory() const;
        [[nodiscard]] int cachedStreams() const;

        VkMemoryPropertyFlags memoryFlags(u32 type) const { return memory.memoryTypes[type].propertyFlags; }

        bool memoryAllows(u32 type, u32 typeBits, VkMemoryPropertyFlags required) const {
            return type < memory.memoryTypeCount && (typeBits & (1u << type)) && (memoryFlags(type) & required) == required &&
                   memoryUsable(type, required);
        }

        // Types that need a feature which is never enabled (protected memory, AMD device-coherent memory) are not
        // allocated from: vkAllocateMemory on them is not allowed and some drivers crash instead of failing.
        bool memoryUsable(u32 type, VkMemoryPropertyFlags required) const {
            constexpr VkMemoryPropertyFlags NEEDS_FEATURE = VK_MEMORY_PROPERTY_PROTECTED_BIT | 0x40u | 0x80u;
            VkMemoryPropertyFlags flags = memoryFlags(type);
            if (flags & NEEDS_FEATURE) return false;
            return !(flags & VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT) || (required & VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT);
        }
        void waitIdle() const { vkDeviceWaitIdle(handle); }

        VkPhysicalDevice physical = VK_NULL_HANDLE;
        VkDevice handle = VK_NULL_HANDLE;
        VkQueue queue = VK_NULL_HANDLE;
        u32 queueFamily = 0;
        VkQueue transferQueue = VK_NULL_HANDLE;
        u32 transferFamily = ~0u;
        std::string name;
        u32 driverVersion = 0;
        u32 apiVersion = 0;
        std::vector<std::string> enabledExtensions;
        std::vector<std::string> enabledFeatures;
        u32 vendorId = 0;
        VkFormat depthFormat = VK_FORMAT_UNDEFINED;
        VkImageAspectFlags depthAspect = 0;
        VkFormat packDepthFormat = VK_FORMAT_UNDEFINED;
        bool wideLines = false;
        bool triangleFans = true;
        bool inPassClears = true;
        bool logicOp = false;
        bool multiDrawIndirect = false;
        u32 maxDrawIndirectCount = 1;
        bool bindless = false;
        bool runtimeDescriptorArray = false;
        bool independentBlend = false;
        bool geometryShader = false;
        bool tessellationShader = false;
        bool shaderStores = false;
        bool interop = false;
        // R16G16B16A16_SFLOAT can be drawn into, blended and sampled; without it float targets are made 8-bit
        bool floatTargets = true;
        // luka: VK_EXT_full_screen_exclusive enabled, so the swapchain can forbid exclusive fullscreen (ASTATINE_FSE=off)
        bool fullScreenExclusiveOff = false;
        bool creationFeedback = false; // ASTATINE_PIPELINE_LOG=1: the driver says which pipelines came from the cache
        u8 luid[8] = {};
        u32 bindlessCapacity = 0;
        float lineWidthMax = 1.0f;
        u32 maxImageDimension = 0;
        float maxSamplerLodBias = 0.0f;
        float maxAnisotropy = 1.0f;
        u64 uniformAlignment = 256;
        u64 storageAlignment = 256;
        u32 maxColorAttachments = 4;
        u32 maxUniformBufferRange = 16384;
        double timestampPeriod = 0.0;
        u64 timestampMask = 0;
        mutable u64 gpuNanos = 0;
        VkPhysicalDeviceMemoryProperties memory{};

    private:
        [[nodiscard]] bool supportsDepth(VkFormat format) const;
    };
} // namespace at
