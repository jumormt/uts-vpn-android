package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Toast;
import java.util.concurrent.Executor;

final class PageControls {
    private final View root, bar;
    private final ZoomImageView image;
    private final Button prev, next, number, expand;
    private final Executor worker;
    private PdfBook book;
    private int index;
    private boolean rendering, expanded;
    private AlertDialog jump;

    PageControls(View root, Executor worker) {
        this.root = root;
        this.worker = worker;
        image = root.findViewById(R.id.image);
        bar = root.findViewById(R.id.document_bar);
        prev = root.findViewById(R.id.previous_page);
        next = root.findViewById(R.id.next_page);
        number = root.findViewById(R.id.page_number);
        expand = root.findViewById(R.id.expand);
        prev.setOnClickListener(v -> turn(index - 1));
        next.setOnClickListener(v -> turn(index + 1));
        number.setOnClickListener(v -> { if (book == null) image.reset(); else jump(); });
        expand.setOnClickListener(v -> expand(!expanded));
        image.setOnClickListener(v -> expand(!expanded));
        image.onSwipe = by -> turn(index + by);
    }

    void show(Bitmap bitmap, PdfBook document) {
        clear();
        if (bitmap == null) return;
        book = document;
        image.setImageBitmap(bitmap);
        image.setVisibility(View.VISIBLE);
        bar.setVisibility(View.VISIBLE);
        prev.setVisibility(book == null ? View.GONE : View.VISIBLE);
        next.setVisibility(book == null ? View.GONE : View.VISIBLE);
        index = 0;
        rendering = false;
        update();
    }

    void clear() {
        if (jump != null) jump.dismiss();
        if (expanded) expand(false);
        if (book != null) book.close();
        book = null;
        bar.setVisibility(View.GONE);
        image.setVisibility(View.GONE);
        image.setImageDrawable(null);
    }

    boolean collapse() {
        if (!expanded) return false;
        expand(false);
        return true;
    }

    private void expand(boolean on) {
        expanded = on;
        for (int id : new int[] {R.id.files_header, R.id.path_box, R.id.preview_header}) {
            root.findViewById(id).setVisibility(on ? View.GONE : View.VISIBLE);
        }
        expand.setText(on ? R.string.collapse : R.string.expand);
    }

    private void update() {
        prev.setEnabled(!rendering && index > 0);
        next.setEnabled(!rendering && book != null && index + 1 < book.count());
        prev.setAlpha(prev.isEnabled() ? 1 : .35f);
        next.setAlpha(next.isEnabled() ? 1 : .35f);
        number.setEnabled(!rendering);
        if (book == null) number.setText(R.string.reset_zoom);
        else if (rendering) number.setText(R.string.rendering);
        else number.setText(root.getResources().getString(R.string.page_number, index + 1, book.count()));
        number.setContentDescription(book == null ? null :
                number.getText() + " " + root.getResources().getString(R.string.jump_page));
    }

    private void turn(int target) {
        if (book == null || rendering || target < 0 || target >= book.count() || target == index) return;
        PdfBook active = book;
        rendering = true;
        update();
        worker.execute(() -> {
            Bitmap page = active.page(target);
            root.post(() -> {
                if (book != active) return;
                rendering = false;
                if (page == null) {
                    Toast.makeText(root.getContext(), text("Page unavailable. Tap More → Refresh.", "页面加载失败，请在「更多」中刷新"), Toast.LENGTH_LONG).show();
                } else {
                    image.setImageBitmap(page);
                    index = target;
                }
                update();
            });
        });
    }

    private void jump() {
        EditText input = new EditText(root.getContext());
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setGravity(android.view.Gravity.CENTER);
        input.setHint("1 – " + book.count());
        input.setSingleLine();
        jump = new AlertDialog.Builder(root.getContext()).setTitle(R.string.jump_page)
                .setView(input).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.open_path, null).create();
        jump.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        jump.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        jump.show();
        input.requestFocus();
        Runnable submit = () -> {
            if (book == null || !jump.isShowing()) return;
            int page = 0;
            try { page = Integer.parseInt(input.getText().toString()); }
            catch (NumberFormatException ignored) {}
            if (page < 1 || page > book.count()) { input.setError(text("Enter a valid page number", "请输入有效页码")); return; }
            jump.dismiss();
            turn(page - 1);
        };
        jump.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> submit.run());
        FilePane.onEnter(input, submit);
    }
}
