#include "vulkan_internal.h"
#include <android/hardware_buffer.h>
#include <android/native_window.h>
#include <media/NdkImageReader.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>

static unsigned configurations;
static PFN_vkGetPhysicalDeviceSurfaceFormatsKHR real_formats;
static PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR real_caps;
static PFN_vkGetSwapchainImagesKHR real_images;
static uint32_t image_count;

/* Keep the real formats and GPU handles, but put the usable formats after a long prefix. */
static VKAPI_ATTR VkResult VKAPI_CALL wide_formats(VkPhysicalDevice gpu, VkSurfaceKHR surface,
        uint32_t *count, VkSurfaceFormatKHR *formats) {
    const uint32_t prefix = 40;
    if (!formats) {
        VkResult status = real_formats(gpu, surface, count, NULL);
        if (!status) *count += prefix;
        return status;
    }
    uint32_t used = *count < prefix ? *count : prefix;
    for (unsigned i = 0; i < used; ++i) formats[i] = (VkSurfaceFormatKHR){.format = VK_FORMAT_R5G6B5_UNORM_PACK16};
    if (*count <= prefix) return VK_INCOMPLETE;
    *count -= prefix;
    VkResult status = real_formats(gpu, surface, count, formats + prefix);
    *count += prefix;
    return status;
}

static VKAPI_ATTR VkResult VKAPI_CALL wide_caps(VkPhysicalDevice gpu, VkSurfaceKHR surface,
        VkSurfaceCapabilitiesKHR *caps) {
    VkResult status = real_caps(gpu, surface, caps);
    if (!status && (!caps->maxImageCount || caps->maxImageCount >= 9) && caps->minImageCount < 9)
        caps->minImageCount = 9;
    return status;
}

static VKAPI_ATTR VkResult VKAPI_CALL count_images(VkDevice device, VkSwapchainKHR swapchain,
        uint32_t *count, VkImage *images) {
    VkResult status = real_images(device, swapchain, count, images);
    if (!status && images) image_count = *count;
    return status;
}
int32_t __real_ANativeWindow_setBuffersGeometry(ANativeWindow *, int32_t, int32_t, int32_t);
int32_t __wrap_ANativeWindow_setBuffersGeometry(ANativeWindow *window, int32_t width, int32_t height, int32_t format) {
    ++configurations;
    return __real_ANativeWindow_setBuffersGeometry(window, width, height, format);
}

int main(int argc, char **argv) {
    bool software = argc == 2 && !strcmp(argv[1], "--software");
    bool wide = argc == 2 && !strcmp(argv[1], "--wide");
    AImageReader *reader;
    assert(AImageReader_newWithUsage(32, 32, AIMAGE_FORMAT_RGBA_8888,
        AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, 2, &reader) == AMEDIA_OK);
    ANativeWindow *window;
    assert(AImageReader_getWindow(reader, &window) == AMEDIA_OK);
    MdgDevice *device = mdg_device_create(software);
    MdgSurface *surface = mdg_surface_create(device, window);
    assert(surface);
    int result = 0;
    for (unsigned i = 0; i < 6; ++i) {
        unsigned edge = i < 4 ? 32 : 24;
        MdgImage *target = mdg_surface_acquire(surface, edge, edge);
        assert(target);
        if (wide && i == 0 && (!target->gpu || !((Image *)target->gpu)->swapchain)) {
            result = 77; /* No native WSI control on this device. */
            break;
        }
        if (wide && i >= 4) assert(target->gpu && ((Image *)target->gpu)->swapchain && image_count);
        unsigned red = i % 2;
        MdgPass *pass = mdg_pass_begin(device, target, (float[]){red, 0, 1 - red, 1}, false);
        assert(pass && mdg_pass_submit_when_ready(pass) && mdg_surface_present(surface));
        AImage *image;
        assert(AImageReader_acquireNextImage(reader, &image) == AMEDIA_OK);
        AHardwareBuffer *buffer;
        assert(AImage_getHardwareBuffer(image, &buffer) == AMEDIA_OK);
        AHardwareBuffer_Desc desc;
        AHardwareBuffer_describe(buffer, &desc);
        assert(desc.width == mdg_image_width(target) && desc.height == mdg_image_height(target));
        if (software) assert(desc.width == edge && desc.height == edge);
        uint8_t *pixel;
        assert(!AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, NULL, (void **)&pixel));
        assert(pixel[0] == 255 * red && !pixel[1] && pixel[2] == 255 * (1 - red) && pixel[3] == 255);
        assert(!AHardwareBuffer_unlock(buffer, NULL));
        AImage_delete(image);
        assert(software ? configurations == 1u + (i >= 4) : configurations <= 1u + (i >= 4));
        if (wide && i == 3) {
            Gpu *gpu = device->gpu;
            real_formats = gpu->GetPhysicalDeviceSurfaceFormatsKHR;
            real_caps = gpu->GetPhysicalDeviceSurfaceCapabilitiesKHR;
            real_images = gpu->GetSwapchainImagesKHR;
            gpu->GetPhysicalDeviceSurfaceFormatsKHR = wide_formats;
            gpu->GetPhysicalDeviceSurfaceCapabilitiesKHR = wide_caps;
            gpu->GetSwapchainImagesKHR = count_images;
        }
    }
    if (wide && !result) printf("Resized WSI: %u real swapchain images with extended format list\n", image_count);
    printf("%s: %u buffer configurations for six frames and two requested sizes\n", mdg_device_name(device), configurations);
    mdg_surface_destroy(surface);
    mdg_device_destroy(device);
    AImageReader_delete(reader);
    return result;
}
