/* Loaded only by the disposable guest probe process. Resolve Vulkan in the
 * guest's loader namespace, not Android's, and reject a software fallback. */
#include <dlfcn.h>
#include <stdio.h>
#include <unistd.h>
#include <vulkan/vulkan.h>

static void fail(const char *stage, int result) {
    dprintf(2, "MagicDesk Venus: %s (%d)\n", stage, result);
    _exit(1);
}

__attribute__((constructor)) static void probe(void) {
    void *lib = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
    if (!lib) { dprintf(2, "MagicDesk Venus: %s\n", dlerror()); _exit(1); }
    PFN_vkGetInstanceProcAddr get = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
    if (!get) fail("Vulkan loader missing vkGetInstanceProcAddr", -1);
    PFN_vkCreateInstance create = (PFN_vkCreateInstance)get(NULL, "vkCreateInstance");
    if (!create) fail("Vulkan loader missing vkCreateInstance", -1);
    const VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_2};
    const VkInstanceCreateInfo ci = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app};
    VkInstance instance;
    VkResult r = create(&ci, NULL, &instance);
    if (r) fail("guest vkCreateInstance; check ICD dependencies", r);
    PFN_vkEnumeratePhysicalDevices enumerate = (PFN_vkEnumeratePhysicalDevices)get(instance, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties2 properties = (PFN_vkGetPhysicalDeviceProperties2)get(instance, "vkGetPhysicalDeviceProperties2");
    if (!enumerate || !properties) fail("Vulkan device queries unavailable", -1);
    uint32_t count = 1;
    VkPhysicalDevice device;
    r = enumerate(instance, &count, &device);
    if ((r != VK_SUCCESS && r != VK_INCOMPLETE) || !count) fail("no Venus device", r);
    VkPhysicalDeviceDriverProperties driver = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES};
    VkPhysicalDeviceProperties2 p = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2, .pNext = &driver};
    properties(device, &p);
    if (driver.driverID != VK_DRIVER_ID_MESA_VENUS || p.properties.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU)
        fail("not a hardware Venus device", driver.driverID);
    dprintf(1, "MagicDesk Venus: GPU %.*s\n", VK_MAX_PHYSICAL_DEVICE_NAME_SIZE, p.properties.deviceName);
    _exit(0);
}
