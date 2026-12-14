// Ghostty VT adapter based on Tinyhack SSH's ghostty_jni.cpp (Yohanes, MIT).
// The UI thread owns each terminal, including its lifetime and all frame updates.
#include <jni.h>
#include <ghostty/vt.h>
#include <algorithm>
#include <memory>
#include <vector>

namespace {
struct Screen {
    GhosttyTerminal vt = nullptr;
    GhosttyRenderState frame = nullptr;
    GhosttyRenderStateRowIterator row = nullptr;
    GhosttyRenderStateRowCells cells = nullptr;
    std::vector<jint> buffer;
    std::vector<uint8_t> responses;
    ~Screen() {
        if (cells) ghostty_render_state_row_cells_free(cells);
        if (row) ghostty_render_state_row_iterator_free(row);
        if (frame) ghostty_render_state_free(frame);
        if (vt) ghostty_terminal_free(vt);
    }
    bool mode(GhosttyMode key) {
        GhosttyTerminalModeConfig mode{key, false};
        return ghostty_terminal_get(vt, GHOSTTY_TERMINAL_DATA_MODE, &mode) == GHOSTTY_SUCCESS && mode.value;
    }
};

void reply(GhosttyTerminal, void* userdata, const uint8_t* data, size_t n) {
    auto& out = static_cast<Screen*>(userdata)->responses;
    if (n && n <= 65536 - out.size()) out.insert(out.end(), data, data + n);
}

jint argb(GhosttyColorRgb color) {
    return 0xff000000u | (color.r << 16) | (color.g << 8) | color.b;
}
}

#define BRIDGE(name) Java_dev_utsvpn_android_GhosttyCore_##name
extern "C" {
JNIEXPORT jlong JNICALL BRIDGE(create)(JNIEnv*, jclass, jint cols, jint rows) {
    auto s = std::make_unique<Screen>();
    if (ghostty_terminal_new(nullptr, &s->vt, cols, rows) != GHOSTTY_SUCCESS ||
        ghostty_render_state_new(nullptr, &s->frame) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_iterator_new(nullptr, &s->row) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_cells_new(nullptr, &s->cells) != GHOSTTY_SUCCESS) return 0;
    ghostty_terminal_set(s->vt, GHOSTTY_TERMINAL_OPT_USERDATA, s.get());
    ghostty_terminal_set(s->vt, GHOSTTY_TERMINAL_OPT_WRITE_PTY, reinterpret_cast<const void*>(reply));
    return reinterpret_cast<jlong>(s.release());
}

JNIEXPORT void JNICALL BRIDGE(destroy)(JNIEnv*, jclass, jlong ptr) {
    delete reinterpret_cast<Screen*>(ptr);
}

JNIEXPORT void JNICALL BRIDGE(resize)(JNIEnv*, jclass, jlong ptr, jint cols, jint rows, jint cw, jint ch) {
    ghostty_terminal_resize(reinterpret_cast<Screen*>(ptr)->vt, cols, rows, cw, ch);
}

JNIEXPORT jbyteArray JNICALL BRIDGE(write)(JNIEnv* env, jclass, jlong ptr, jbyteArray bytes) {
    auto* s = reinterpret_cast<Screen*>(ptr);
    const int count = env->GetArrayLength(bytes);
    auto* data = env->GetByteArrayElements(bytes, nullptr);
    if (!data) return nullptr;
    ghostty_terminal_vt_write(s->vt, reinterpret_cast<uint8_t*>(data), count);
    env->ReleaseByteArrayElements(bytes, data, JNI_ABORT);
    auto& out = s->responses;
    if (out.empty()) return nullptr;
    auto result = env->NewByteArray(out.size());
    if (result) env->SetByteArrayRegion(result, 0, out.size(), reinterpret_cast<const jbyte*>(out.data()));
    out.clear();
    return result;
}

JNIEXPORT void JNICALL BRIDGE(scroll)(JNIEnv*, jclass, jlong ptr, jint delta) {
    GhosttyTerminalScrollViewport vp{};
    vp.tag = delta == 0 ? GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM : GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA;
    vp.value.delta = delta;
    ghostty_terminal_scroll_viewport(reinterpret_cast<Screen*>(ptr)->vt, vp);
}

// Header: cursor index, offset, viewport length, total lines, mode bits.
// Cells: base Unicode codepoint, foreground, background and text attributes.
JNIEXPORT jboolean JNICALL BRIDGE(snapshot)(JNIEnv* env, jclass, jlong ptr, jintArray frame) {
    auto& s = *reinterpret_cast<Screen*>(ptr);
    if (ghostty_render_state_update(s.frame, s.vt) != GHOSTTY_SUCCESS) return false;
    uint16_t cols = 0, rows = 0, cx = 0, cy = 0;
    ghostty_render_state_get(s.frame, GHOSTTY_RENDER_STATE_DATA_COLS, &cols);
    ghostty_render_state_get(s.frame, GHOSTTY_RENDER_STATE_DATA_ROWS, &rows);
    const size_t length = 5 + size_t(rows) * cols * 4;
    if (length != static_cast<size_t>(env->GetArrayLength(frame))) return false;
    s.buffer.assign(length, 0);
    auto& b = s.buffer;
    bool visible = false, cursor = false, mouse = false;
    ghostty_render_state_get(s.frame, GHOSTTY_RENDER_STATE_DATA_CURSOR_VISIBLE, &visible);
    ghostty_render_state_get(s.frame, GHOSTTY_RENDER_STATE_DATA_CURSOR_VIEWPORT_HAS_VALUE, &cursor);
    ghostty_render_state_get(s.frame, GHOSTTY_RENDER_STATE_DATA_CURSOR_VIEWPORT_X, &cx);
    ghostty_render_state_get(s.frame, GHOSTTY_RENDER_STATE_DATA_CURSOR_VIEWPORT_Y, &cy);
    b[0] = visible && cursor ? int(cy) * cols + cx : -1;
    GhosttyTerminalScrollbar bar{};
    ghostty_terminal_get(s.vt, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
    b[1] = bar.offset;
    b[2] = bar.len;
    b[3] = bar.total;
    GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
    ghostty_terminal_get(s.vt, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen);
    ghostty_terminal_get(s.vt, GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &mouse);
    b[4] = (screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE ? 1 : 0)
            | (s.mode(GHOSTTY_MODE_CURSOR_KEYS) ? 2 : 0)
            | (mouse && s.mode(GHOSTTY_MODE_MOUSE_FORMAT_SGR) ? 4 : 0)
            | (s.mode(GHOSTTY_MODE_BRACKETED_PASTE) ? 8 : 0);
    ghostty_render_state_get(s.frame, GHOSTTY_RENDER_STATE_DATA_ROW_ITERATOR, &s.row);
    for (int y = 0; y < rows && ghostty_render_state_row_iterator_next(s.row); ++y) {
        ghostty_render_state_row_get(s.row, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS, &s.cells);
        for (int x = 0; x < cols && ghostty_render_state_row_cells_next(s.cells); ++x) {
            size_t i = 5 + 4 * (size_t(y) * cols + x);
            uint32_t base = 0;
            GhosttyCodepointBuffer text{&base, 1, 0};
            ghostty_render_state_row_cells_get(s.cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_BUF, &text);
            b[i] = base <= 0x10ffff ? base : 0xfffd;
            GhosttyColorRgb color{};
            if (ghostty_render_state_row_cells_get(s.cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_FG_COLOR, &color) == GHOSTTY_SUCCESS)
                b[i+1] = argb(color);
            if (ghostty_render_state_row_cells_get(s.cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_BG_COLOR, &color) == GHOSTTY_SUCCESS)
                b[i+2] = argb(color);
            bool styled = false;
            ghostty_render_state_row_cells_get(s.cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_HAS_STYLING, &styled);
            if (!styled) continue;
            GhosttyStyle st;
            ghostty_style_default(&st);
            ghostty_render_state_row_cells_get(s.cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_STYLE, &st);
            b[i+3] = (st.flags & GHOSTTY_STYLE_FLAG_BOLD ? 1 : 0)
                    | (st.flags & GHOSTTY_STYLE_FLAG_ITALIC ? 2 : 0)
                    | (GHOSTTY_STYLE_UNDERLINE(st) != GHOSTTY_SGR_UNDERLINE_NONE ? 4 : 0)
                    | (st.flags & GHOSTTY_STYLE_FLAG_INVERSE ? 8 : 0)
                    | (st.flags & GHOSTTY_STYLE_FLAG_INVISIBLE ? 16 : 0)
                    | (st.flags & GHOSTTY_STYLE_FLAG_FAINT ? 32 : 0)
                    | (st.flags & GHOSTTY_STYLE_FLAG_STRIKETHROUGH ? 64 : 0);
        }
    }
    env->SetIntArrayRegion(frame, 0, length, b.data());
    ghostty_render_state_clean(s.frame);
    return true;
}
}
