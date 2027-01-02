#pragma once

#include "core/common.h"
#include "core/vk.h"
#include "memory/range_allocator.h"

#include <array>
#include <chrono>
#include <memory>
#include <vector>

namespace at {
    class Device;

    struct MemoryBlock {
        VkDeviceMemory memory = VK_NULL_HANDLE;
        u32 type = 0;
        bool linear = false;
        u8 *mapped = nullptr;
        RangeAllocator ranges;

        MemoryBlock(VkDeviceMemory memory, u32 type, bool linear, u64 size, u8 *mapped)
            : memory(memory), type(type), linear(linear), mapped(mapped), ranges(size) {
        }
    };

    struct Allocation {
        MemoryBlock *block = nullptr;
        VkDeviceMemory memory = VK_NULL_HANDLE;
        u64 offset = 0;
        u64 size = 0;
        u8 *mapped = nullptr;
    };

    class MemoryAllocator {
    public:
        explicit MemoryAllocator(const Device &device) : device(device) {
        }

        ~MemoryAllocator();

        Allocation allocate(const VkMemoryRequirements &requirements, VkMemoryPropertyFlags required,
                            VkMemoryPropertyFlags preferred, bool linear, bool own = false);

        void release(const Allocation &allocation);

    private:
        static constexpr u64 BLOCK_SIZE = 64ull << 20;

        [[nodiscard]] VkResult allocateMemory(u32 type, u64 size, VkDeviceMemory &memory);

        u8 *map(VkDeviceMemory memory, u32 type) const;

        const Device &device;
        std::vector<std::unique_ptr<MemoryBlock> > blocks;
        // a memory type that was full is not asked again before this time, so a full type costs one failed call, not one per allocation
        std::array<std::chrono::steady_clock::time_point, VK_MAX_MEMORY_TYPES> fullUntil{};
    };

    class GpuBuffer {
    public:
        GpuBuffer(const Device &device, MemoryAllocator &allocator, u64 size, VkBufferUsageFlags usage,
                  VkMemoryPropertyFlags required, VkMemoryPropertyFlags preferred = 0, bool transferShared = false,
                  bool own = false); // own: exactly its size of memory instead of a place in a shared block

        ~GpuBuffer();

        GpuBuffer(const GpuBuffer &) = delete;

        GpuBuffer &operator=(const GpuBuffer &) = delete;

        [[nodiscard]] u8 *mapped() const { return allocation.mapped; }

        VkBuffer handle = VK_NULL_HANDLE;
        u64 size;

    private:
        const Device &device;
        MemoryAllocator &allocator;
        Allocation allocation;
    };

    struct ImageShape {
        u32 width;
        u32 height;
        u32 depth = 1;
        u32 layers = 1;
        VkImageViewType viewType = VK_IMAGE_VIEW_TYPE_2D;
    };

    class GpuImage {
    public:
        GpuImage(const Device &device, MemoryAllocator &allocator, u32 width, u32 height, u32 levels, VkFormat format,
                 VkImageAspectFlags aspect, VkImageUsageFlags usage);

        GpuImage(const Device &device, MemoryAllocator &allocator, const ImageShape &shape, u32 levels, VkFormat format,
                 VkImageAspectFlags aspect, VkImageUsageFlags usage);

        // luka: one level, colour aspect; exportable: memory that OpenGL can import (VK_KHR_external_memory_win32)
        GpuImage(const Device &device, MemoryAllocator &allocator, u32 width, u32 height, VkFormat format,
                 VkImageUsageFlags usage, bool exportable);

        ~GpuImage();

        GpuImage(const GpuImage &) = delete;

        GpuImage &operator=(const GpuImage &) = delete;

        [[nodiscard]] VkImageView createView(u32 levelCount) const;

        void destroyView(VkImageView target) const;

        // luka: the shared NT handle of an exportable image's memory (0 when not exportable or not Windows)
        [[nodiscard]] void *win32Handle() const { return exportHandle; }

        [[nodiscard]] u64 memorySize() const { return exportSize; }

        VkImage handle = VK_NULL_HANDLE;
        VkImageView view = VK_NULL_HANDLE;
        u32 width;
        u32 height;
        u32 depth = 1;
        u32 layers = 1;
        u32 levels;
        VkFormat format;
        VkImageAspectFlags aspect;
        VkImageViewType viewType = VK_IMAGE_VIEW_TYPE_2D;

    private:
        const Device &device;
        MemoryAllocator &allocator;
        Allocation allocation;
        void *exportHandle = nullptr;
        u64 exportSize = 0;
    };

    // luka: a binary semaphore OpenGL can import (VK_KHR_external_semaphore_win32); the handle is the caller's to close
    VkSemaphore createExportableSemaphore(const Device &device, void **win32Handle);
} // namespace at
