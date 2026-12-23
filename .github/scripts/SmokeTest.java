import com.grill.placebo.PlaceboManager;

/**
 * Loads the native library the way an application does and, with "vulkan" as the
 * argument, brings up a device and a renderer with it. Any driver will do, so CI
 * runs this on a software one.
 */
public class SmokeTest {

    public static void main(final String[] args) throws Exception {
        PlaceboManager.setupWithTemporaryFolder();
        System.out.println("Loaded on " + System.getProperty("os.name") + " "
                + System.getProperty("os.arch") + " with Java " + System.getProperty("java.version"));
        if (args.length == 0 || !args[0].equals("vulkan")) {
            return;
        }

        final PlaceboManager placebo = new PlaceboManager();
        final long log = placebo.plLogCreate(PlaceboManager.LogLevel.PL_LOG_INFO,
                (level, message) -> System.out.println("[" + level + "] " + message));
        check(log != 0, "plLogCreate");
        final long instance = placebo.plVkInstCreate(log, 1);
        check(instance != 0, "plVkInstCreate");
        check(placebo.plInitFunctionPointers(instance), "plInitFunctionPointers");
        final long vulkan = placebo.plVulkanCreate(log, instance, 0, false);
        check(vulkan != 0, "plVulkanCreate");
        final long renderer = placebo.plCreateRenderer(vulkan, log);
        check(renderer != 0, "plCreateRenderer");

        placebo.plDestroyRenderer(renderer);
        placebo.plVulkanDestroy(vulkan);
        placebo.plVkInstDestroy(instance);
        placebo.plLogDestroy(log);
        System.out.println("Vulkan came up and shut down cleanly");
    }

    private static void check(final boolean ok, final String what) {
        if (!ok) {
            throw new IllegalStateException(what + " failed");
        }
        System.out.println("ok " + what);
    }
}
