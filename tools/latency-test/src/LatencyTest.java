import com.grill.placebo.PlaceboManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.locks.LockSupport;

/**
 * Measures how long the renderer takes to get a frame onto the screen.
 * <p>
 * It hands the library frames at the rate and with the unevenness of a Remote Play stream, in each
 * of the ways the library can present them, and compares when a frame was due with when the display
 * reported it. Decoding, the network and the controller are not part of it.
 */
public final class LatencyTest {

    private static final double STREAM_FPS = 59.94;
    private static final int RING = 4;

    private enum Quality { FAST, HIGH }

    private record Mode(String name, boolean vsync, boolean lowLatency) {
    }

    private static final Mode NORMAL = new Mode("Normal (V-Sync on)", true, false);
    private static final Mode LOW_LATENCY = new Mode("Low latency (V-Sync on)", true, true);
    private static final Mode NO_VSYNC = new Mode("V-Sync off", false, false);

    /** One frame: when it was due, when the render call began and ended, and when it was seen. */
    private record Timing(long due, long begin, long end, long shown, boolean replaced) {
    }

    private final double scale = Double.parseDouble(System.getenv().getOrDefault("PXTEST_SCALE", "1"));
    private final List<String> report = new ArrayList<>();
    private final List<String> raw = new ArrayList<>();
    private final List<String> overview = new ArrayList<>();
    private final List<String> rendererLog = new ArrayList<>();
    private volatile String presentMode = "unknown";

    private PlaceboManager placebo;
    private Native.Window window;
    private Native.Probe probe;
    private long vulkan;
    private long surface;
    private long renderer;
    private double refreshMs;
    private String warning = "";
    private Path file;

    public static void main(final String[] args) {
        final LatencyTest test = new LatencyTest();
        int exit = 0;
        try {
            test.run();
        } catch (final Throwable t) {
            exit = 1;
            t.printStackTrace();
            test.line("");
            test.line("THE TEST STOPPED EARLY: " + t);
        }
        try {
            System.out.println("Results saved to " + test.save());
        } catch (final IOException e) {
            exit = 1;
            e.printStackTrace();
        }
        // Everything native goes away with the process.
        Runtime.getRuntime().halt(exit);
    }

    private void run() throws Exception {
        this.line("Renderer screen delay test");
        this.line("Date:      " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        this.line("Device:    " + firstLine("/proc/device-tree/model"));
        this.line("System:    " + osName() + ", kernel " + System.getProperty("os.version"));
        this.line("Game Mode: " + (System.getenv("GAMESCOPE_WAYLAND_DISPLAY") != null ? "yes" : "no"));

        PlaceboManager.setupWithTemporaryFolder();
        this.placebo = new PlaceboManager();
        final long log = check(this.placebo.plLogCreate(PlaceboManager.LogLevel.PL_LOG_INFO, this::onLog), "log");
        final long instance = check(this.placebo.plVkInstCreate(log, 1), "Vulkan instance");
        this.placebo.plInitFunctionPointers(instance);
        this.window = new Native.Window("Renderer delay test");
        this.surface = check(this.window.createSurface(this.placebo.plGetXcbSurfaceFunctionPointer(),
                this.placebo.plGetVkInstance(instance)), "surface");
        this.vulkan = this.placebo.plVulkanCreateForBestDevice(log, instance, this.surface, 0, false, false);
        if (this.vulkan == 0) {
            this.line("Note:      no graphics chip was accepted, so this ran on whatever Vulkan offered");
            this.vulkan = check(this.placebo.plVulkanCreate(log, instance, this.surface, false), "Vulkan device");
        }
        this.placebo.plGpuSetCache(this.vulkan, check(this.placebo.plCacheCreate(log, 64 << 20), "cache"));
        this.renderer = check(this.placebo.plCreateRenderer(this.vulkan, log), "renderer");
        this.probe = new Native.Probe(System.getenv("PXTEST_PROBE"));
        this.line("Graphics:  " + this.fromLog("Device Name:") + ", " + this.fromLog("Driver info:"));

        final Native.Frame[] full = ring(1920, 1080);
        final Native.Frame[] small = ring(1280, 720);

        this.show(full, "Renderer delay test", "", "This takes about two minutes.", "Please leave it alone until it is done.");
        this.measureRefresh(small); // less to copy, so that drawing keeps up with the screen
        this.line(String.format(Locale.ROOT, "Screen:    %dx%d at %.2f Hz (%.2f ms per refresh)",
                this.window.width, this.window.height, 1000 / this.refreshMs, this.refreshMs));
        final int[] info = this.probe.info();
        this.line("Swapchain: at least " + info[2] + " images, format " + info[3] + ", colour space " + info[4]);
        if (info[1] != 1) { // Game Mode's Vulkan layer asks the driver for MAILBOX whatever the mode is
            this.warn("Not Game Mode, so low latency and V-Sync off look faster than they are.");
        }
        this.line("");
        this.line("Delay is from the moment a frame is due to the moment the system takes it for the next refresh.");
        this.line("In Game Mode it is on the screen about 2 to 5 ms later, much the same in every mode. Copying the");
        this.line("picture to the graphics chip is part of it, which a stream decoded in hardware does not need.");
        this.line("Rendering is the time in the call. In low latency mode that ends before the graphics chip is done.");
        this.line("Typical is the median. 1 in 20 and 1 in 100 are how bad the worst frames get.");

        this.heading("STEADY STREAM", "60 fps, every frame on time");
        for (final Mode mode : List.of(NORMAL, LOW_LATENCY, NO_VSYNC)) {
            final List<Timing> timings = this.paced(mode, Quality.FAST, full, 6, false, mode.name, "steady stream");
            this.summarise("Steady: ", mode.name, this.presentMode, timings);
            if (mode == LOW_LATENCY && this.presentMode.equals("FIFO")) {
                this.warn("Frame limit was on, so only Normal was tested. Turn on Disable Frame Limit.");
            }
        }

        this.heading("UNEVEN STREAM", "60 fps, 1 frame in 5 arrives 8 to 20 ms late, like over bad Wi-Fi");
        final List<List<Timing>> uneven = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        final String[] unevenModes = new String[3];
        for (int round = 0; round < 2; round++) {
            // Taking turns, so that the device warming up does not count against one of them.
            int i = 0;
            for (final Mode mode : List.of(NORMAL, LOW_LATENCY, NO_VSYNC)) {
                uneven.get(i).addAll(this.paced(mode, Quality.FAST, full, 8, true, mode.name, "uneven stream"));
                unevenModes[i++] = this.presentMode;
            }
        }
        this.summarise("Uneven: ", NORMAL.name, unevenModes[0], uneven.get(0));
        this.summarise("Uneven: ", LOW_LATENCY.name, unevenModes[1], uneven.get(1));
        this.summarise("Uneven: ", NO_VSYNC.name, unevenModes[2], uneven.get(2));

        this.heading("PICTURE QUALITY", "low latency mode, steady stream");
        for (final Quality quality : Quality.values()) {
            this.quality("1080p stream, " + quality.name().toLowerCase(Locale.ROOT) + " quality", quality, full);
            this.quality("720p stream, " + quality.name().toLowerCase(Locale.ROOT) + " quality", quality, small);
        }

        this.save();
        final List<String> page = new ArrayList<>(List.of(
                "Done. Saved in Downloads. Tap the screen or use Exit Game to close.", this.warning,
                String.format(Locale.ROOT, "%-38s %10s %10s", "Delay in ms at " + Math.round(1000 / this.refreshMs) + " Hz",
                        "typical", "1 in 20")));
        page.addAll(this.overview);
        this.finish(full, page);
    }

    // ------------------------------------------------------------ stages --

    private void measureRefresh(final Native.Frame[] frames) {
        final long swapchain = this.open(NORMAL, Quality.FAST);
        final int count = Math.max(60, (int) (400 * this.scale));
        for (int i = 0; i < count; i++) {
            this.render(frames[i % RING], i, swapchain);
        }
        LockSupport.parkNanos(150_000_000);
        final List<Native.Probe.Present> presents = this.probe.drain();
        this.close(swapchain);

        final List<Double> gaps = new ArrayList<>();
        for (int i = presents.size() / 4 + 1; i < presents.size(); i++) {
            if (presents.get(i).shown() && presents.get(i - 1).shown()) {
                gaps.add((presents.get(i).shownNs() - presents.get(i - 1).shownNs()) / 1e6);
            }
        }
        final int source = this.probe.info()[0];
        if (gaps.size() < 10) {
            throw new IllegalStateException("The display reported " + gaps.size() + " of " + presents.size()
                    + " frames as shown (driver support " + source + ")");
        }
        // Where drawing took longer than a refresh, a gap is two of them. Those do not count.
        final double shortest = percentile(gaps, 10);
        this.refreshMs = percentile(gaps.stream().filter(gap -> gap <= shortest * 1.5).toList(), 50);
        if (source == 2) {
            this.line("WARNING:   made up screen times, for trying the test itself");
        } else if (source == 0) {
            this.line("WARNING:   this driver cannot tell when a frame is on the screen. The delays below end when");
            this.line("           the frame was handed to the system, and the refresh rate is assumed.");
            this.refreshMs = 1000.0 / 60;
        }
    }

    private List<Timing> paced(final Mode mode, final Quality quality, final Native.Frame[] frames,
                               final double seconds, final boolean uneven, final String... caption) throws IOException {
        for (final Native.Frame frame : frames) {
            frame.text(List.of(caption));
        }
        final long swapchain = this.open(mode, quality);
        for (int i = 0; i < 30; i++) {
            this.render(frames[i % RING], i, swapchain);
        }
        LockSupport.parkNanos(150_000_000);
        this.probe.drain();

        final int count = Math.max(30, (int) (seconds * this.scale * STREAM_FPS));
        final long[] due = schedule(count, uneven, System.nanoTime() + 50_000_000);
        final long[] begin = new long[count];
        final long[] end = new long[count];
        for (int i = 0; i < count; i++) {
            final Native.Frame frame = frames[i % RING];
            frame.moveBar(i);
            this.window.poll();
            waitUntil(due[i]);
            begin[i] = System.nanoTime();
            this.draw(frame, swapchain);
            end[i] = System.nanoTime();
        }
        // Of this chip only. How long drawing takes means little without it.
        final String clock = firstLine("/sys/class/devfreq/3d00000.gpu/cur_freq");
        LockSupport.parkNanos(200_000_000);
        final List<Native.Probe.Present> presents = this.probe.drain();
        this.close(swapchain);

        final List<Timing> timings = new ArrayList<>(count);
        int at = 0;
        for (int i = 0; i < count; i++) {
            while (at < presents.size() && presents.get(at).calledNs() < begin[i]) {
                at++;
            }
            final boolean found = at < presents.size() && presents.get(at).calledNs() <= end[i];
            if (!found || !presents.get(at).shown()) {
                timings.add(new Timing(due[i], begin[i], end[i], 0, false));
                continue;
            }
            final long shown = presents.get(at).shownNs();
            // Two frames cannot be shown within one refresh. Where the times say so, the first of
            // them was replaced before it got there and only its end was reported.
            final boolean replaced = at + 1 < presents.size() && presents.get(at + 1).shown()
                    && presents.get(at + 1).shownNs() - shown < this.refreshMs * 0.75e6;
            timings.add(new Timing(due[i], begin[i], end[i], shown, replaced));
        }

        this.raw.add("# " + String.join(", ", caption) + ", " + this.presentMode + ", graphics chip at " + clock + " Hz");
        for (final Timing t : timings) {
            this.raw.add(String.format(Locale.ROOT, "%.3f %.3f %.3f %s", (t.due - due[0]) / 1e6, (t.begin - t.due) / 1e6,
                    (t.end - t.begin) / 1e6, t.shown == 0 ? "-"
                            : String.format(Locale.ROOT, "%.3f%s", (t.shown - t.due) / 1e6, t.replaced ? " r" : "")));
        }
        this.save(); // so that a crash or Exit Game costs only the stage it happens in
        return timings;
    }

    private void quality(final String name, final Quality quality, final Native.Frame[] frames) throws IOException {
        final List<Timing> timings = this.paced(LOW_LATENCY, quality, frames, 4, false, name, "picture quality");
        this.summarise("", name, this.presentMode, timings);
    }

    // ----------------------------------------------------------- helpers --

    private long open(final Mode mode, final Quality quality) {
        Native.setenv("PLACEBO_JNI_LOW_LATENCY", mode.lowLatency ? "1" : "0");
        if (quality == Quality.HIGH) {
            this.placebo.plActivateHighQualityRendering();
        } else {
            this.placebo.plActivateFastRendering();
        }
        this.window.poll();
        final long swapchain = check(this.placebo.plCreateSwapchainWithBestPresentMode(
                this.vulkan, this.surface, mode.vsync), "swapchain for " + mode.name);
        this.placebo.plSwapchainResize(swapchain, this.window.width, this.window.height);
        return swapchain;
    }

    private void close(final long swapchain) {
        this.placebo.plDestroySwapchain(swapchain);
    }

    private void render(final Native.Frame frame, final int number, final long swapchain) {
        frame.moveBar(number);
        this.window.poll();
        this.draw(frame, swapchain);
    }

    /** libplacebo may refuse a frame while the window changes and wants to be asked again. */
    private void draw(final Native.Frame frame, final long swapchain) {
        for (int tries = 1; !this.placebo.plRenderAvFrame(frame.address(), this.vulkan, swapchain, this.renderer); tries++) {
            if (tries == 20) {
                throw new IllegalStateException("The renderer refused the same frame " + tries + " times");
            }
            this.raw.add("# a frame was refused, trying it again");
            LockSupport.parkNanos(10_000_000);
        }
    }

    private void show(final Native.Frame[] frames, final String... text) {
        // Game Mode changes the refresh rate only after the window has been in front for a moment.
        this.hold(frames, List.of(text), 8);
    }

    private void finish(final Native.Frame[] frames, final List<String> text) {
        this.window.poll();
        this.window.pressed = false;
        this.hold(frames, text, this.scale < 1 ? 40 : 600); // long enough to come back to
    }

    /** Keeps a page of text up, for as long as given or until something is pressed. */
    private void hold(final Native.Frame[] frames, final List<String> text, final double seconds) {
        for (final Native.Frame frame : frames) {
            frame.text(text);
        }
        final long swapchain = this.open(NORMAL, Quality.FAST);
        final long stop = System.nanoTime() + (long) (seconds * 1e9 * Math.min(1, this.scale * 2));
        for (int i = 0; System.nanoTime() < stop && !this.window.pressed; i++) {
            this.render(frames[i % RING], i, swapchain);
            LockSupport.parkNanos(10_000_000);
        }
        this.close(swapchain);
        this.probe.drain();
    }

    /** When each frame is handed over. The same unevenness every time, so that modes can be compared. */
    private long[] schedule(final int count, final boolean uneven, final long start) {
        // How long a frame waits depends on where in the refresh it arrives. At 120 Hz that hardly
        // moves during a stage, so the result would be down to the moment the stage began. The rate
        // is nudged there, by one or two percent, to go through the whole refresh twelve times.
        double periodMs = 1000 / STREAM_FPS;
        final double refreshes = periodMs / this.refreshMs;
        if (Math.abs(refreshes - Math.round(refreshes)) * count < 12) {
            periodMs = this.refreshMs * (Math.round(refreshes) + 12.0 / count);
        }
        final Random random = new Random(165);
        final long[] due = new long[count];
        long previous = 0;
        for (int i = 0; i < count; i++) {
            double lateMs = 0;
            if (uneven) {
                lateMs = Math.abs(random.nextGaussian()) * 1.5;
                if (random.nextDouble() < 0.20) {
                    lateMs += 8 + random.nextDouble() * 12;
                }
            }
            due[i] = Math.max(start + (long) ((i * periodMs + lateMs) * 1e6), previous + 200_000);
            previous = due[i];
        }
        return due;
    }

    private static void waitUntil(final long due) {
        long left;
        while ((left = due - System.nanoTime()) > 1_500_000) {
            LockSupport.parkNanos(left - 1_000_000);
        }
        while (System.nanoTime() < due) {
            Thread.onSpinWait();
        }
    }

    private void summarise(final String stage, final String name, final String mode, final List<Timing> timings) {
        final List<Double> delay = new ArrayList<>();
        final List<Double> render = new ArrayList<>();
        final int[] held = new int[5];
        int replaced = 0;
        int unknown = 0;
        long previous = 0;
        for (final Timing t : timings) {
            render.add((t.end - t.begin) / 1e6);
            if (t.shown == 0) {
                unknown++;
            } else if (t.replaced) {
                replaced++;
            } else {
                delay.add((t.shown - t.due) / 1e6);
                if (previous != 0 && t.shown - previous < 100_000_000) {
                    held[Math.min(4, (int) Math.round((t.shown - previous) / 1e6 / this.refreshMs))]++;
                }
                previous = t.shown;
            }
        }
        this.line("");
        this.line("  " + name + "  [" + mode + "]");
        if (delay.isEmpty()) {
            this.line("    no frame was reported as shown");
            return;
        }
        this.line(String.format(Locale.ROOT, "    delay:     typical %.1f ms, 1 in 20 above %.1f ms, 1 in 100 above %.1f ms",
                percentile(delay, 50), percentile(delay, 95), percentile(delay, 99)));
        final boolean tooSlow = percentile(delay, 50) > 100; // every frame waits for all the ones before it
        if (tooSlow) {
            this.line("    TOO SLOW:  drawing does not keep up with 60 fps, so the delay only shows how far it fell behind");
        }
        this.overview.add(tooSlow ? String.format(Locale.ROOT, "%-38s %21s", stage + name, "too slow for 60 fps")
                : String.format(Locale.ROOT, "%-38s %10.1f %10.1f", stage + name,
                        percentile(delay, 50), percentile(delay, 95)));
        this.line(String.format(Locale.ROOT, "    frames:    %d shown, %d replaced by a newer one, %d not reported",
                delay.size(), replaced, unknown));
        final int total = Math.max(1, Arrays.stream(held).sum());
        this.line(String.format(Locale.ROOT, "    held for:  1 refresh %d%%, 2: %d%%, 3: %d%%, 4 or more: %d%%",
                100 * (held[0] + held[1]) / total, 100 * held[2] / total, 100 * held[3] / total, 100 * held[4] / total));
        this.line(String.format(Locale.ROOT, "    rendering: typical %.2f ms in the call, 1 in 100 above %.2f ms",
                percentile(render, 50), percentile(render, 99)));
    }

    private static double percentile(final List<Double> values, final double percent) {
        final List<Double> sorted = values.stream().sorted().toList();
        return sorted.get((int) Math.min(sorted.size() - 1, Math.floor(sorted.size() * percent / 100)));
    }

    private static Native.Frame[] ring(final int width, final int height) {
        final Native.Frame[] frames = new Native.Frame[RING];
        Arrays.setAll(frames, i -> new Native.Frame(width, height));
        return frames;
    }

    private static long check(final long handle, final String what) {
        if (handle == 0) {
            throw new IllegalStateException("Could not create the " + what);
        }
        return handle;
    }

    // ------------------------------------------------------------ report --

    private void onLog(final int level, final String message) {
        synchronized (this.rendererLog) {
            if (this.rendererLog.size() < 600) {
                this.rendererLog.add("[" + level + "] " + message);
            }
        }
        final int at = message.indexOf("VK_PRESENT_MODE_");
        if (at >= 0) {
            this.presentMode = message.substring(at + 16).split("_KHR| ")[0];
        } else if (message.startsWith("Using Immediate present mode")) {
            this.presentMode = "IMMEDIATE";
        }
    }

    private String fromLog(final String key) {
        synchronized (this.rendererLog) {
            for (final String entry : this.rendererLog) {
                final int at = entry.indexOf(key);
                if (at >= 0) {
                    return entry.substring(at + key.length()).trim();
                }
            }
        }
        return "unknown";
    }

    private void heading(final String title, final String explanation) {
        this.line("");
        this.line(title + " - " + explanation);
    }

    private void line(final String text) {
        this.report.add(text);
        System.out.println(text);
    }

    private void warn(final String text) {
        this.warning = text; // for the last page
        this.line("WARNING:   " + text);
    }

    private Path save() throws IOException {
        if (this.file == null) {
            final Path folder = Path.of(System.getenv().getOrDefault("PXTEST_OUT", "."));
            final String name = "renderer-test-" + (this.refreshMs > 0 ? Math.round(1000 / this.refreshMs) + "hz" : "failed");
            this.file = folder.resolve(name + ".txt");
            for (int i = 2; Files.exists(this.file); i++) { // never replaces an earlier run
                this.file = folder.resolve(name + "-" + i + ".txt");
            }
        }
        final List<String> all = new ArrayList<>(this.report);
        all.add("");
        all.add("---- everything below is detail for working on the renderer ----");
        all.add("");
        synchronized (this.rendererLog) {
            all.addAll(this.rendererLog);
        }
        all.add("");
        all.add("due ms, call began after, call took, shown after due (r: replaced)");
        all.addAll(this.raw);
        Files.write(this.file, all);
        return this.file;
    }

    private static String firstLine(final String path) {
        try {
            return Files.readString(Path.of(path)).replace("\0", "").trim();
        } catch (final IOException | RuntimeException e) {
            return "unknown";
        }
    }

    private static String osName() {
        try {
            String name = "unknown";
            String build = "";
            for (final String entry : Files.readAllLines(Path.of("/etc/os-release"))) {
                if (entry.startsWith("PRETTY_NAME=")) {
                    name = entry.substring(12).replace("\"", "");
                } else if (entry.startsWith("BUILD_ID=") || entry.startsWith("IMAGE_VERSION=")
                        || entry.startsWith("OSTREE_VERSION=")) {
                    build = " (" + entry.substring(entry.indexOf('=') + 1).replace("\"", "").replace("'", "") + ")";
                }
            }
            return name + build;
        } catch (final IOException e) {
            return "unknown";
        }
    }
}
