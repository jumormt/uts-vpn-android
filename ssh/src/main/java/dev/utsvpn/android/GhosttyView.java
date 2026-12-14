package dev.utsvpn.android;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.OverScroller;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Native Canvas terminal. Gesture routing adapted from Tinyhack SSH's TerminalView (MIT). */
public final class GhosttyView extends View {
    interface Listener {
        void size(int columns, int rows);
        void input(byte[] bytes);
        void suggest(List<Suggestions.Match> matches);
        void ctrlChanged(boolean active);
    }

    private static final int BG = 0xff0d141a, FG = 0xffe2ecf1, CURSOR = 0xffbdf685;
    private final GhosttyCore core = new GhosttyCore();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint fill = new Paint();
    private final char[] glyph = new char[2];
    private final OverScroller scroller;
    private final GestureDetector touch;
    private final ScaleGestureDetector pinch;
    private float cellWidth, baseline, carry, fontSp;
    private int cellHeight, lastY;
    private boolean dirty, ctrl, active, zooming;
    private Listener listener;
    private List<Suggestions.Match> suggestions = List.of();

    public GhosttyView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setFocusableInTouchMode(true);
        setBackgroundColor(BG);
        setKeepScreenOn(false);
        paint.setTypeface(Typeface.MONOSPACE);
        scroller = new OverScroller(context);
        touch = new GestureDetector(context, new Gestures());
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float size = Math.max(9, Math.min(24, fontSp * detector.getScaleFactor()));
                if (Math.abs(size - fontSp) < 0.5f) return false;
                setFont(size);
                return true;
            }

            @Override public void onScaleEnd(ScaleGestureDetector detector) {
                context.getSharedPreferences("display", 0).edit().putFloat("size", fontSp).apply();
            }
        });
        setFont(context.getSharedPreferences("display", 0).getFloat("size", 13));
    }

    void attach(Listener listener) {
        this.listener = listener;
        measureGrid();
    }

    void active(boolean value) {
        active = value;
        if (!value) {
            getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0);
        }
        invalidate();
    }

    void destroy() {
        listener = null;
        scroller.forceFinished(true);
        core.close();
    }

    private void setFont(float sp) {
        paint.setFakeBoldText(false);
        paint.setTextSkewX(0);
        fontSp = sp;
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, getResources().getDisplayMetrics()));
        cellWidth = Math.max(1, paint.measureText("M"));
        Paint.FontMetrics metrics = paint.getFontMetrics();
        cellHeight = (int) Math.ceil((metrics.descent - metrics.ascent) * 1.08f);
        baseline = (cellHeight - metrics.descent - metrics.ascent) / 2;
        measureGrid();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) { measureGrid(); }

    private void measureGrid() {
        if (listener == null || cellHeight == 0 || getWidth() < 2 * cellWidth || getHeight() < cellHeight) return;
        int columns = Math.min(480, (int) (getWidth() / cellWidth));
        int rows = Math.min(250, getHeight() / cellHeight);
        boolean changed = columns != core.columns || rows != core.rows;
        core.size(columns, rows, Math.round(cellWidth), cellHeight);
        if (changed) listener.size(columns, rows);
        refresh();
    }

    // Coalesce bursts of SSH output into a single native snapshot per display frame.
    void feed(byte[] bytes) {
        byte[] reply = core.feed(bytes);
        if (reply != null && active) listener.input(reply);
        refresh();
    }

    private void refresh() { dirty = true; postInvalidateOnAnimation(); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (core.cells == null) return;
        if (dirty) {
            if (!core.read()) return;
            dirty = false;
            List<Suggestions.Match> matches = matches();
            if (!matches.equals(suggestions)) {
                suggestions = matches;
                post(() -> { if (listener != null) listener.suggest(suggestions); });
            }
        }
        int[] frame = core.cells;
        int cursor = frame[0];
        // Paint backgrounds first so the next cell never covers a wide glyph.
        for (int cell = 0; cell < core.columns * core.rows; cell++) {
            int i = 5 + cell * 4;
            int bg = (frame[i+3] & 8) != 0 ? fallback(frame[i+1], FG) : frame[i+2];
            if (cell == cursor && active) bg = CURSOR;
            if (bg == 0 || bg == BG) continue;
            float x = (cell % core.columns) * cellWidth;
            int y = (cell / core.columns) * cellHeight;
            fill.setColor(bg);
            canvas.drawRect(x, y, x + cellWidth + 0.5f, y + cellHeight, fill);
        }
        for (int cell = 0; cell < core.columns * core.rows; cell++) {
            int i = 5 + cell * 4, cp = frame[i], flags = frame[i+3];
            if (cp == 0 || (flags & 16) != 0 || (cp == ' ' && (flags & 4) == 0)) continue;
            int color = (flags & 8) == 0 ? fallback(frame[i+1], FG) : fallback(frame[i+2], BG);
            paint.setColor(cell == cursor && active ? BG : color);
            if ((flags & 32) != 0) paint.setAlpha(155);
            paint.setFakeBoldText((flags & 1) != 0);
            paint.setTextSkewX((flags & 2) != 0 ? -0.2f : 0);
            paint.setUnderlineText((flags & 4) != 0);
            paint.setStrikeThruText((flags & 64) != 0);
            int count = Character.toChars(cp, glyph, 0);
            canvas.drawText(glyph, 0, count, (cell % core.columns) * cellWidth,
                    (cell / core.columns) * cellHeight + baseline, paint);
        }
        if (frame[3] > frame[2] && frame[1] + frame[2] < frame[3]) {
            float unit = (float) getHeight() / frame[3];
            fill.setColor(0xc8bdf685);
            float top = frame[1] * unit;
            canvas.drawRoundRect(getWidth() - 6, top, getWidth(), top + Math.max(20, frame[2] * unit), 3, 3, fill);
        }
    }

    private static int fallback(int color, int defaultColor) { return color == 0 ? defaultColor : color; }

    private String text(int from, int to) {
        StringBuilder result = new StringBuilder();
        for (int i = from; i < to; i++) {
            int cp = core.cells[5 + i * 4];
            int flags = core.cells[8 + i * 4];
            result.appendCodePoint(cp == 0 || (flags & 16) != 0 ? ' ' : cp);
        }
        return result.toString();
    }

    private List<Suggestions.Match> matches() {
        int cursor = core.cells[0];
        if (!active || cursor < 0 || cursor >= core.rows * core.columns || (core.modes() & 1) != 0) return List.of();
        return Suggestions.forLine(text(cursor - cursor % core.columns, cursor));
    }

    void complete(Suggestions.Match match) {
        if (!dirty && matches().contains(match)) send(match.suffix());
    }

    private void selectScreen() {
        if (core.cells == null) return;
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < core.rows; i++) {
            String line = text(i * core.columns, (i + 1) * core.columns);
            output.append(line.replaceFirst(" +$", "")).append('\n');
        }
        ScrollView scroll = new ScrollView(getContext());
        TextView content = new TextView(getContext());
        content.setTypeface(Typeface.MONOSPACE);
        content.setTextSize(13);
        content.setTextIsSelectable(true);
        content.setPadding(36, 24, 36, 24);
        content.setText(output.toString());
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(getContext()).setTitle(UiText.text("Hold to select and copy", "长按选择并复制"))
                .setView(scroll).setPositiveButton(android.R.string.ok, null).create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {
        @Override public boolean onDown(MotionEvent event) {
            scroller.forceFinished(true);
            carry = 0;
            return true;
        }
        @Override public boolean onSingleTapUp(MotionEvent event) { return !zooming && performClick(); }
        @Override public void onLongPress(MotionEvent event) { if (!zooming) selectScreen(); }
        @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
            if (!zooming) scrollPixels(dy, b.getX(), b.getY());
            return true;
        }
        @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
            if (zooming || (core.modes() & 5) != 0 || Math.abs(vy) < Math.abs(vx)) return false;
            lastY = 0;
            scroller.fling(0, 0, 0, (int) -vy, 0, 0, -100000, 100000);
            postInvalidateOnAnimation();
            return true;
        }
    }

    private void scrollPixels(float dy, float x, float y) {
        carry += dy;
        int lines = (int) (carry / cellHeight);
        if (lines == 0) return;
        carry -= lines * cellHeight;
        if ((core.modes() & 4) != 0) {
            String mouse = "\033[<" + (lines > 0 ? 65 : 64) + ";" + Math.max(1, (int)(x/cellWidth)+1)
                    + ";" + Math.max(1, (int)(y/cellHeight)+1) + "M";
            for (int i = 0; i < Math.min(12, Math.abs(lines)); i++) send(mouse);
        } else if ((core.modes() & 1) != 0) {
            for (int i = 0; i < Math.min(12, Math.abs(lines)); i++) arrow(lines > 0 ? 'B' : 'A');
        } else {
            core.move(lines);
            refresh();
        }
    }

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset() && (core.modes() & 5) == 0) {
            int y = scroller.getCurrY();
            scrollPixels(y - lastY, 0, 0);
            lastY = y;
            postInvalidateOnAnimation();
        }
    }

    // Gestures.onSingleTapUp delegates to performClick after ruling out a pinch.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) zooming = false;
        if (event.getPointerCount() > 1) zooming = true;
        pinch.onTouchEvent(event);
        touch.onTouchEvent(event);
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        if (active) {
            requestFocus();
            getContext().getSystemService(InputMethodManager.class).showSoftInput(this, 0);
        }
        return true;
    }

    void latest() {
        scroller.forceFinished(true);
        core.move(0);
        refresh();
    }

    void setCtrl(boolean value) {
        ctrl = value;
        listener.ctrlChanged(value);
    }

    void toggleCtrl() { setCtrl(!ctrl); }
    void arrow(char key) { send(((core.modes() & 2) != 0 ? "\033O" : "\033[") + key); }

    void send(String value) {
        if (!active || value.isEmpty() || listener == null) return;
        if (ctrl) {
            setCtrl(false);
            if (value.length() == 1) {
                char c = Character.toUpperCase(value.charAt(0));
                if (c >= '@' && c <= '_') value = String.valueOf((char) (c & 31));
            }
        }
        latest();
        listener.input(value.getBytes(StandardCharsets.UTF_8));
    }

    @Override public boolean onCheckIsTextEditor() { return active; }

    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        if (!active) return null;
        info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | EditorInfo.IME_ACTION_NONE;
        return new BaseInputConnection(this, false) {
            @Override public boolean commitText(CharSequence chars, int newPosition) {
                getEditable().clear();
                if (chars == null) return true;
                String text = chars.toString().replace("\r\n", "\n");
                if (text.length() > 1 && text.contains("\n")) {
                    confirmPaste(text);
                } else send(text.replace('\n', '\r'));
                return true;
            }
            @Override public boolean performEditorAction(int action) { send("\r"); return true; }
            @Override public boolean deleteSurroundingText(int before, int after) {
                for (int i = 0; i < Math.min(before, 128); i++) send("\177");
                for (int i = 0; i < Math.min(after, 128); i++) send("\033[3~");
                return true;
            }
            @Override public boolean sendKeyEvent(KeyEvent event) {
                return event.getAction() != KeyEvent.ACTION_DOWN || onKeyDown(event.getKeyCode(), event);
            }
        };
    }

    private void confirmPaste(String text) {
        new AlertDialog.Builder(getContext()).setMessage(UiText.text("Pasting multiple lines may run commands immediately. Continue?", "粘贴的内容包含换行，可能会直接执行。继续吗？"))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(UiText.text("Paste", "粘贴"), (dialog, which) -> send((core.modes() & 8) != 0
                        ? "\033[200~" + text + "\033[201~" : text.replace('\n', '\r'))).show();
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (!active) return super.onKeyDown(code, event);
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP -> arrow('A');
            case KeyEvent.KEYCODE_DPAD_DOWN -> arrow('B');
            case KeyEvent.KEYCODE_DPAD_RIGHT -> arrow('C');
            case KeyEvent.KEYCODE_DPAD_LEFT -> arrow('D');
            case KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> send("\r");
            case KeyEvent.KEYCODE_DEL -> send("\177");
            case KeyEvent.KEYCODE_FORWARD_DEL -> send("\033[3~");
            case KeyEvent.KEYCODE_ESCAPE -> send("\033");
            case KeyEvent.KEYCODE_TAB -> send(event.isShiftPressed() ? "\033[Z" : "\t");
            case KeyEvent.KEYCODE_PAGE_UP -> send("\033[5~");
            case KeyEvent.KEYCODE_PAGE_DOWN -> send("\033[6~");
            default -> {
                int unicode = event.getUnicodeChar(event.getMetaState() & ~KeyEvent.META_CTRL_MASK);
                if (unicode <= 0 || !Character.isValidCodePoint(unicode)) return super.onKeyDown(code, event);
                if (event.isCtrlPressed()) setCtrl(true);
                send(new String(Character.toChars(unicode)));
            }
        }
        return true;
    }
}
