import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** The few C functions the test needs, called without any wrapper library. */
final class Native {

    static final Arena ARENA = Arena.global();
    static final SymbolLookup LIBC = Linker.nativeLinker().defaultLookup();

    private Native() {
    }

    static MethodHandle fn(final MemorySegment address, final MemoryLayout result, final MemoryLayout... args) {
        final FunctionDescriptor descriptor = result == null
                ? FunctionDescriptor.ofVoid(args) : FunctionDescriptor.of(result, args);
        return Linker.nativeLinker().downcallHandle(address, descriptor);
    }

    static MethodHandle fn(final SymbolLookup lookup, final String name, final MemoryLayout result,
                           final MemoryLayout... args) {
        return fn(lookup.find(name).orElseThrow(() -> new UnsatisfiedLinkError("missing function " + name)),
                result, args);
    }

    static Object call(final MethodHandle handle, final Object... args) {
        try {
            return handle.invokeWithArguments(args);
        } catch (final Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Sets a variable for the native code in this process, which System.getenv() does not see. */
    static void setenv(final String name, final String value) {
        call(fn(LIBC, "setenv", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT),
                ARENA.allocateFrom(name), ARENA.allocateFrom(value), 1);
    }

    /** A fullscreen X11 window, which is what Game Mode and every desktop can show. */
    static final class Window {
        private static final int CONFIGURE_NOTIFY = 22;
        private static final int KEY_PRESS = 2;
        private static final int BUTTON_PRESS = 4;

        private final SymbolLookup x11 = SymbolLookup.libraryLookup("libX11.so.6", ARENA);
        private final MethodHandle pending = fn(this.x11, "XPending", JAVA_INT, ADDRESS);
        private final MethodHandle nextEvent = fn(this.x11, "XNextEvent", JAVA_INT, ADDRESS, ADDRESS);
        private final MemorySegment event = ARENA.allocate(192, 8);
        private final MemorySegment display;
        private final long window;
        int width;
        int height;
        boolean pressed;

        Window(final String title) {
            call(fn(this.x11, "XInitThreads", JAVA_INT));
            this.display = (MemorySegment) call(fn(this.x11, "XOpenDisplay", ADDRESS, ADDRESS), MemorySegment.NULL);
            if (this.display.address() == 0) {
                throw new IllegalStateException("There is no X11 display to open a window on");
            }
            final int screen = (int) call(fn(this.x11, "XDefaultScreen", JAVA_INT, ADDRESS), this.display);
            final long root = (long) call(fn(this.x11, "XDefaultRootWindow", JAVA_LONG, ADDRESS), this.display);
            this.width = (int) call(fn(this.x11, "XDisplayWidth", JAVA_INT, ADDRESS, JAVA_INT), this.display, screen);
            this.height = (int) call(fn(this.x11, "XDisplayHeight", JAVA_INT, ADDRESS, JAVA_INT), this.display, screen);
            this.window = (long) call(fn(this.x11, "XCreateSimpleWindow", JAVA_LONG, ADDRESS, JAVA_LONG, JAVA_INT,
                            JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG),
                    this.display, root, 0, 0, this.width, this.height, 0, 0L, 0L);
            call(fn(this.x11, "XStoreName", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS),
                    this.display, this.window, ARENA.allocateFrom(title));

            final MethodHandle atom = fn(this.x11, "XInternAtom", JAVA_LONG, ADDRESS, ADDRESS, JAVA_INT);
            final long state = (long) call(atom, this.display, ARENA.allocateFrom("_NET_WM_STATE"), 0);
            final long fullscreen = (long) call(atom, this.display,
                    ARENA.allocateFrom("_NET_WM_STATE_FULLSCREEN"), 0);
            call(fn(this.x11, "XChangeProperty", JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT,
                            JAVA_INT, ADDRESS, JAVA_INT),
                    this.display, this.window, state, 4L /* XA_ATOM */, 32, 0 /* PropModeReplace */,
                    ARENA.allocateFrom(JAVA_LONG, fullscreen), 1);

            final long mask = (1L << 17) /* StructureNotify */ | 1L /* KeyPress */ | (1L << 2) /* ButtonPress */;
            call(fn(this.x11, "XSelectInput", JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG), this.display, this.window, mask);
            call(fn(this.x11, "XMapRaised", JAVA_INT, ADDRESS, JAVA_LONG), this.display, this.window);
            call(fn(this.x11, "XSync", JAVA_INT, ADDRESS, JAVA_INT), this.display, 0);
        }

        void poll() {
            while ((int) call(this.pending, this.display) > 0) {
                call(this.nextEvent, this.display, this.event);
                switch (this.event.get(JAVA_INT, 0)) {
                    case CONFIGURE_NOTIFY -> {
                        this.width = this.event.get(JAVA_INT, 56);
                        this.height = this.event.get(JAVA_INT, 60);
                    }
                    case KEY_PRESS, BUTTON_PRESS -> this.pressed = true;
                    default -> {
                    }
                }
            }
        }

        long createSurface(final long createXcbSurface, final long vkInstance) {
            final SymbolLookup x11xcb = SymbolLookup.libraryLookup("libX11-xcb.so.1", ARENA);
            final MemorySegment connection = (MemorySegment) call(
                    fn(x11xcb, "XGetXCBConnection", ADDRESS, ADDRESS), this.display);
            final MemorySegment info = ARENA.allocate(40, 8); // VkXcbSurfaceCreateInfoKHR
            info.set(JAVA_INT, 0, 1000005000);
            info.set(ADDRESS, 24, connection);
            info.set(JAVA_INT, 32, (int) this.window);
            final MemorySegment surface = ARENA.allocate(8, 8);
            final int result = (int) call(fn(MemorySegment.ofAddress(createXcbSurface), JAVA_INT,
                    JAVA_LONG, ADDRESS, ADDRESS, ADDRESS), vkInstance, info, MemorySegment.NULL, surface);
            if (result != 0) {
                throw new IllegalStateException("vkCreateXcbSurfaceKHR returned " + result);
            }
            return surface.get(JAVA_LONG, 0);
        }
    }

    /** The layer in present_probe.c, which the Vulkan loader has already put under the renderer. */
    static final class Probe {
        record Present(long calledNs, long shownNs, boolean shown) {
        }

        private static final int RECORD_SIZE = 32;
        private static final int MAX = 65536;
        private final MemorySegment records = ARENA.allocate((long) RECORD_SIZE * MAX, 8);
        private final MethodHandle drain;
        private final MethodHandle getInfo;

        Probe(final String library) {
            final SymbolLookup lookup = SymbolLookup.libraryLookup(library, ARENA);
            this.drain = fn(lookup, "probe_drain", JAVA_INT, ADDRESS, JAVA_INT);
            this.getInfo = fn(lookup, "probe_get_info", null, ADDRESS);
        }

        List<Present> drain() {
            final int count = (int) call(this.drain, this.records, MAX);
            final List<Present> presents = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                final long at = (long) i * RECORD_SIZE;
                presents.add(new Present(this.records.get(JAVA_LONG, at + 8), this.records.get(JAVA_LONG, at + 16),
                        this.records.get(JAVA_LONG, at + 24) == 0));
            }
            return presents;
        }

        /** can_wait, present_mode, min_images, format, color_space, width, height, swapchains. */
        int[] info() {
            final MemorySegment info = ARENA.allocate(32, 4);
            call(this.getInfo, info);
            return info.toArray(JAVA_INT);
        }
    }

    /**
     * A software NV12 frame allocated by the FFmpeg inside the renderer library, with a picture
     * that can be changed cheaply: a gradient, a bar that moves and some lines of text.
     */
    static final class Frame {
        private static final int NV12 = 23;
        private static final int BAR_WIDTH = 24;
        private final MemorySegment frame;
        private final MemorySegment luma;
        private final int stride;
        private final int width;
        private final int height;
        private int barX = -1;

        Frame(final int width, final int height) {
            final SymbolLookup av = SymbolLookup.loaderLookup();
            this.width = width;
            this.height = height;
            this.frame = ((MemorySegment) call(fn(av, "av_frame_alloc", ADDRESS))).reinterpret(512);
            this.frame.set(JAVA_INT, 104, width);
            this.frame.set(JAVA_INT, 108, height);
            this.frame.set(JAVA_INT, 116, NV12);
            final int result = (int) call(fn(av, "av_frame_get_buffer", JAVA_INT, ADDRESS, JAVA_INT), this.frame, 0);
            if (result < 0) {
                throw new IllegalStateException("av_frame_get_buffer returned " + result);
            }
            this.stride = this.frame.get(JAVA_INT, 64);
            this.luma = this.frame.get(ADDRESS, 0).reinterpret((long) this.stride * height);
            for (int y = 0; y < height; y++) {
                this.luma.asSlice((long) y * this.stride, width).fill(background(y));
            }
            final int chromaStride = this.frame.get(JAVA_INT, 68);
            final MemorySegment chroma = this.frame.get(ADDRESS, 8).reinterpret((long) chromaStride * (height / 2));
            for (int y = 0; y < height / 2; y++) {
                for (int x = 0; x < width; x += 2) {
                    chroma.set(JAVA_BYTE, (long) y * chromaStride + x, (byte) (128 + 40 * x / width));
                    chroma.set(JAVA_BYTE, (long) y * chromaStride + x + 1, (byte) (128 - 20 * y / height));
                }
            }
        }

        long address() {
            return this.frame.address();
        }

        private byte background(final int y) {
            return (byte) (28 + 40 * y / this.height);
        }

        private void fill(final int x, final int y, final int w, final int h, final int value) {
            for (int row = Math.max(y, 0); row < Math.min(y + h, this.height); row++) {
                this.luma.asSlice((long) row * this.stride + x, w).fill(value < 0 ? this.background(row) : (byte) value);
            }
        }

        /** Moves the bar once across the picture every two seconds at 60 fps. */
        void moveBar(final int number) {
            final int top = this.height * 3 / 4;
            final int size = this.height / 6;
            if (this.barX >= 0) {
                this.fill(this.barX, top, BAR_WIDTH, size, -1);
            }
            this.barX = (int) ((long) (number % 120) * (this.width - BAR_WIDTH) / 120);
            this.fill(this.barX, top, BAR_WIDTH, size, 235);
        }

        void text(final List<String> lines) {
            final int scale = Math.max(2, this.height / 270);
            this.fill(0, 0, this.width, this.height * 3 / 4, -1);
            for (int i = 0; i < lines.size(); i++) {
                final int y = scale * (12 + i * 11);
                if (y + scale * 7 > this.height * 3 / 4) {
                    return;
                }
                this.line(lines.get(i).toUpperCase(), scale * 14, y, scale);
            }
        }

        private void line(final String text, final int left, final int y, final int scale) {
            for (int i = 0; i < text.length(); i++) {
                final int glyph = text.charAt(i) - ' ';
                final int x = left + i * 6 * scale;
                if (glyph < 0 || glyph >= FONT.length() / 10 || x + 6 * scale > this.width) {
                    continue;
                }
                for (int column = 0; column < 5; column++) {
                    final int at = glyph * 10 + column * 2;
                    final int bits = Integer.parseInt(FONT, at, at + 2, 16);
                    for (int row = 0; row < 7; row++) {
                        if ((bits >> row & 1) != 0) {
                            this.fill(x + column * scale, y + row * scale, scale, scale, 225);
                        }
                    }
                }
            }
        }

        /** 5x7 glyphs from space to Z, one byte per column with the top pixel in the lowest bit. */
        private static final String FONT = ""
                + "0000000000" + "00005F0000" + "0007000700" + "147F147F14" + "242A7F2A12" + "2313086462"
                + "3649562050" + "0008070300" + "001C224100" + "0041221C00" + "2A1C7F1C2A" + "08083E0808"
                + "0080703000" + "0808080808" + "0000606000" + "2010080402" + "3E5149453E" + "00427F4000"
                + "7249494946" + "2141494D33" + "1814127F10" + "2745454539" + "3C4A494931" + "4121110907"
                + "3649494936" + "464949291E" + "0000140000" + "0040340000" + "0008142241" + "1414141414"
                + "0041221408" + "0201590906" + "3E415D594E" + "7C1211127C" + "7F49494936" + "3E41414122"
                + "7F4141413E" + "7F49494941" + "7F09090901" + "3E41415173" + "7F0808087F" + "00417F4100"
                + "2040413F01" + "7F08142241" + "7F40404040" + "7F021C027F" + "7F0408107F" + "3E4141413E"
                + "7F09090906" + "3E4151215E" + "7F09192946" + "2649494932" + "03017F0103" + "3F4040403F"
                + "1F2040201F" + "3F4038403F" + "6314081463" + "0304780403" + "6159494D43";
    }
}
