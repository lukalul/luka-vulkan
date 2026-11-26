#pragma once

#include <vulkan/vulkan.h>

#include <cstdlib>
#include <cstring>

namespace at {
    // luka test switch: ASTATINE_FSE=off asks the driver never to turn the window into exclusive fullscreen
    // (VK_EXT_full_screen_exclusive, DISALLOWED). A borderless window that covers the monitor can otherwise be made
    // exclusive by the driver, and screen-capture tools then treat the game as exclusive fullscreen.
    inline bool fullScreenExclusiveOffWanted() {
        static const bool wanted = [] {
            const char *value = std::getenv("ASTATINE_FSE");
            return value && std::strcmp(value, "off") == 0;
        }();
        return wanted;
    }

    // set by Instance when VK_KHR_get_surface_capabilities2 (needed by VK_EXT_full_screen_exclusive) is enabled
    inline bool surfaceCapabilities2Enabled = false;
}

#define AT_VK_GLOBAL_FUNCTIONS(X) \
    X(vkCreateInstance) \
    X(vkEnumerateInstanceExtensionProperties) \
    X(vkEnumerateInstanceLayerProperties)

#define AT_VK_INSTANCE_FUNCTIONS(X) \
    X(vkDestroyInstance) \
    X(vkEnumeratePhysicalDevices) \
    X(vkGetPhysicalDeviceProperties) \
    X(vkGetPhysicalDeviceFeatures) \
    X(vkGetPhysicalDeviceMemoryProperties) \
    X(vkGetPhysicalDeviceQueueFamilyProperties) \
    X(vkGetPhysicalDeviceFormatProperties) \
    X(vkGetPhysicalDeviceImageFormatProperties) \
    X(vkEnumerateDeviceExtensionProperties) \
    X(vkCreateDevice) \
    X(vkGetDeviceProcAddr)

// luka: the window functions are optional, a headless game (no window) has no surface extension
#define AT_VK_OPTIONAL_INSTANCE_FUNCTIONS(X) \
    X(vkGetPhysicalDeviceSurfaceSupportKHR) \
    X(vkGetPhysicalDeviceSurfaceCapabilitiesKHR) \
    X(vkGetPhysicalDeviceSurfaceFormatsKHR) \
    X(vkGetPhysicalDeviceSurfacePresentModesKHR) \
    X(vkGetPhysicalDeviceFeatures2KHR) \
    X(vkGetPhysicalDeviceProperties2KHR) \
    X(vkCreateDebugUtilsMessengerEXT) \
    X(vkDestroyDebugUtilsMessengerEXT)

#define AT_VK_DEVICE_FUNCTIONS(X) \
    X(vkDestroyDevice) \
    X(vkGetDeviceQueue) \
    X(vkDeviceWaitIdle) \
    X(vkQueueSubmit) \
    X(vkQueueWaitIdle) \
    X(vkAllocateMemory) \
    X(vkFreeMemory) \
    X(vkMapMemory) \
    X(vkUnmapMemory) \
    X(vkCreateBuffer) \
    X(vkDestroyBuffer) \
    X(vkGetBufferMemoryRequirements) \
    X(vkBindBufferMemory) \
    X(vkCreateImage) \
    X(vkDestroyImage) \
    X(vkGetImageMemoryRequirements) \
    X(vkBindImageMemory) \
    X(vkCreateImageView) \
    X(vkDestroyImageView) \
    X(vkCreateSampler) \
    X(vkDestroySampler) \
    X(vkCreateShaderModule) \
    X(vkDestroyShaderModule) \
    X(vkCreatePipelineCache) \
    X(vkDestroyPipelineCache) \
    X(vkGetPipelineCacheData) \
    X(vkCreateGraphicsPipelines) \
    X(vkDestroyPipeline) \
    X(vkCreatePipelineLayout) \
    X(vkDestroyPipelineLayout) \
    X(vkCreateDescriptorSetLayout) \
    X(vkDestroyDescriptorSetLayout) \
    X(vkCreateDescriptorPool) \
    X(vkDestroyDescriptorPool) \
    X(vkAllocateDescriptorSets) \
    X(vkFreeDescriptorSets) \
    X(vkUpdateDescriptorSets) \
    X(vkCreateRenderPass) \
    X(vkDestroyRenderPass) \
    X(vkCreateFramebuffer) \
    X(vkDestroyFramebuffer) \
    X(vkCreateCommandPool) \
    X(vkDestroyCommandPool) \
    X(vkResetCommandPool) \
    X(vkAllocateCommandBuffers) \
    X(vkBeginCommandBuffer) \
    X(vkEndCommandBuffer) \
    X(vkCreateFence) \
    X(vkDestroyFence) \
    X(vkResetFences) \
    X(vkWaitForFences) \
    X(vkGetFenceStatus) \
    X(vkCreateSemaphore) \
    X(vkDestroySemaphore) \
    X(vkCmdBindPipeline) \
    X(vkCmdSetViewport) \
    X(vkCmdSetScissor) \
    X(vkCmdSetLineWidth) \
    X(vkCmdSetDepthBias) \
    X(vkCmdBindDescriptorSets) \
    X(vkCmdPushConstants) \
    X(vkCreateComputePipelines) \
    X(vkCmdDispatch) \
    X(vkCmdDispatchIndirect) \
    X(vkCreateBufferView) \
    X(vkDestroyBufferView) \
    X(vkCmdFillBuffer) \
    X(vkCmdBindIndexBuffer) \
    X(vkCmdBindVertexBuffers) \
    X(vkCmdDraw) \
    X(vkCmdDrawIndexed) \
    X(vkCmdDrawIndirect) \
    X(vkCmdDrawIndexedIndirect) \
    X(vkCmdCopyBuffer) \
    X(vkCmdCopyImage) \
    X(vkCmdBlitImage) \
    X(vkCmdCopyBufferToImage) \
    X(vkCmdCopyImageToBuffer) \
    X(vkCmdClearAttachments) \
    X(vkCmdClearColorImage) \
    X(vkCmdClearDepthStencilImage) \
    X(vkCmdPipelineBarrier) \
    X(vkCreateQueryPool) \
    X(vkDestroyQueryPool) \
    X(vkGetQueryPoolResults) \
    X(vkCmdResetQueryPool) \
    X(vkCmdWriteTimestamp) \
    X(vkCmdBeginRenderPass) \
    X(vkCmdEndRenderPass)

// luka: the swapchain functions are optional, a headless game (no window) has no swapchain extension
#define AT_VK_OPTIONAL_DEVICE_FUNCTIONS(X) \
    X(vkCreateSwapchainKHR) \
    X(vkDestroySwapchainKHR) \
    X(vkGetSwapchainImagesKHR) \
    X(vkAcquireNextImageKHR) \
    X(vkQueuePresentKHR) \
    X(vkCmdPushDescriptorSetKHR) \
    X(vkCmdDrawMultiEXT) \
    X(vkCmdDrawMultiIndexedEXT) \
    X(vkGetDescriptorSetLayoutSupportKHR) \
    X(vkSetDebugUtilsObjectNameEXT)

namespace at::vk {
#define AT_VK_DECLARE(name) extern PFN_##name name;
    AT_VK_GLOBAL_FUNCTIONS(AT_VK_DECLARE)
    AT_VK_INSTANCE_FUNCTIONS(AT_VK_DECLARE)
    AT_VK_OPTIONAL_INSTANCE_FUNCTIONS(AT_VK_DECLARE)
    AT_VK_DEVICE_FUNCTIONS(AT_VK_DECLARE)
    AT_VK_OPTIONAL_DEVICE_FUNCTIONS(AT_VK_DECLARE)
#undef AT_VK_DECLARE

    void loadGlobal(PFN_vkGetInstanceProcAddr getInstanceProcAddr);

    void loadInstance(VkInstance instance);

    void loadDevice(VkDevice device);
} // namespace at::vk

using namespace at::vk;
