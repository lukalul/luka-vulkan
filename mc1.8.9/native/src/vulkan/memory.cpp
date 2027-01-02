#include "vulkan/memory.h"

#include <algorithm>

#include "core/error.h"
#include "vulkan/device.h"

#ifdef _WIN32
#include <windows.h>
#include <vulkan/vulkan_win32.h>
#endif

namespace at {
    MemoryAllocator::~MemoryAllocator() {
        for (auto &block: blocks) vkFreeMemory(device.handle, block->memory, nullptr);
        blocks.clear();
    }

    Allocation MemoryAllocator::allocate(const VkMemoryRequirements &requirements, VkMemoryPropertyFlags required,
                                         VkMemoryPropertyFlags preferred, bool linear, bool own) {
        u32 first = device.memoryType(requirements.memoryTypeBits, required, preferred);
        u64 size = requirements.size;
        u64 alignment = requirements.alignment;
        bool whole = own || size >= BLOCK_SIZE / 2;
        VkResult result = VK_ERROR_OUT_OF_DEVICE_MEMORY;
        // The preferred type first, then every other type that meets `required`. One type can be full while the card is
        // not: memory that is on the card and visible to the CPU is a 256 MB window on many cards, shared by every
        // program, and a second game beside this one finds it taken. The second round asks the types that were skipped
        // because they were full a moment ago.
        for (int round = 0; round < 2; round++) {
            for (u32 step = 0; step <= VK_MAX_MEMORY_TYPES; step++) {
                u32 type = step == 0 ? first : step - 1;
                if (step > 0 && (type == first || !device.memoryAllows(type, requirements.memoryTypeBits, required))) continue;
                if (!whole) {
                    for (auto &block: blocks) {
                        if (block->type != type || block->linear != linear) continue;
                        if (u64 offset = block->ranges.allocate(size, alignment); offset != RangeAllocator::FAILED) {
                            return Allocation{
                                .block = block.get(), .memory = block->memory, .offset = offset, .size = size,
                                .mapped = block->mapped ? block->mapped + offset : nullptr
                            };
                        }
                    }
                }
                VkDeviceMemory memory = VK_NULL_HANDLE;
                result = allocateMemory(type, whole ? size : BLOCK_SIZE, memory);
                if (result == VK_ERROR_OUT_OF_DEVICE_MEMORY || result == VK_ERROR_OUT_OF_HOST_MEMORY) continue;
                check(result, "vkAllocateMemory");
                if (whole) {
                    return Allocation{.block = nullptr, .memory = memory, .offset = 0, .size = size, .mapped = map(memory, type)};
                }
                auto &block = blocks.emplace_back(
                    std::make_unique<MemoryBlock>(memory, type, linear, BLOCK_SIZE, map(memory, type)));
                u64 offset = block->ranges.allocate(size, alignment);
                return Allocation{block.get(), block->memory, offset, size, block->mapped ? block->mapped + offset : nullptr};
            }
            fullUntil.fill({});
        }
        check(result, "vkAllocateMemory");
        return Allocation{};
    }

    void MemoryAllocator::release(const Allocation &allocation) {
        MemoryBlock *block = allocation.block;
        if (!block) {
            vkFreeMemory(device.handle, allocation.memory, nullptr);
            return;
        }
        block->ranges.release(allocation.offset, allocation.size);
        if (block->ranges.used == 0) {
            vkFreeMemory(device.handle, block->memory, nullptr);
            for (auto it = blocks.begin(); it != blocks.end(); ++it) {
                if (it->get() == block) {
                    blocks.erase(it);
                    break;
                }
            }
        }
    }

    VkResult MemoryAllocator::allocateMemory(u32 type, u64 size, VkDeviceMemory &memory) {
        auto now = std::chrono::steady_clock::now();
        if (now < fullUntil[type]) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        VkMemoryAllocateInfo info{.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        info.allocationSize = size;
        info.memoryTypeIndex = type;
        VkResult result = vkAllocateMemory(device.handle, &info, nullptr, &memory);
        if (result == VK_ERROR_OUT_OF_DEVICE_MEMORY || result == VK_ERROR_OUT_OF_HOST_MEMORY) fullUntil[type] = now + std::chrono::seconds(2);
        return result;
    }

    u8 *MemoryAllocator::map(VkDeviceMemory memory, u32 type) const {
        if (!(device.memoryFlags(type) & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)) return nullptr;
        void *pointer = nullptr;
        check(vkMapMemory(device.handle, memory, 0, VK_WHOLE_SIZE, 0, &pointer), "vkMapMemory");
        return static_cast<u8 *>(pointer);
    }

    GpuBuffer::GpuBuffer(const Device &device, MemoryAllocator &allocator, u64 size, VkBufferUsageFlags usage,
                         VkMemoryPropertyFlags required, VkMemoryPropertyFlags preferred, bool transferShared, bool own)
        : size(size), device(device), allocator(allocator) {
        VkBufferCreateInfo info{.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        info.size = size;
        info.usage = usage;
        info.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        u32 families[2] = {device.queueFamily, device.transferFamily};
        if (transferShared && device.transferQueue) {
            info.sharingMode = VK_SHARING_MODE_CONCURRENT;
            info.queueFamilyIndexCount = 2;
            info.pQueueFamilyIndices = families;
        }
        check(vkCreateBuffer(device.handle, &info, nullptr, &handle), "vkCreateBuffer");
        VkMemoryRequirements requirements;
        vkGetBufferMemoryRequirements(device.handle, handle, &requirements);
        try {
            allocation = allocator.allocate(requirements, required, preferred, true, own);
        } catch (...) {
            vkDestroyBuffer(device.handle, handle, nullptr); // luka: no leaked buffer when its memory cannot be had
            throw;
        }
        check(vkBindBufferMemory(device.handle, handle, allocation.memory, allocation.offset), "vkBindBufferMemory");
    }

    GpuBuffer::~GpuBuffer() {
        vkDestroyBuffer(device.handle, handle, nullptr);
        allocator.release(allocation);
    }

    // luka: OpenGL's default max level is 1000, and the level count a mod's picture gets comes from it. Vulkan refuses
    // more levels than the size has (a 1920x1080 picture has 11); NVIDIA lets it pass, other drivers may not.
    static u32 levelsFor(const ImageShape &shape, u32 levels) {
        u32 largest = std::max(std::max(shape.width, shape.height), shape.depth);
        u32 chain = 1;
        while (largest > 1) {
            largest >>= 1;
            chain++;
        }
        return std::max(1u, std::min(levels, chain));
    }

    GpuImage::GpuImage(const Device &device, MemoryAllocator &allocator, u32 width, u32 height, u32 levels,
                       VkFormat format,
                       VkImageAspectFlags aspect, VkImageUsageFlags usage)
        : GpuImage(device, allocator, ImageShape{.width = width, .height = height}, levels, format, aspect, usage) {
    }

    GpuImage::GpuImage(const Device &device, MemoryAllocator &allocator, const ImageShape &shape, u32 levels, VkFormat format,
                       VkImageAspectFlags aspect, VkImageUsageFlags usage)
        : width(shape.width), height(shape.height), depth(shape.depth), layers(shape.layers), levels(levelsFor(shape, levels)), format(format),
          aspect(aspect), viewType(shape.viewType), device(device), allocator(allocator) {
        VkImageCreateInfo info{.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        bool cube = viewType == VK_IMAGE_VIEW_TYPE_CUBE || viewType == VK_IMAGE_VIEW_TYPE_CUBE_ARRAY;
        info.flags = cube ? VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT : 0;
        info.imageType = viewType == VK_IMAGE_VIEW_TYPE_3D
                             ? VK_IMAGE_TYPE_3D
                             : viewType == VK_IMAGE_VIEW_TYPE_1D || viewType == VK_IMAGE_VIEW_TYPE_1D_ARRAY
                                   ? VK_IMAGE_TYPE_1D
                                   : VK_IMAGE_TYPE_2D;
        info.format = format;
        info.extent = {.width = width, .height = info.imageType == VK_IMAGE_TYPE_1D ? 1 : height, .depth = depth};
        info.mipLevels = this->levels;
        info.arrayLayers = layers;
        info.samples = VK_SAMPLE_COUNT_1_BIT;
        info.tiling = VK_IMAGE_TILING_OPTIMAL;
        info.usage = usage;
        info.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        info.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        check(vkCreateImage(device.handle, &info, nullptr, &handle), "vkCreateImage");
        VkMemoryRequirements requirements;
        vkGetImageMemoryRequirements(device.handle, handle, &requirements);
        try {
            allocation = allocator.allocate(requirements, 0, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, false);
        } catch (...) {
            vkDestroyImage(device.handle, handle, nullptr); // luka: no leaked image when its memory cannot be had
            throw;
        }
        try {
            check(vkBindImageMemory(device.handle, handle, allocation.memory, allocation.offset), "vkBindImageMemory");
            view = createView(this->levels);
        } catch (...) {
            vkDestroyImage(device.handle, handle, nullptr);
            allocator.release(allocation);
            throw;
        }
    }

    // luka: one level, colour aspect, memory that OpenGL can import (VK_KHR_external_memory_win32)
    GpuImage::GpuImage(const Device &device, MemoryAllocator &allocator, u32 width, u32 height, VkFormat format,
                       VkImageUsageFlags usage, bool exportable)
        : width(width), height(height), levels(1), format(format), aspect(VK_IMAGE_ASPECT_COLOR_BIT),
          device(device), allocator(allocator) {
        VkImageCreateInfo info{.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        info.imageType = VK_IMAGE_TYPE_2D;
        info.format = format;
        info.extent = {.width = width, .height = height, .depth = 1};
        info.mipLevels = 1;
        info.arrayLayers = 1;
        info.samples = VK_SAMPLE_COUNT_1_BIT;
        info.tiling = VK_IMAGE_TILING_OPTIMAL;
        info.usage = usage;
        info.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        info.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        check(vkCreateImage(device.handle, &info, nullptr, &handle), "vkCreateImage");
        VkMemoryRequirements requirements;
        vkGetImageMemoryRequirements(device.handle, handle, &requirements);
        try {
#ifdef _WIN32
            if (exportable) {
                u32 type = device.memoryType(requirements.memoryTypeBits, 0, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                VkExportMemoryAllocateInfo exportInfo{.sType = VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO};
                exportInfo.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
                VkMemoryDedicatedAllocateInfo dedicated{.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO};
                dedicated.image = handle;
                dedicated.pNext = &exportInfo;
                VkMemoryAllocateInfo allocateInfo{.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
                allocateInfo.pNext = &dedicated;
                allocateInfo.allocationSize = requirements.size;
                allocateInfo.memoryTypeIndex = type;
                VkDeviceMemory memory = VK_NULL_HANDLE;
                check(vkAllocateMemory(device.handle, &allocateInfo, nullptr, &memory), "vkAllocateMemory");
                allocation = Allocation{.block = nullptr, .memory = memory, .offset = 0, .size = requirements.size, .mapped = nullptr};
                exportSize = requirements.size;
                auto getHandle = reinterpret_cast<PFN_vkGetMemoryWin32HandleKHR>(
                    vkGetDeviceProcAddr(device.handle, "vkGetMemoryWin32HandleKHR"));
                if (!getHandle) fail("vkGetMemoryWin32HandleKHR is missing");
                VkMemoryGetWin32HandleInfoKHR handleInfo{.sType = VK_STRUCTURE_TYPE_MEMORY_GET_WIN32_HANDLE_INFO_KHR};
                handleInfo.memory = memory;
                handleInfo.handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
                HANDLE shared = nullptr;
                check(getHandle(device.handle, &handleInfo, &shared), "vkGetMemoryWin32HandleKHR");
                exportHandle = shared;
            } else
#endif
            {
                allocation = allocator.allocate(requirements, 0, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, false, true);
            }
        } catch (...) {
            vkDestroyImage(device.handle, handle, nullptr);
            if (allocation.memory) allocator.release(allocation);
            throw;
        }
        try {
            check(vkBindImageMemory(device.handle, handle, allocation.memory, allocation.offset), "vkBindImageMemory");
            view = createView(1);
        } catch (...) {
            vkDestroyImage(device.handle, handle, nullptr);
            allocator.release(allocation);
            throw;
        }
    }

    GpuImage::~GpuImage() {
        vkDestroyImageView(device.handle, view, nullptr);
        vkDestroyImage(device.handle, handle, nullptr);
        allocator.release(allocation);
    }

    VkSemaphore createExportableSemaphore(const Device &device, void **win32Handle) {
        if (win32Handle) *win32Handle = nullptr;
#ifdef _WIN32
        VkExportSemaphoreCreateInfo exportInfo{.sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO};
        exportInfo.handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT;
        VkSemaphoreCreateInfo info{.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        info.pNext = &exportInfo;
        VkSemaphore semaphore = VK_NULL_HANDLE;
        check(vkCreateSemaphore(device.handle, &info, nullptr, &semaphore), "vkCreateSemaphore");
        auto getHandle = reinterpret_cast<PFN_vkGetSemaphoreWin32HandleKHR>(
            vkGetDeviceProcAddr(device.handle, "vkGetSemaphoreWin32HandleKHR"));
        if (!getHandle) {
            vkDestroySemaphore(device.handle, semaphore, nullptr);
            fail("vkGetSemaphoreWin32HandleKHR is missing");
        }
        VkSemaphoreGetWin32HandleInfoKHR handleInfo{.sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_WIN32_HANDLE_INFO_KHR};
        handleInfo.semaphore = semaphore;
        handleInfo.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT;
        HANDLE shared = nullptr;
        VkResult result = getHandle(device.handle, &handleInfo, &shared);
        if (result != VK_SUCCESS) {
            vkDestroySemaphore(device.handle, semaphore, nullptr);
            check(result, "vkGetSemaphoreWin32HandleKHR");
        }
        if (win32Handle) *win32Handle = shared;
        return semaphore;
#else
        (void) device;
        return VK_NULL_HANDLE;
#endif
    }

    VkImageView GpuImage::createView(u32 levelCount) const {
        VkImageViewCreateInfo info{.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        info.image = handle;
        info.viewType = viewType;
        info.format = format;
        info.subresourceRange = {.aspectMask = aspect, .baseMipLevel = 0, .levelCount = levelCount, .baseArrayLayer = 0, .layerCount = layers};
        VkImageView created;
        check(vkCreateImageView(device.handle, &info, nullptr, &created), "vkCreateImageView");
        return created;
    }

    void GpuImage::destroyView(VkImageView target) const {
        vkDestroyImageView(device.handle, target, nullptr);
    }
} // namespace at
