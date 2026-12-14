package dev.utsvpn.android;

import java.nio.charset.StandardCharsets;

/** Owned by one GhosttyView. All native calls are confined to the main thread. */
final class GhosttyCore implements AutoCloseable {
    static { System.loadLibrary("uts_ghostty"); }

    private long handle;
    int columns;
    int rows;
    // [cursor, offset, visible lines, total lines, modes] then [codepoint, fg, bg, flags].
    int[] cells;

    void size(int cols, int lines, int width, int height) {
        if (handle == 0) {
            handle = create(cols, lines);
            if (handle == 0) throw new IllegalStateException("Ghostty initialization failed");
        }
        resize(handle, cols, lines, width, height);
        if (cols != columns || rows != lines) {
            columns = cols;
            rows = lines;
            cells = new int[5 + cols * lines * 4];
        }
    }

    byte[] feed(byte[] data) { return handle == 0 ? null : write(handle, data); }
    boolean read() { return handle != 0 && snapshot(handle, cells); }
    void move(int delta) { if (handle != 0) scroll(handle, delta); }
    int modes() { return cells == null ? 0 : cells[4]; }

    @Override public void close() {
        destroy(handle);
        handle = 0;
        cells = null;
        columns = rows = 0;
    }

    // Exercise the packaged ABI before asking for a login on a new installation.
    static boolean check() {
        try (GhosttyCore core = new GhosttyCore()) {
            core.size(16, 2, 10, 20);
            core.feed("A\r\nB\r\nC".getBytes(StandardCharsets.UTF_8));
            if (!core.read() || core.cells[5] != 'B') return false;
            core.move(-1);
            if (!core.read() || core.cells[5] != 'A') return false;
            core.move(0);
            core.feed("\r\n\033[32m好\033[0m".getBytes(StandardCharsets.UTF_8));
            return core.read() && core.cells[5 + 16 * 4] == '好';
        }
    }

    private static native long create(int cols, int rows);
    private static native void destroy(long handle);
    private static native void resize(long handle, int cols, int rows, int width, int height);
    private static native byte[] write(long handle, byte[] bytes);
    private static native boolean snapshot(long handle, int[] cells);
    private static native void scroll(long handle, int delta);
}
