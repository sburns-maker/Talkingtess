#include <dlfcn.h>
#include <vulkan/vulkan_core.h>

// Resolves Vulkan 1.1 vkGetPhysicalDeviceFeatures2 (or KHR alias) dynamically at runtime
// so libggml-vulkan.so links cleanly at minSdk 26 without modifying the llama.cpp submodule.
extern "C" __attribute__((visibility("hidden"))) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceFeatures2(
    VkPhysicalDevice physicalDevice,
    VkPhysicalDeviceFeatures2* pFeatures
) {
    using PFN = PFN_vkGetPhysicalDeviceFeatures2;
    static PFN fn = []() -> PFN {
        void* handle = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        if (!handle) return nullptr;
        auto p = reinterpret_cast<PFN>(dlsym(handle, "vkGetPhysicalDeviceFeatures2"));
        if (!p) {
            p = reinterpret_cast<PFN>(dlsym(handle, "vkGetPhysicalDeviceFeatures2KHR"));
        }
        return p;
    }();
    if (fn) {
        fn(physicalDevice, pFeatures);
    }
}
