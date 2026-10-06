package com.grill.placebo;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.NoSuchElementException;

public class PlaceboManager {
    public interface LogCallback {
        void onLog(int level, String message);
    }

    public static final class LogLevel {
        public final static int PL_LOG_NONE = 0;
        public final static int PL_LOG_FATAL = 1;   // results in total loss of function of a major component
        public final static int PL_LOG_ERR = 2;     // serious error; may result in degraded function
        public final static int PL_LOG_WARN = 3;    // warning; potentially bad, probably user-relevant
        public final static int PL_LOG_INFO = 4;    // informational message, also potentially harmless errors
        public final static int PL_LOG_DEBUG = 5;   // verbose debug message, informational
        public final static int PL_LOG_TRACE = 6;   // very noisy trace of activity, usually benign
        public final static int PL_LOG_ALL = LogLevel.PL_LOG_TRACE;
    }

    public static class VulkanExtensions {
        public static final String VK_KHR_SURFACE_EXTENSION = "VK_KHR_SURFACE_EXTENSION_NAME";
        public static final String VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION = "VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME";
        public static final String VK_KHR_EXTERNAL_MEMORY_CAPABILITIES_EXTENSION = "VK_KHR_EXTERNAL_MEMORY_CAPABILITIES_EXTENSION_NAME";
        public static final String VK_KHR_EXTERNAL_SEMAPHORE_CAPABILITIES_EXTENSION = "VK_KHR_EXTERNAL_SEMAPHORE_CAPABILITIES_EXTENSION_NAME";
        public static final String VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION = "VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION_NAME";

        public static String[] getExtensions() {
            return new String[]{
                    VulkanExtensions.VK_KHR_SURFACE_EXTENSION,
                    VulkanExtensions.VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION,
                    VulkanExtensions.VK_KHR_EXTERNAL_MEMORY_CAPABILITIES_EXTENSION,
                    VulkanExtensions.VK_KHR_EXTERNAL_SEMAPHORE_CAPABILITIES_EXTENSION,
                    VulkanExtensions.VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION
            };
        }
    }

    /**
     * Creates a logger with the log callback
     *
     * @param logLevel   the log level
     * @param callback   the callback
     * @return the log handle, pl_log
     */
    public native long plLogCreate(int logLevel, LogCallback callback);

    public native long plLogCreate2(int logLevel);

    /**
     * Destroys a logger with the log callback
     *
     * @param logHandle the log handle to be deleted, pl_log
     */
    public native void plLogDestroy(long logHandle);

    /**
     * Get the underlying windowing system. Please note: this is only supported on Unix systems
     *
     * @return the underlying windowing system or "unknown"
     */
    public native String getWindowingSystem();

    /**
     * Creates a Vulkan instance
     *
     * @param plLog               the logHandle
     * @param windowingSystemType the windowing system type. Only used on Unix systems.
     *                            1 for xcb and 2 for wayland.
     * @return the handle to the vk instance, placebo_vk_inst
     */
    public native long plVkInstCreate(long plLog, int windowingSystemType);

    /**
     * Creates a Vulkan instance with default surface extension assuming default windowing system type.
     * On Windows it is VK_KHR_WIN32_SURFACE_EXTENSION_NAME and on Unix systems VK_KHR_XCB_SURFACE_EXTENSION_NAME
     *
     * @param plLog the logHandle
     * @return the handle to the vk instance, placebo_vk_inst
     */
    public long plVkInstCreate(final long plLog) {
        return this.plVkInstCreate(plLog, 0);
    }

    /**
     * Destroys a vl inst
     *
     * @param vkInst the vk inst to be deleted
     */
    public native void plVkInstDestroy(long vkInst);

    /**
     * Creates a vulkan device chosen by libplacebo
     *
     * @param plLog          the log handle
     * @param vkInst         the vk inst handle
     * @param surface        the surface handle
     * @param hwAccelBackend true if acting as the decoder backend; a physical device with Vulkan video support is required
     * @return the vulkan device handle or <= 0 if not successful
     */
    public native long plVulkanCreate(long plLog, long vkInst, long surface, boolean hwAccelBackend);

    /**
     * Creates a vulkan device and check if the device meets our requirements
     *
     * @param plLog          the log handle
     * @param vkInst         the vk inst handle
     * @param surface        the surface handle
     * @param decoder        0 for h264 1 for h265
     * @param hdr            true if hdr is enabled, false otherwise
     * @param hwAccelBackend true if acting as the decoder backend; a physical device with Vulkan video support is required
     * @return the vulkan device handle or <= 0 if not successful
     */
    public native long plVulkanCreateForBestDevice(long plLog, long vkInst, long surface, int decoder, boolean hdr, boolean hwAccelBackend);

    /**
     * Which adapter the video decoder should be told to decode on, counted in the order FFmpeg counts in.
     * <p>
     * FFmpeg reads the device string of a D3D11VA or DXVA2 context as an adapter index, and without one it
     * takes the default adapter, which on a machine with two GPUs is the integrated one no matter which GPU
     * renders. This names the adapter Windows itself calls the high performance one, which is also the one
     * the Direct3D renderers ask DXGI for and the one a Vulkan device is chosen to match.
     *
     * @return the adapter index, or -1 when there is nothing to say, which is every platform but Windows
     */
    public native int plPreferredAdapterIndex();

    /**
     * Init the vulkan decoding queue
     *
     * @param vk the vulkan device handle
     * @return true if successful, false otherwise
     */
    public native boolean plInitQueue(long vk);

    /**
     * Destroys the vulkan device
     *
     * @param vk the vulkan device handle
     */
    public native void plVulkanDestroy(long vk);

    /**
     * Get device handle
     *
     * @param vk the vulkan device handle
     * @return the vk device handle
     */
    public native long plGetVkDevice(long vk);

    /**
     * Get Physical device handle
     *
     * @param vk the vulkan device handle
     * @return the vk physical device handle
     */
    public native long plGetVkPhysicalDevice(long vk);

    /**
     * After initialization fill in all necessary function pointers
     *
     * @param vkInst the vk inst handle
     * @return true if all function pointers could be initialized correctly, false otherwise
     */
    public native boolean plInitFunctionPointers(long vkInst);

    /**
     * Create placebo cache
     *
     * @param plLog   the log handle
     * @param maxSize the max cache size. Negative number are not allowed
     * @return the cache handle
     */
    public native long plCacheCreate(long plLog, int maxSize);

    /**
     * Destroys the cache
     *
     * @param plCache the cache handle
     */
    public native void plCacheDestroy(long plCache);

    /**
     * Sets the gpu cache
     *
     * @param vk    the vulkan device handle
     * @param cache the cache handle
     */
    public native void plGpuSetCache(long vk, long cache);

    /**
     * Loads the shader cache file
     *
     * @param cache    the cache handle
     * @param filePath the file path to the shader cache file
     */
    public native void plCacheLoadFile(long cache, String filePath);

    /**
     * Saved the shader cache file
     *
     * @param cache    the cache handle
     * @param filePath the file path to the shader cache file
     */
    public native void plCacheSaveFile(long cache, String filePath);

    /**
     * Gets the handle to the vulkan instance
     *
     * @param vkInst the vk inst handle
     * @return the vulkan instance
     */
    public native long plGetVkInstance(long vkInst);

    /**
     * Gets the handle to the vkCreateWin32SurfaceKHR function
     *
     * @return the handle to the vkCreateWin32SurfaceKHR function
     */
    public native long plGetWin32SurfaceFunctionPointer();

    /**
     * Gets the handle to the vkCreateMetalSurfaceEXT function
     *
     * @return the handle to the vkCreateMetalSurfaceEXT function
     */
    public native long plGetMetalSurfaceEXT();

    /**
     * Gets the handle to the vkCreateXcbSurfaceKHR function
     *
     * @return the handle to the vkCreateXcbSurfaceKHR function
     */
    public native long plGetXcbSurfaceFunctionPointer();

    /**
     * Gets the handle to the vkCreateWaylandSurfaceKHR function
     *
     * @return the handle to the vkCreateWaylandSurfaceKHR function
     */
    public native long plGetWaylandSurfaceFunctionPointer();

    /**
     * Destroys and releases the native surface
     *
     * @param vkInst  the vk inst handle
     * @param surface the surface handle
     */
    public native void plDestroySurface(long vkInst, long surface);

    /**
     * Creates the swapchain and returns the handle
     *
     * @param vk               the vulkan device handle
     * @param surface          the surface handle
     * @param vkPresentModeKHR the presentation mode supported for a surface (must be either be a value from 0-3)
     * @return the swapchain handle
     */
    public native long plCreateSwapchain(long vk, long surface, int vkPresentModeKHR);

    /**
     * Creates the swapchain for a caller that is taking its cadence from the swapchain itself, and
     * returns the handle.
     * <p>
     * Identical to {@link #plCreateSwapchain(long, long, int)} but for allowing a second frame in
     * flight. The present mode is still the caller's to choose and still has to be a blocking one for
     * the cadence to exist at all; what the extra depth changes is only that the caller may begin the
     * next frame before the GPU has finished the last, rather than running its work end to end against
     * the refresh and dropping to a fraction of it as soon as the two together outlast one.
     *
     * @param vk               the vulkan device handle
     * @param surface          the surface handle
     * @param vkPresentModeKHR the presentation mode supported for a surface (must be either be a value from 0-3)
     * @return the swapchain handle
     */
    public native long plCreateClockedSwapchain(long vk, long surface, int vkPresentModeKHR);

    /**
     * Creates the swapchain with the best most suitable present mode and returns the handle
     *
     * @param vk           the vulkan device handle
     * @param surface      the surface handle
     * @param vsyncEnabled true if vsync is enabled
     * @return the swapchain handle
     */
    public native long plCreateSwapchainWithBestPresentMode(long vk, long surface, boolean vsyncEnabled);

    /**
     * Creates the swapchain with the most suitable present mode for the given pacing setup.
     * <p>
     * When {@code externallyPaced} is false this behaves exactly like
     * {@link #plCreateSwapchainWithBestPresentMode(long, long, boolean)}.
     * <p>
     * When {@code externallyPaced} is true the caller drives presentation from its own
     * vsync source, so a blocking present mode would pace the stream a second time and
     * add a full refresh interval of latency. A non-blocking mode is selected instead:
     * MAILBOX first when vsync is on, because it is the only one that is also tear-free,
     * then IMMEDIATE, then FIFO. With vsync off IMMEDIATE is preferred over MAILBOX.
     * <p>
     * MAILBOX is optional in Vulkan and a Windows driver presenting through DXGI has no native
     * equivalent to build it from, so a surface offering only IMMEDIATE, FIFO and FIFO_RELAXED is
     * the common case rather than a fault. IMMEDIATE is taken there in preference to FIFO even
     * though the setting says vsync, because an external pacer is already doing what vsync would:
     * it wakes on the vblank and presents there, so frames land on the boundary by construction
     * and the only thing FIFO adds is a second wait for a boundary just waited for. The guarantee
     * is what is given up, costing a tear on the intervals the pacer misses.
     * <p>
     * The modes the surface reported are written to the log on every externally paced session, so
     * that the mode chosen can be read against the list it was chosen from.
     *
     * @param vk              the vulkan device handle
     * @param surface         the surface handle
     * @param vsyncEnabled    true if vsync is enabled
     * @param externallyPaced true when something is deciding the moment of each present as this is
     *                        called, which is a stronger claim than the session having asked to pace.
     *                        Everything the flag buys is paid for by giving up the swapchain's own
     *                        vblank wait, so passing it for a pacer that is idle or failed to start
     *                        buys a mode that only tears. A display with no spare vsync to put a
     *                        generated frame on is idle for this purpose.
     * @return the swapchain handle
     */
    public native long plCreateSwapchainForPacing(long vk, long surface, boolean vsyncEnabled, boolean externallyPaced);

    /**
     * Destroys and releases the swapchain
     *
     * @param swapchain the swapchain handle
     */
    public native void plDestroySwapchain(long swapchain);

    /**
     * Creates the renderer and retunrs the handle
     *
     * @param vk    the vulkan device handle
     * @param plLog the log handle
     * @return the renderer handle
     */
    public native long plCreateRenderer(long vk, long plLog);

    /**
     * Destroys and releases the renderer
     *
     * @param renderer the renderer handle
     */
    public native void plDestroyRenderer(long renderer);

    /**
     * Resizes the swapchain
     *
     * @param swapchain the swapchain handle
     * @param width     the new width
     * @param height    the new height
     * @return true if successful, false otherwise
     */
    public native boolean plSwapchainResize(long swapchain, int width, int height);

    /**
     * Resizes the swapchain
     *
     * @param swapchain       the swapchain handle
     * @param intBufferWidth  the int buffer handle for width
     * @param intBufferHeight the int buffer handle for height
     * @return true if successful, false otherwise
     */
    public native boolean plSwapchainResizeWithBuffer(long swapchain, long intBufferWidth, long intBufferHeight);

    /**
     * Waits until the renderer is ready to start rendering the next frame.
     * <p>
     * This should be called before rendering to ensure that the swapchain is ready,
     * especially when using frame pacing or adaptive frame scheduling.
     * </p>
     * On non-Windows platforms, this also waits for any queued frame presentations
     * to complete before proceeding.
     *
     * @param vk        Pointer to the initialized {@code pl_vulkan} instance.
     * @param swapchain Pointer to the {@code pl_swapchain}.
     * @param width     The drawable width of the window in pixels.
     * @param height    The drawable height of the window in pixels.
     * @return {@code true} if rendering can proceed, {@code false} if the GPU is in a failed state,
     * the swapchain could not be resized, or no swapchain image could be acquired. When this
     * returns {@code false} the following render call will skip rendering and only release its
     * frame, so it is safe, but pointless, to still call it.
     */
    public native boolean plWaitToRender(long vk, long swapchain, int width, int height);

    /**
     * Sets the vulkan context from libplacebo to the hardware vulkan context of ffmpeg
     *
     * @param vulkan_hw_dev_ctx_handle the handle to the AVBufferRef
     * @param vkInst                   the vk inst handle
     * @return true when the libplacebo context could be set successfully
     */
    public native boolean plSetHwDeviceCtx(long vulkan_hw_dev_ctx_handle, long vk, long vkInst);

    /**
     * Activates fast rendering
     */
    public native void plActivateFastRendering();

    /**
     * Activates high quality rendering
     */
    public native void plActivateHighQualityRendering();

    /**
     * Activate default rendering
     */
    public native void plActivateDefaultRendering();

    /**
     * Set the rendering format
     *
     * @param format 0 for Normal, 1 for Stretched, 2 for Zoomed. (other values will be ignored)
     */
    public native void plSetRenderingFormat(int format);

    /**
     * Set the rendering format together with the display aspect the video is scaled into.
     *
     * @param format       0 for Normal, 1 for Stretched, 2 for Zoomed. (other values will be ignored)
     * @param targetAspect the width over height ratio of the box the video is scaled into, or 0 to
     *                     use the aspect of the video itself. Only applies to the Normal format
     */
    public void plSetRenderingFormat(final int format, final float targetAspect) {
        this.plSetTargetAspect(targetAspect);
        this.plSetRenderingFormat(format);
    }

    /**
     * Set the display aspect the video is scaled into while rendering with the Normal format. The
     * video is stretched into that box, which itself keeps its aspect inside the render target.
     * <p>
     * Can be called at any time, including between two frames of a running render loop.
     *
     * @param targetAspect the width over height ratio, or 0 to use the aspect of the video itself
     */
    public native void plSetTargetAspect(float targetAspect);

    /**
     * Selects what fills the space around the video while the Normal format leaves parts of the
     * render target empty. Nothing ambient related is allocated while this is off, the resources
     * are created on the first frame that actually draws a background.
     * <p>
     * Can be called at any time, including between two frames of a running render loop.
     *
     * @param ambientMode 0 to leave that space black, 1 for ambient colors, 2 for blurred video,
     *                    3 for edge extend
     */
    public native void plSetAmbientBackground(int ambientMode);

    /**
     * Sets the color of the light bar stripe along the top edge of the window, the band that reflects
     * what the console asks the controller's light bar to show. Only latched: the UI pass of the next
     * frame draws it, and a session this is never called on draws no band at all.
     * <p>
     * Can be called at any time, including between two frames of a running render loop.
     *
     * @param lightBarArgb the color as 0xAARRGGBB, or 0 to draw no band. Of the alpha only whether it is
     *                     set is read, so a console asking for black still gets a band
     */
    public native void plSetLightBarColor(int lightBarArgb);

    /**
     * Renders an avframe.
     * <p>
     * <b>Ownership:</b> the frame is only borrowed for the duration of the call. The caller
     * keeps ownership and must free it once the call has returned, using the same FFmpeg
     * build it was allocated with. Freeing it natively would cross C runtimes on Windows.
     *
     * @param avframe   the handle to the avframe, borrowed for the duration of the call
     * @param vk        the vulkan device handle
     * @param swapchain the swapchain handle
     * @param renderer  the renderer handle
     * @return true if successfully rendered, false otherwise
     */
    public native boolean plRenderAvFrame(long avframe, long vk, long swapchain, long renderer);

    public native long getVkGetInstanceProcAddr();

    /**
     * Renders an avframe with UI overlay.
     * <p>
     * <b>Ownership:</b> the frame is only borrowed for the duration of the call. The caller
     * keeps ownership and must free it once the call has returned, using the same FFmpeg
     * build it was allocated with. Freeing it natively would cross C runtimes on Windows.
     *
     * @param avframe   the handle to the avframe, borrowed for the duration of the call
     * @param vk        the vulkan device handle
     * @param swapchain the swapchain handle
     * @param renderer  the renderer handle
     * @param ui        the ui handle
     * @param width     the current window width
     * @param height    the current window height
     * @return true if successfully rendered, false otherwise
     */
    public native boolean plRenderAvFrameWithUi(long avframe, long vk, long swapchain, long renderer, long ui, int width, int height);


    public native boolean plRenderUiOnly(long vk, long swapchain, long renderer, long ui, int width, int height);

    /**
     * Turns motion-compensated frame generation on or off.
     * <p>
     * Enabling allocates the generator's textures and compute pipelines. Disabling frees them.
     * A session that never enables it allocates nothing and renders exactly as it always has.
     * <p>
     * The generation entry points below only do anything between a successful call with
     * {@code enabled} true and the matching call with false.
     *
     * @param vk      the vulkan device handle
     * @param enabled true to allocate the generator, false to free it
     * @return true if the generator is available, false if this device cannot support it, in
     * which case the caller must keep presenting real frames
     */
    public native boolean plFgSetEnabled(long vk, boolean enabled);

    /**
     * Renders one real frame into the generator's history without presenting it.
     * <p>
     * Requires a swapchain image to have been acquired by
     * {@link #plWaitToRender(long, long, int, int)} first, which is what the intermediate takes
     * its size and colour space from. The frame is tone mapped, scaled, hooked and given its
     * ambient border exactly as {@link #plRenderAvFrameWithUi} would, only into an offscreen
     * texture. The UI is deliberately not drawn here, so that it is never warped.
     * <p>
     * The AVFrame is borrowed for the duration of the call and must be freed by the caller.
     *
     * @param avframe   the handle to the avframe, borrowed for the duration of the call
     * @param vk        the vulkan device handle
     * @param swapchain the swapchain handle
     * @param renderer  the renderer handle
     * @return true if the frame entered the history, false if generation cannot continue
     */
    public native boolean plFgDecodeRealFrame(long avframe, long vk, long swapchain, long renderer);

    /**
     * Presents the newest real frame held by the generator, with the UI drawn on top.
     *
     * @param swapchain the swapchain handle
     * @param renderer  the renderer handle
     * @param ui        the ui handle
     * @param width     the current window width
     * @param height    the current window height
     * @return true if a frame was presented
     */
    public native boolean plFgPresentLatestReal(long swapchain, long renderer, long ui, int width, int height);

    /**
     * Generates and presents one synthetic frame between the two most recent real frames.
     * <p>
     * Returning false leaves the acquired swapchain image untouched, so the caller can still
     * present a real frame into it.
     *
     * @param swapchain the swapchain handle
     * @param renderer  the renderer handle
     * @param ui        the ui handle
     * @param phase     where the synthetic frame sits, 0 being the older real frame and 1 the newer
     * @param width     the current window width
     * @param height    the current window height
     * @return true if a synthetic frame was presented, false if nothing was
     */
    public native boolean plFgRenderInterpolated(long swapchain, long renderer, long ui, float phase, int width, int height);

    /**
     * Cleanup swapchain context after rendering
     *
     * @param swapchain the swapchain handle
     */
    public native void plCleanupRendererContext(long swapchain);

    /**
     * Destroy the global saved textures
     *
     * @param vk the vulkan device handle
     */
    public native void plTextDestroy(long vk);

    /**
     * Creates and inits the nuklear ui stuff
     *
     * @param vk the vulkan device handle
     * @param locale the locale of how the font glyphs which should be used for the UI
     * @return the ui handle
     */
    public native long nkCreateUI(long vk, String locale);


    /**
     * Updated the UI state with the given values which should be taken into consideration the next rendering update
     */
    public native void nkUpdateUIState(
            boolean showTouchpad, boolean showPanel, boolean showPopup,
            boolean touchpadPressed, boolean panelPressed, boolean panelShowMicButton,
            boolean panelShowFullscreenButton, boolean panelMicButtonPressed, boolean panelMicButtonActive,
            boolean panelShareButtonPressed, boolean panelPsButtonPressed, boolean panelOptionsButtonPressed,
            boolean panelFullscreenButtonPressed, boolean panelFullscreenButtonActive, boolean panelCloseButtonPressed,
            boolean panelShowAspectButton, boolean panelAspectButtonPressed, int panelAspectModeIndex,
            String popupHeaderText, String popupPopupText, boolean popupShowCheckbox,
            String popupButtonLeft, String popupButtonRight, String popupCheckboxText,
            boolean popupCheckboxChecked, boolean popupCheckboxFocused, boolean popupLeftButtonPressed,
            boolean popupLeftButtonFocused, boolean popupRightButtonPressed, boolean popupRightButtonFocused,
            String contentNotStreamableText, boolean showContentNotStreamable,
            boolean showPerfOverlay, boolean perfOverlayCollapsed, boolean perfOverlayClosePressed,
            boolean perfOverlayArrowPressed, String perfOverlayText,
            // grown at the end, so a native without them still resolves and simply draws no volume pair
            boolean panelShowVolumeButtons, boolean panelVolumeDownPressed, boolean panelVolumeUpPressed,
            // and again for the join hint, which such a native likewise simply does not draw
            boolean showJoinHint, String joinHintText,
            // and once more for the controller overlay, drawn by a native that knows the three below
            int padOverlaySeats, int padOverlayConnectedMask, String padOverlayNames,
            // and last for which of those seats the console has let in, which an older native reads as
            // none of them and draws every dot of a connected controller in white
            int padOverlayJoinedMask,
            // and once more for the moment the controller overlay is held up with the panel down, which
            // an older native ignores and so only ever shows that overlay along with the panel
            boolean padOverlayHold
    );

    /**
     * How much of the window width the onscreen touchpad spans, the rest of it being left to either side
     * of a touchpad that is centered in the window. Only the width is narrowed: the touchpad reaches from
     * the top edge of the window down to just above the button strip either way.
     * <p>
     * Pushed on its own rather than with the state above, which the mouse changes on every movement: this
     * is a setting, so it is named once when a session builds its UI and does not change again while that
     * session runs.
     * <p>
     * The touchpad is hit tested on the app side, which has to agree with this on the rectangle.
     *
     * @param widthFraction between 0 and 1, where 1 is the full width of the window. A native library
     *                      from before this call draws the touchpad at the full width.
     */
    public native void nkSetTouchpadWidthFraction(float widthFraction);

    /**
     * Hands the renderer the card a joining player picks the account they join with on, or takes it off
     * screen again.
     * <p>
     * Pushed on its own rather than with the state above, which the mouse changes on every movement: the
     * card changes a handful of times per join, and the code it draws is a few thousand bytes that a
     * session showing no card has no reason to carry along.
     *
     * @param show          whether the card is on screen, everything below being ignored while it is not
     * @param page          0 for the accounts, 1 for the code a phone reads, 2 for the wait after it,
     *                      3 for the passcode of the account being joined with
     * @param focused       which tile carries the highlight, the new account one coming after the last
     * @param accountCount  how many accounts are on offer
     * @param accountNames  what they are called, newline separated and in tile order
     * @param monograms     the letters of their circles, newline separated and in the same order
     * @param qrModuleCount how many modules the code has along each edge, quiet zone included, or 0
     * @param qrModules     one byte per module of it, row by row, non zero for a dark one
     * @param typedDigits   how many digits of the passcode have been typed, on that page only, which is
     *                      how many of its boxes are filled and which one of them is lit. A count and
     *                      never the digits: what a player types is an answer to their own console and has
     *                      no reason to reach a renderer
     */
    public native void nkUpdatePlayerPicker(
            boolean show, int page, int focused, int accountCount,
            String title, String message, String hint,
            String accountNames, String monograms,
            String newAccountText, String cancelText, String backText,
            boolean showBackButton, boolean cancelPressed, boolean backPressed,
            int qrModuleCount, byte[] qrModules,
            // grown at the end for the passcode page, which a native without it simply never draws
            int typedDigits
    );

    /**
     * Hands the renderer the faces of that card, which the tiles draw in their circles instead of the
     * letters above, or drops the ones it has.
     *
     * Pushed on its own and once per join rather than with the card above, which is pushed again on every
     * movement of the highlight: a face is a picture, and there is no reason to carry it along for the sake
     * of a highlight that moved. A tile whose face is missing keeps its letter, so a face that arrives late
     * or not at all costs nothing but the letter staying.
     * <p>
     * The pixels are only staged by this call. The render thread makes textures of them on its next frame,
     * being the only one that may.
     *
     * @param edge how many pixels one face is along each edge, at most 160, or 0 to drop them
     * @param mask bit per tile that has a face, in tile order and from the lowest bit
     * @param rgba the faces back to back and in tile order, edge * edge * 4 bytes of straight (not
     *             premultiplied) RGBA each, the rounding already drawn into their alpha
     */
    public native void nkUpdatePlayerPickerAvatars(int edge, int mask, byte[] rgba);

    /**
     * Destroys the nuklear ui stuff
     *
     * @param ui the ui handle
     */
    public native void nkDestroyUI(long ui);

    /**
     * Requests a screenshot upon the next rendering
     * @param directory the directory
     * @param fileName the file name
     * @return true if successful false otherwise
     */
    public static native boolean plRequestSaveCurrentFrame(String directory, String fileName);

    /**
     * Enables or disables AMD FidelityFX Super Resolution 1 (FSR1) processing.
     * <p>
     * When enabled, the native renderer will try to attach the FSR1 hook during rendering.
     * Disabling frees/destroys the native hook state and renders without FSR1.
     * </p>
     *
     * @param enabled {@code true} to enable FSR1, {@code false} to disable it
     */
    public native void plSetFsr1Enabled(boolean enabled);

    /**
     * Enables or disables the RCAS sharpening pass for FSR1.
     * <p>
     * This only has an effect when FSR1 is enabled. If disabled, FSR1 will upscale (EASU)
     * without applying the sharpening pass.
     * </p>
     *
     * @param enabled {@code true} to enable RCAS sharpening, {@code false} to disable it
     */
    public native void plSetFsr1RcasEnabled(boolean enabled);

    /**
     * Sets the RCAS sharpness value used by FSR1.
     * <p>
     * Expected range is {@code 0.0f .. 1.0f}. The native side clamps the value.
     * Only has an effect when both FSR1 and RCAS are enabled.
     * </p>
     *
     * @param sharpness sharpness factor in the range {@code 0.0f .. 1.0f} (native clamps)
     */
    public native void plSetFsr1Sharpness(float sharpness);

    /**
     * Convenience helper to configure FSR1 in one call.
     * <p>
     * Equivalent to calling {@link #plSetFsr1Enabled(boolean)},
     * {@link #plSetFsr1RcasEnabled(boolean)} and {@link #plSetFsr1Sharpness(float)}
     * in that order.
     * </p>
     *
     * @param enabled     {@code true} to enable FSR1
     * @param rcasEnabled {@code true} to enable RCAS sharpening
     * @param sharpness   sharpness factor in the range {@code 0.0f .. 1.0f} (native clamps)
     */
    public void plConfigureFsr1(boolean enabled, boolean rcasEnabled, float sharpness) {
        plSetFsr1Enabled(enabled);
        plSetFsr1RcasEnabled(rcasEnabled);
        plSetFsr1Sharpness(sharpness);
    }

    /**
     * Installs a side-loaded mpv/libplacebo-format user shader (typically a
     * single {@code //!HOOK} chain such as FSRCNNX, NIS, Anime4K, ...) to be
     * applied in front of FSR1 in the render pipeline.
     * <p>
     * Pass the entire UTF-8 contents of the {@code .glsl} file. Pass
     * {@code null} or an empty string to clear any previously installed
     * shader.
     * </p>
     * <p>
     * Parsing is deferred to the next rendered frame. If
     * {@code pl_mpv_user_shader_parse} rejects the source, the native side
     * logs the parse error once at {@code PL_LOG_ERR} and disables the
     * custom shader path until the next call to this method - rendering
     * continues without the hook (no frame drops, no crashes). Pre-validate
     * synchronously via {@link #plValidateUserShaderText(String)} if you
     * want to surface the error in the UI before installing.
     * </p>
     *
     * @param shaderText raw UTF-8 GLSL source of the user shader, or
     *                   {@code null} / {@code ""} to clear
     */
    public native void plSetCustomShaderText(String shaderText);

    /**
     * Pre-flight validates an mpv/libplacebo user shader against the
     * currently active GPU. Returns {@code true} when libplacebo's
     * {@code pl_mpv_user_shader_parse} accepts the source.
     * <p>
     * Requires that a Vulkan session is currently up (the GPU handle the
     * parser needs is the one created by {@code plVulkanCreate}). If no
     * session is active, this method returns {@code false} regardless of
     * whether the source is well-formed.
     * </p>
     *
     * @param shaderText raw UTF-8 GLSL source of the user shader
     * @return {@code true} if libplacebo accepted the source, {@code false}
     *         otherwise (parse error, no active GPU, or {@code null}/empty
     *         input)
     */
    public native boolean plValidateUserShaderText(String shaderText);

    /************************/
    /*** load lib methods ***/
    /************************/

    public static void loadNative(final File directory) throws IOException {
        PlaceboManager.loadNative(directory, true);
    }

    public static void loadNative(final File directory, final boolean allowArm) throws IOException {
        final String nativeLibraryName = PlaceboManager.getNativeLibraryName(allowArm);
        final InputStream source = PlaceboManager.class.getResourceAsStream("/native-binaries/" + nativeLibraryName);
        if (source == null) {
            throw new IOException("Could not find native library " + nativeLibraryName);
        }

        final Path destination = directory.toPath().resolve(nativeLibraryName);
        try {
            Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
        } catch (final AccessDeniedException ignored) {
            // The file already exists, or we don't have permission to write to the directory
        }
        System.load(new File(directory, nativeLibraryName).getAbsolutePath());
    }

    /**
     * Extract the native library and load it
     *
     * @throws IOException          In case an error occurs while extracting the native library
     * @throws UnsatisfiedLinkError In case the native libraries fail to load
     */
    public static void setupWithTemporaryFolder() throws IOException {
        final File temporaryDir = Files.createTempDirectory("placebo-jni").toFile();
        temporaryDir.deleteOnExit();

        try {
            PlaceboManager.loadNative(temporaryDir);
        } catch (final UnsatisfiedLinkError e) {
            e.printStackTrace();

            // Try without ARM support
            PlaceboManager.loadNative(temporaryDir, false);
        }
    }

    /***********************/
    /*** private methods ***/
    /***********************/

    private static String getNativeLibraryName(final boolean allowArm) {
        final String bitnessArch = System.getProperty("os.arch").toLowerCase();
        final String bitnessDataModel = System.getProperty("sun.arch.data.model", null);

        final boolean is64bit = bitnessArch.contains("64") || (bitnessDataModel != null && bitnessDataModel.contains("64"));
        final String arch = bitnessArch.startsWith("aarch") && allowArm ? "arm" : "";

        if (is64bit) {
            final String library64 = PlaceboManager.processLibraryName("libplacebo-jni-native-" + arch + "64");
            if (PlaceboManager.hasResource("/native-binaries/" + library64)) {
                return library64;
            }
        } else {
            final String library32 = PlaceboManager.processLibraryName("libplacebo-jni-native-" + arch + "32");
            if (PlaceboManager.hasResource("/native-binaries/" + library32)) {
                return library32;
            }
        }

        final String library = PlaceboManager.processLibraryName("libplacebo-jni-native");
        if (!PlaceboManager.hasResource("/native-binaries/" + library)) {
            throw new NoSuchElementException("No binary for the current system found, even after trying bit neutral names");
        } else {
            return library;
        }
    }

    private static String processLibraryName(final String library) {
        final String systemName = System.getProperty("os.name", "bare-metal?").toLowerCase();

        if (systemName.contains("nux") || systemName.contains("nix")) {
            return library + ".so";
        } else if (systemName.contains("mac")) {
            return library + ".dylib";
        } else if (systemName.contains("windows")) {
            return library + ".dll";
        } else {
            throw new NoSuchElementException("No native library for system " + systemName);
        }
    }

    private static boolean hasResource(final String resource) {
        return PlaceboManager.class.getResource(resource) != null;
    }
}
