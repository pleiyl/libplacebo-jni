// A Vulkan layer that records when each presented frame reached the screen.
//
// It gives every present an id through VK_KHR_present_id and has one thread per
// swapchain wait for it with VK_KHR_present_wait. The application around it does
// not have to know, so this can sit under any Vulkan program. A program that
// wants the numbers loads the same library and calls probe_drain().
//
// With PXTEST_FAKE_SCREEN=1 a made up 120 Hz screen stands in for the real one, so
// that all of this can be tried where the driver cannot report anything.
//
// Times are CLOCK_MONOTONIC in nanoseconds, the clock behind System.nanoTime().

#define _GNU_SOURCE
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <vulkan/vulkan.h>
#include <vulkan/vk_layer.h>

#define EXPORT __attribute__((visibility("default")))

enum { STATUS_SHOWN = 0, STATUS_NOT_REPORTED = 1, STATUS_UNSUPPORTED = 2 };

struct probe_present {
    uint64_t id;
    int64_t called_ns; // when vkQueuePresentKHR was entered
    int64_t shown_ns;  // when the wait for it returned
    int64_t status;
};

struct probe_info {
    int32_t can_wait;
    int32_t present_mode;
    int32_t min_images;
    int32_t format;
    int32_t color_space;
    int32_t width;
    int32_t height;
    int32_t swapchains;
};

#define QUEUE_SIZE 256
#define RECORDS_SIZE 65536

struct chain {
    struct chain *next;
    VkDevice device;
    VkSwapchainKHR handle;
    uint64_t last_id;

    pthread_t thread;
    pthread_mutex_t lock;
    pthread_cond_t wake;
    bool stop;
    struct { uint64_t id; int64_t called_ns; } queue[QUEUE_SIZE];
    unsigned head, tail;
};

static struct {
    VkInstance instance;
    PFN_vkGetInstanceProcAddr gipa;
    PFN_vkDestroyInstance DestroyInstance;
    PFN_vkGetPhysicalDeviceFeatures2 GetPhysicalDeviceFeatures2;
    PFN_vkEnumerateDeviceExtensionProperties EnumerateDeviceExtensionProperties;
} I;

static struct {
    PFN_vkGetDeviceProcAddr gdpa;
    PFN_vkDestroyDevice DestroyDevice;
    PFN_vkCreateSwapchainKHR CreateSwapchainKHR;
    PFN_vkDestroySwapchainKHR DestroySwapchainKHR;
    PFN_vkQueuePresentKHR QueuePresentKHR;
    PFN_vkWaitForPresentKHR WaitForPresentKHR;
} D;

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static struct chain *g_chains;
static bool g_fake;
static struct probe_info g_info;
static struct probe_present g_records[RECORDS_SIZE];
static unsigned g_records_head, g_records_tail;

static int64_t now_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t) ts.tv_sec * 1000000000 + ts.tv_nsec;
}

// A frame is there from the first made up refresh after it was first asked about.
static VKAPI_ATTR VkResult VKAPI_CALL fake_WaitForPresentKHR(
    VkDevice device, VkSwapchainKHR swapchain, uint64_t id, uint64_t timeout)
{
    (void) device, (void) swapchain, (void) timeout;
    static uint64_t asked;
    static int64_t blank;
    const int64_t refresh = 1000000000 / 120;
    if (id != asked) {
        asked = id;
        blank = (now_ns() / refresh + 1) * refresh;
    }
    return now_ns() < blank ? VK_TIMEOUT : VK_SUCCESS;
}

static void record(uint64_t id, int64_t called_ns, int64_t shown_ns, int64_t status)
{
    pthread_mutex_lock(&g_lock);
    g_records[g_records_head++ % RECORDS_SIZE] = (struct probe_present) { id, called_ns, shown_ns, status };
    if (g_records_head - g_records_tail > RECORDS_SIZE)
        g_records_tail = g_records_head - RECORDS_SIZE;
    pthread_mutex_unlock(&g_lock);
}

// Copies out what has been recorded since the last call, oldest first.
EXPORT uint32_t probe_drain(struct probe_present *out, uint32_t max)
{
    uint32_t count = 0;
    pthread_mutex_lock(&g_lock);
    while (count < max && g_records_tail != g_records_head)
        out[count++] = g_records[g_records_tail++ % RECORDS_SIZE];
    pthread_mutex_unlock(&g_lock);
    return count;
}

EXPORT void probe_get_info(struct probe_info *out)
{
    pthread_mutex_lock(&g_lock);
    *out = g_info;
    pthread_mutex_unlock(&g_lock);
}

static void *waiter(void *arg)
{
    struct chain *c = arg;
    for (;;) {
        pthread_mutex_lock(&c->lock);
        while (!c->stop && c->head == c->tail)
            pthread_cond_wait(&c->wake, &c->lock);
        if (c->stop) {
            pthread_mutex_unlock(&c->lock);
            return NULL;
        }
        const uint64_t id = c->queue[c->tail % QUEUE_SIZE].id;
        const int64_t called_ns = c->queue[c->tail % QUEUE_SIZE].called_ns;
        c->tail++;
        pthread_mutex_unlock(&c->lock);

        // Asks again and again instead of waiting, and never during a present: when both happen
        // at once, Mesa before 26.3.3 corrupts its list of pending frames (Mesa commit 0fe1e132).
        const int64_t give_up = now_ns() + 1000000000;
        VkResult res;
        for (;;) {
            pthread_mutex_lock(&c->lock);
            res = D.WaitForPresentKHR(c->device, c->handle, id, 0);
            const bool stop = c->stop;
            pthread_mutex_unlock(&c->lock);
            if (res != VK_TIMEOUT || stop || now_ns() > give_up)
                break;
            nanosleep(&(const struct timespec) { .tv_nsec = 100000 }, NULL);
        }
        const bool shown = res == VK_SUCCESS || res == VK_SUBOPTIMAL_KHR;
        record(id, called_ns, now_ns(), shown ? STATUS_SHOWN : STATUS_NOT_REPORTED);
    }
}

static struct chain *find_chain(VkSwapchainKHR handle)
{
    pthread_mutex_lock(&g_lock);
    struct chain *c = g_chains;
    while (c && c->handle != handle)
        c = c->next;
    pthread_mutex_unlock(&g_lock);
    return c;
}

static const VkBaseInStructure *find_struct(const void *chain, VkStructureType type)
{
    const VkBaseInStructure *s = chain;
    while (s && s->sType != type)
        s = s->pNext;
    return s;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateSwapchainKHR(
    VkDevice device, const VkSwapchainCreateInfoKHR *info,
    const VkAllocationCallbacks *alloc, VkSwapchainKHR *out)
{
    const VkResult res = D.CreateSwapchainKHR(device, info, alloc, out);
    if (res != VK_SUCCESS)
        return res;

    struct chain *c = calloc(1, sizeof(*c));
    if (!c)
        return res;
    c->device = device;
    c->handle = *out;
    pthread_mutex_init(&c->lock, NULL);
    pthread_cond_init(&c->wake, NULL);
    if (D.WaitForPresentKHR && pthread_create(&c->thread, NULL, waiter, c) != 0) {
        free(c);
        return res;
    }

    pthread_mutex_lock(&g_lock);
    c->next = g_chains;
    g_chains = c;
    g_info.present_mode = info->presentMode;
    g_info.min_images = info->minImageCount;
    g_info.format = info->imageFormat;
    g_info.color_space = info->imageColorSpace;
    g_info.width = info->imageExtent.width;
    g_info.height = info->imageExtent.height;
    g_info.swapchains++;
    pthread_mutex_unlock(&g_lock);
    return res;
}

static VKAPI_ATTR void VKAPI_CALL layer_DestroySwapchainKHR(
    VkDevice device, VkSwapchainKHR handle, const VkAllocationCallbacks *alloc)
{
    pthread_mutex_lock(&g_lock);
    struct chain **link = &g_chains;
    while (*link && (*link)->handle != handle)
        link = &(*link)->next;
    struct chain *c = *link;
    if (c)
        *link = c->next;
    pthread_mutex_unlock(&g_lock);

    if (c) {
        if (D.WaitForPresentKHR) {
            pthread_mutex_lock(&c->lock);
            c->stop = true;
            pthread_cond_signal(&c->wake);
            pthread_mutex_unlock(&c->lock);
            pthread_join(c->thread, NULL);
        }
        pthread_cond_destroy(&c->wake);
        pthread_mutex_destroy(&c->lock);
        free(c);
    }
    D.DestroySwapchainKHR(device, handle, alloc);
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_QueuePresentKHR(VkQueue queue, const VkPresentInfoKHR *info)
{
    struct chain *c = info->swapchainCount == 1 ? find_chain(info->pSwapchains[0]) : NULL;
    // Ids have to keep rising, so ours cannot be mixed with the application's.
    if (!c || find_struct(info->pNext, VK_STRUCTURE_TYPE_PRESENT_ID_KHR))
        return D.QueuePresentKHR(queue, info);

    const int64_t called_ns = now_ns();
    const uint64_t id = ++c->last_id;
    if (!D.WaitForPresentKHR) {
        const VkResult res = D.QueuePresentKHR(queue, info);
        record(id, called_ns, now_ns(), STATUS_UNSUPPORTED); // all there is to go by
        return res;
    }

    const VkPresentIdKHR present_id = {
        .sType = VK_STRUCTURE_TYPE_PRESENT_ID_KHR,
        .pNext = info->pNext,
        .swapchainCount = 1,
        .pPresentIds = &id,
    };
    VkPresentInfoKHR with_id = *info;
    with_id.pNext = &present_id;
    // Not while waiter() is asking. The made up screen can be asked at any time, and with the
    // software driver it is for, all the drawing happens in this call.
    if (!g_fake)
        pthread_mutex_lock(&c->lock);
    const VkResult res = D.QueuePresentKHR(queue, g_fake ? info : &with_id);
    if (g_fake)
        pthread_mutex_lock(&c->lock);
    if ((res == VK_SUCCESS || res == VK_SUBOPTIMAL_KHR) && c->head - c->tail < QUEUE_SIZE) {
        c->queue[c->head % QUEUE_SIZE].id = id;
        c->queue[c->head % QUEUE_SIZE].called_ns = called_ns;
        c->head++;
        pthread_cond_signal(&c->wake);
    }
    pthread_mutex_unlock(&c->lock);
    return res;
}

static bool has_extension(VkPhysicalDevice phys, const char *name)
{
    uint32_t count = 0;
    if (I.EnumerateDeviceExtensionProperties(phys, NULL, &count, NULL) != VK_SUCCESS || !count)
        return false;
    VkExtensionProperties *props = calloc(count, sizeof(*props));
    if (!props)
        return false;
    bool found = false;
    if (I.EnumerateDeviceExtensionProperties(phys, NULL, &count, props) >= 0) {
        for (uint32_t i = 0; i < count && !found; i++)
            found = strcmp(props[i].extensionName, name) == 0;
    }
    free(props);
    return found;
}

static bool is_enabled(const VkDeviceCreateInfo *info, const char *name)
{
    for (uint32_t i = 0; i < info->enabledExtensionCount; i++) {
        if (strcmp(info->ppEnabledExtensionNames[i], name) == 0)
            return true;
    }
    return false;
}

static bool can_wait(VkPhysicalDevice phys)
{
    if (!I.GetPhysicalDeviceFeatures2
        || !has_extension(phys, VK_KHR_PRESENT_ID_EXTENSION_NAME)
        || !has_extension(phys, VK_KHR_PRESENT_WAIT_EXTENSION_NAME))
        return false;
    VkPhysicalDevicePresentWaitFeaturesKHR wait = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_WAIT_FEATURES_KHR,
    };
    VkPhysicalDevicePresentIdFeaturesKHR id = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_FEATURES_KHR,
        .pNext = &wait,
    };
    VkPhysicalDeviceFeatures2 features = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
        .pNext = &id,
    };
    I.GetPhysicalDeviceFeatures2(phys, &features);
    return id.presentId && wait.presentWait;
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateDevice(
    VkPhysicalDevice phys, const VkDeviceCreateInfo *info,
    const VkAllocationCallbacks *alloc, VkDevice *out)
{
    VkLayerDeviceCreateInfo *link = (VkLayerDeviceCreateInfo *) info->pNext;
    while (link && !(link->sType == VK_STRUCTURE_TYPE_LOADER_DEVICE_CREATE_INFO
                     && link->function == VK_LAYER_LINK_INFO))
        link = (VkLayerDeviceCreateInfo *) link->pNext;
    if (!link)
        return VK_ERROR_INITIALIZATION_FAILED;

    VkLayerDeviceLink *const here = link->u.pLayerInfo;
    PFN_vkGetInstanceProcAddr gipa = here->pfnNextGetInstanceProcAddr;
    PFN_vkGetDeviceProcAddr gdpa = here->pfnNextGetDeviceProcAddr;
    PFN_vkCreateDevice create = (PFN_vkCreateDevice) gipa(I.instance, "vkCreateDevice");
    if (!create)
        return VK_ERROR_INITIALIZATION_FAILED;

    // An application that already asks for either is left alone.
    bool wait = can_wait(phys)
        && !find_struct(info->pNext, VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_FEATURES_KHR)
        && !find_struct(info->pNext, VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_WAIT_FEATURES_KHR);

    VkResult res = VK_ERROR_UNKNOWN;
    const char **names = calloc(info->enabledExtensionCount + 2, sizeof(*names));
    if (wait && names) {
        uint32_t count = info->enabledExtensionCount;
        if (count)
            memcpy(names, info->ppEnabledExtensionNames, count * sizeof(*names));
        if (!is_enabled(info, VK_KHR_PRESENT_ID_EXTENSION_NAME))
            names[count++] = VK_KHR_PRESENT_ID_EXTENSION_NAME;
        if (!is_enabled(info, VK_KHR_PRESENT_WAIT_EXTENSION_NAME))
            names[count++] = VK_KHR_PRESENT_WAIT_EXTENSION_NAME;

        VkPhysicalDevicePresentWaitFeaturesKHR wait_feature = {
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_WAIT_FEATURES_KHR,
            .pNext = (void *) info->pNext,
            .presentWait = VK_TRUE,
        };
        VkPhysicalDevicePresentIdFeaturesKHR id_feature = {
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_FEATURES_KHR,
            .pNext = &wait_feature,
            .presentId = VK_TRUE,
        };
        VkDeviceCreateInfo with_wait = *info;
        with_wait.pNext = &id_feature;
        with_wait.enabledExtensionCount = count;
        with_wait.ppEnabledExtensionNames = names;
        link->u.pLayerInfo = here->pNext;
        res = create(phys, &with_wait, alloc, out);
    }
    free(names);
    if (res != VK_SUCCESS) {
        wait = false;
        link->u.pLayerInfo = here->pNext;
        res = create(phys, info, alloc, out);
    }
    if (res != VK_SUCCESS)
        return res;

#define LOAD(name) D.name = (PFN_vk##name) gdpa(*out, "vk" #name)
    D.gdpa = gdpa;
    LOAD(DestroyDevice);
    LOAD(CreateSwapchainKHR);
    LOAD(DestroySwapchainKHR);
    LOAD(QueuePresentKHR);
    D.WaitForPresentKHR = NULL;
    if (wait)
        LOAD(WaitForPresentKHR);
#undef LOAD
    const char *fake = getenv("PXTEST_FAKE_SCREEN");
    g_fake = !D.WaitForPresentKHR && fake && strcmp(fake, "1") == 0;
    if (g_fake)
        D.WaitForPresentKHR = fake_WaitForPresentKHR;
    pthread_mutex_lock(&g_lock);
    g_info.can_wait = g_fake ? 2 : D.WaitForPresentKHR != NULL;
    pthread_mutex_unlock(&g_lock);
    fprintf(stderr, "[present probe] screen times are %s\n",
            g_fake ? "made up" : D.WaitForPresentKHR ? "available" : "not available from this driver");
    return res;
}

static VKAPI_ATTR void VKAPI_CALL layer_DestroyDevice(VkDevice device, const VkAllocationCallbacks *alloc)
{
    if (device)
        D.DestroyDevice(device, alloc);
}

static VKAPI_ATTR VkResult VKAPI_CALL layer_CreateInstance(
    const VkInstanceCreateInfo *info, const VkAllocationCallbacks *alloc, VkInstance *out)
{
    VkLayerInstanceCreateInfo *link = (VkLayerInstanceCreateInfo *) info->pNext;
    while (link && !(link->sType == VK_STRUCTURE_TYPE_LOADER_INSTANCE_CREATE_INFO
                     && link->function == VK_LAYER_LINK_INFO))
        link = (VkLayerInstanceCreateInfo *) link->pNext;
    if (!link)
        return VK_ERROR_INITIALIZATION_FAILED;

    PFN_vkGetInstanceProcAddr gipa = link->u.pLayerInfo->pfnNextGetInstanceProcAddr;
    link->u.pLayerInfo = link->u.pLayerInfo->pNext;
    PFN_vkCreateInstance create = (PFN_vkCreateInstance) gipa(NULL, "vkCreateInstance");
    if (!create)
        return VK_ERROR_INITIALIZATION_FAILED;
    const VkResult res = create(info, alloc, out);
    if (res != VK_SUCCESS)
        return res;

#define LOAD(name) I.name = (PFN_vk##name) gipa(*out, "vk" #name)
    I.instance = *out;
    I.gipa = gipa;
    LOAD(DestroyInstance);
    LOAD(GetPhysicalDeviceFeatures2);
    LOAD(EnumerateDeviceExtensionProperties);
#undef LOAD
    return res;
}

static VKAPI_ATTR void VKAPI_CALL layer_DestroyInstance(VkInstance instance, const VkAllocationCallbacks *alloc)
{
    if (instance)
        I.DestroyInstance(instance, alloc);
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetInstanceProcAddr(VkInstance instance, const char *name);
static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetDeviceProcAddr(VkDevice device, const char *name);

static PFN_vkVoidFunction find_ours(const char *name)
{
#define OURS(fn) if (strcmp(name, "vk" #fn) == 0) return (PFN_vkVoidFunction) layer_##fn
    OURS(GetInstanceProcAddr);
    OURS(GetDeviceProcAddr);
    OURS(CreateInstance);
    OURS(DestroyInstance);
    OURS(CreateDevice);
    OURS(DestroyDevice);
    OURS(CreateSwapchainKHR);
    OURS(DestroySwapchainKHR);
    OURS(QueuePresentKHR);
#undef OURS
    return NULL;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetInstanceProcAddr(VkInstance instance, const char *name)
{
    PFN_vkVoidFunction fn = find_ours(name);
    if (fn)
        return fn;
    return instance && I.gipa ? I.gipa(instance, name) : NULL;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL layer_GetDeviceProcAddr(VkDevice device, const char *name)
{
    PFN_vkVoidFunction fn = find_ours(name);
    if (fn)
        return fn;
    return D.gdpa ? D.gdpa(device, name) : NULL;
}

EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkNegotiateLoaderLayerInterfaceVersion(VkNegotiateLayerInterface *version)
{
    if (version->loaderLayerInterfaceVersion < 2)
        return VK_ERROR_INITIALIZATION_FAILED;
    version->loaderLayerInterfaceVersion = 2;
    version->pfnGetInstanceProcAddr = layer_GetInstanceProcAddr;
    version->pfnGetDeviceProcAddr = layer_GetDeviceProcAddr;
    version->pfnGetPhysicalDeviceProcAddr = NULL;
    return VK_SUCCESS;
}
