package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.Spannable;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.EditText;
import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class FilePreview {
    static final int TEXT_LIMIT = 256 * 1024;
    private static final int IMAGE_LIMIT = 12 * 1024 * 1024;
    record Data(String text, Bitmap image, String note, PdfBook book, boolean rawText) {
        Data(String text, Bitmap image, String note) { this(text, image, note, null, false); }
    }
    private final Context context;
    private final AtomicReference<PdfBook> pending = new AtomicReference<>();
    private final PageControls pages;
    private final TextView content;
    private final ScrollView reader;
    private final EditText find;
    private final View panel;
    private final BackgroundColorSpan highlight = new BackgroundColorSpan(0xffbdf685);
    private final ForegroundColorSpan ink = new ForegroundColorSpan(0xff142315);
    private String original = "";
    private int match = -1;

    FilePreview(View root, Executor worker) {
        context = root.getContext().getApplicationContext();
        pages = new PageControls(root, worker);
        panel = root.findViewById(R.id.preview);
        content = root.findViewById(R.id.content);
        reader = root.findViewById(R.id.reader);
        find = root.findViewById(R.id.find);
        root.findViewById(R.id.next_match).setOnClickListener(v -> search(true));
        root.findViewById(R.id.previous_match).setOnClickListener(v -> search(false));
        FilePane.onEnter(find, () -> search(true));
    }

    static boolean document(RemoteFiles.Entry file) {
        return file.name().toLowerCase(Locale.ROOT).matches(".*\\.(pdf|docx|xlsx|pptx|zip)$");
    }

    Data document(RemoteFiles files, RemoteFiles.Entry file, RemoteFiles.Progress progress) throws Exception {
        String name = file.name().toLowerCase(Locale.ROOT);
        boolean pdf = name.endsWith(".pdf");
        int maxMiB = pdf ? 80 : 32;
        if (file.size() < 0 || file.size() > maxMiB * 1024L * 1024L) {
            return unavailable(text("Preview limit: ", "预览上限 ") + maxMiB + " MiB");
        }
        File temp = File.createTempFile("uts-read-", ".tmp", context.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                files.stream(file, out, progress);
            }
            if (!progress.update(file.size())) throw new java.util.concurrent.CancellationException();
            if (pdf) {
                PdfBook book = new PdfBook(context);
                try {
                    Bitmap first = book.open(temp);
                    pending.set(book);
                    return new Data(null, first, "PDF", book, false);
                } catch (Exception error) {
                    book.close();
                    return unavailable(error instanceof SecurityException ? text("Password-protected PDF", "PDF 需要密码") : text("Cannot open PDF", "PDF 无法打开"));
                }
            }
            try {
                OfficePreview.Result result = OfficePreview.read(temp, name);
                return new Data(result.text(), null, result.note());
            } catch (Exception error) {
                return unavailable(text("Document encrypted, damaged or too large", "文档损坏、加密或超出解析上限"));
            }
        } finally {
            if (!temp.delete()) temp.deleteOnExit();
        }
    }

    void discardPending() {
        PdfBook book = pending.getAndSet(null);
        if (book != null) book.close();
    }

    boolean collapse() { return pages.collapse(); }

    // No WebView, scripts or external resources are used for previews.
    static Data read(RemoteFiles files, RemoteFiles.Entry file, boolean tail) throws Exception {
        String lower = file.name().toLowerCase(Locale.ROOT);
        if (lower.matches(".*\\.(png|jpe?g|gif|webp|bmp|heic|heif|avif)$")) {
            if (file.size() > IMAGE_LIMIT) return unavailable(text("Image exceeds 12 MiB", "图片超过 12 MiB"));
            byte[] bytes = files.preview(file, IMAGE_LIMIT);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            opts.inSampleSize = 1;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (opts.outWidth < 1 || opts.outHeight < 1) return unavailable(text("Unsupported image", "无法解码图片"));
            String dimensions = opts.outWidth + " × " + opts.outHeight;
            while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2048) {
                opts.inSampleSize *= 2;
            }
            opts.inJustDecodeBounds = false;
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            return bitmap == null ? unavailable(text("Unsupported image", "无法解码图片")) : new Data(null, bitmap, dimensions);
        }
        long offset = tail ? Math.max(0L, file.size() - TEXT_LIMIT) : 0L;
        return decode(files.preview(file, TEXT_LIMIT + 1, offset), offset > 0);
    }

    static Data decode(byte[] bytes, boolean tail) {
        boolean truncated = bytes.length > TEXT_LIMIT;
        int length = Math.min(TEXT_LIMIT, bytes.length);
        int start = 0;
        // A range starting near EOF can split the first UTF-8 code point.
        while (tail && start < Math.min(3, length) && (bytes[start] & 0xc0) == 0x80) start++;
        for (int i = 0; i < length; i++) if (bytes[i] == 0) return unavailable(text("Binary file", "二进制文件"));
        CharBuffer text = CharBuffer.allocate(length);
        var result = StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(bytes, start, length - start), text, !truncated);
        if (result.isError()) return unavailable(text("Invalid UTF-8", "无法按 UTF-8 读取"));
        text.flip();
        return new Data(text.toString(), null, tail ? text("Last 256 KiB", "末尾 256 KiB") : truncated ? text("First 256 KiB", "开头 256 KiB") : "UTF-8", null, true);
    }

    private static Data unavailable(String reason) {
        return new Data(null, null, reason);
    }

    void show(Data data, RemoteFiles.Entry file, boolean tail) {
        panel.setVisibility(View.VISIBLE);
        ((TextView) panel.findViewById(R.id.preview_info)).setText(
                panel.getResources().getString(R.string.file_info, FileList.size(file.size()), data.note()));
        TextView edge = panel.findViewById(R.id.tail);
        edge.setText(tail ? R.string.to_head : R.string.to_tail);
        edge.setVisibility(data.rawText() && file.size() > TEXT_LIMIT ? View.VISIBLE : View.GONE);
        pending.compareAndSet(data.book(), null);
        pages.show(data.image(), data.book());
        reader.setVisibility(data.image() == null ? View.VISIBLE : View.GONE);
        panel.findViewById(R.id.find_bar).setVisibility(data.text() != null ? View.VISIBLE : View.GONE);
        match = -1;
        find.setText("");
        original = data.text() == null ? "" : data.text();
        content.setText(data.text() == null ? text("Tap Save to download the file, then open it with another app.", "点右上角「下载」，保存后用手机上的应用打开。")
                : original.isEmpty() ? text("Empty file", "空文件") : original, TextView.BufferType.SPANNABLE);
        reader.scrollTo(0, 0);
        if (tail) reader.post(() -> reader.fullScroll(View.FOCUS_DOWN));
    }

    private void search(boolean forward) {
        String query = find.getText().toString();
        if (query.isEmpty()) { find.requestFocus(); return; }
        Spannable text = (Spannable) content.getText();
        text.removeSpan(highlight);
        text.removeSpan(ink);
        if (forward) {
            match = original.indexOf(query, match + 1);
            if (match < 0) match = original.indexOf(query);
        } else {
            match = original.lastIndexOf(query, match - 1);
            if (match < 0) match = original.lastIndexOf(query);
        }
        if (match < 0) {
            Toast.makeText(panel.getContext(), text("No match in preview", "预览范围内未找到"), Toast.LENGTH_SHORT).show();
            return;
        }
        int end = match + query.length();
        text.setSpan(highlight, match, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(ink, match, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        var layout = content.getLayout();
        if (layout != null) reader.scrollTo(0, Math.max(0,
                layout.getLineTop(layout.getLineForOffset(match)) - reader.getHeight() / 3));
    }

    void clear() {
        original = "";
        content.setText("");
        pages.clear();
        panel.setVisibility(View.GONE);
    }
}
