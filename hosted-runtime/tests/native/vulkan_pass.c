#include "vulkan_internal.h"
#include <assert.h>
#include <stdio.h>

static char device_id, pool_id, command_id;
static unsigned allocated, released;

static VKAPI_ATTR VkResult VKAPI_CALL allocate(VkDevice device, const VkCommandBufferAllocateInfo *info,
        VkCommandBuffer *commands) {
    assert(device == (VkDevice)&device_id && info->commandPool == (VkCommandPool)&pool_id);
    assert(info->commandBufferCount == 1);
    ++allocated;
    *commands = (VkCommandBuffer)&command_id;
    return VK_SUCCESS;
}

static VKAPI_ATTR void VKAPI_CALL release(VkDevice device, VkCommandPool pool,
        uint32_t count, const VkCommandBuffer *commands) {
    assert(device == (VkDevice)&device_id && pool == (VkCommandPool)&pool_id);
    assert(count == 1 && *commands == (VkCommandBuffer)&command_id);
    ++released;
}

static VKAPI_ATTR VkResult VKAPI_CALL fail_fence(VkDevice device, const VkFenceCreateInfo *info,
        const VkAllocationCallbacks *allocator, VkFence *fence) {
    (void)device; (void)info; (void)allocator;
    *fence = VK_NULL_HANDLE;
    return VK_ERROR_OUT_OF_HOST_MEMORY;
}

int main(void) {
    Gpu gpu = {.device = (VkDevice)&device_id, .pool = (VkCommandPool)&pool_id,
        .AllocateCommandBuffers = allocate, .FreeCommandBuffers = release, .CreateFence = fail_fence};
    MdgDevice device = {.gpu = &gpu};
    Image native = {.attachment = true};
    MdgImage target = {.device = &device, .gpu = &native};
    MdgPass *pass = &device.passes[0];
    pass->device = &device;
    pass->target = &target;
    for (unsigned i = 1; i <= 32; ++i) {
        assert(!mdg_vk_submit(pass));
        assert(!pass->gpu && allocated == i && released == i);
    }
    puts("Partial Vulkan pass allocations released before each retry");
}
