package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.SftpException;
import dev.utsvpn.android.RemoteFiles.Entry;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static dev.utsvpn.android.FileList.size;

/** Bound to one terminal for the lifetime of its SSH session. */
final class FilePane implements AutoCloseable {
    private interface Job { Runnable run(RemoteFiles files) throws Exception; }
    private record Location(String directory, String filter, int first, int offset) {}
    private record Source(Uri uri, String name, long bytes) {}

    final View root;
    private final SshActivity activity;
    private final TerminalPane terminal;
    private final Runnable exit;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Location> history = new ArrayDeque<>();
    private final FileList rows = new FileList(this::download);
    private final ListView list;
    private final EditText path, filter;
    private final Button transfer;
    private final ProgressBar progress;
    private final FilePreview preview;
    private String directory = "~";
    private Entry file;
    private RemoteFiles channel; // worker thread only
    private boolean busy, atTail;
    private volatile boolean closed, cancelled;
    private AlertDialog dialog;

    FilePane(SshActivity activity, View root, TerminalPane terminal, Runnable exit) {
        this.activity = activity;
        this.root = root;
        this.terminal = terminal;
        this.exit = exit;
        preview = new FilePreview(root, worker);
        path = root.findViewById(R.id.path);
        filter = root.findViewById(R.id.filter);
        transfer = root.findViewById(R.id.transfer);
        progress = root.findViewById(R.id.progress);
        list = root.findViewById(R.id.entries);
        list.setEmptyView(root.findViewById(R.id.empty));
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, v, i, id) -> open(rows.getItem(i).path()));
        list.setOnItemLongClickListener((parent, v, i, id) -> {
            copy(rows.getItem(i).path());
            return true;
        });
        ((TextView) root.findViewById(R.id.files_server)).setText(activity.getString(R.string.file_title, terminal.server.name()));
        click(R.id.to_terminal, exit);
        click(R.id.to_list, () -> { if (!busy) showDirectory(); });
        click(R.id.tail, () -> { if (file != null) open(file.path(), null, !atTail); });
        click(R.id.up, () -> open(".."));
        click(R.id.open_path, () -> open(path.getText().toString()));
        click(R.id.transfer, () -> {
            if (!busy) {
                if (file == null) chooseUpload();
                else download(file);
            }
        });
        click(R.id.cancel_transfer, () -> {
            cancelled = true;
            status(text("Cancelling…", "正在取消…"));
        });
        root.findViewById(R.id.more).setOnClickListener(this::menu);
        root.findViewById(R.id.sort).setOnClickListener(this::sorting);
        onEnter(path, () -> open(path.getText().toString()));
        onEnter(filter, this::hideKeyboard);
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable editable) { filterRows(); }
        });
        open("~");
    }

    static void onEnter(EditText input, Runnable action) {
        input.setOnEditorActionListener((v, id, event) -> {
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) action.run();
            return true;
        });
    }

    private void click(int id, Runnable action) {
        root.findViewById(id).setOnClickListener(v -> action.run());
    }

    private void hideKeyboard() {
        if (!root.isShown()) return;
        root.requestFocus();
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
    }

    private void copy(String value) {
        activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(text("Path", "路径"), value));
        if (android.os.Build.VERSION.SDK_INT < 33) toast(text("Path copied", "已复制路径"));
    }

    private void sorting(View button) {
        PopupMenu menu = new PopupMenu(activity, button);
        for (String order : FileList.ORDERS) menu.getMenu().add(order);
        menu.setOnMenuItemClickListener(item -> {
            int index = java.util.Arrays.asList(FileList.ORDERS).indexOf(item.getTitle().toString());
            rows.sort(index);
            ((TextView) button).setText(item.getTitle());
            filterRows();
            return true;
        });
        menu.show();
    }

    private void menu(View button) {
        PopupMenu menu = new PopupMenu(activity, button);
        menu.getMenu().add(0, 1, 0, text("Refresh", "刷新"));
        menu.getMenu().add(0, 2, 1, text("Home  ~", "主目录  ~"));
        menu.getMenu().add(0, 3, 2, R.string.copy_path);
        if (file == null) {
            menu.getMenu().add(0, 4, 3, rows.hiddenShown() ? text("Hide dotfiles", "隐藏点文件") : text("Show hidden files", "显示隐藏文件"));
        } else {
            menu.getMenu().add(0, 5, 3, text("Open containing folder", "打开所在目录"));
        }
        menu.setOnMenuItemClickListener(item -> {
            String current = file == null ? directory : file.path();
            switch (item.getItemId()) {
                case 1 -> open(current, null, file != null && atTail);
                case 2 -> open("~");
                case 3 -> copy(current);
                case 4 -> { rows.toggleHidden(); filterRows(); }
                case 5 -> open(current.substring(0, current.lastIndexOf('/') + 1));
            }
            return true;
        });
        menu.show();
    }

    private void filterRows() {
        rows.filter(filter.getText().toString());
        ((TextView) root.findViewById(R.id.count)).setText(activity.getString(R.string.file_count, rows.getCount()));
        ((TextView) root.findViewById(R.id.empty)).setText(filter.length() > 0
                ? text("No matches", "没有匹配的文件") : rows.hiddenShown() ? text("Empty folder", "目录为空") : text("No visible files. Check More to show hidden files.", "没有可见文件，可在「更多」显示隐藏文件"));
        list.setSelection(0);
    }

    private void breadcrumb(LinearLayout bar, String label, String absolute) {
        Button b = new Button(activity);
        b.setText(label);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setOnClickListener(v -> open(absolute));
        bar.addView(b);
    }

    private void trail() {
        LinearLayout bar = root.findViewById(R.id.crumbs);
        bar.removeAllViews();
        breadcrumb(bar, "/", "/");
        String prefix = "";
        for (String part : directory.split("/")) {
            if (part.isEmpty()) continue;
            prefix += "/" + part;
            breadcrumb(bar, part + "  ›", prefix);
        }
        HorizontalScrollView scroll = root.findViewById(R.id.trail);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_RIGHT));
        root.findViewById(R.id.up).setEnabled(!"/".equals(directory));
    }

    void back() {
        if (preview.collapse()) return;
        if (busy) { exit.run(); return; }
        if (file != null) showDirectory();
        else if (filter.length() != 0) filter.setText("");
        else if (!history.isEmpty()) open(history.peek().directory(), history.peek(), false);
        else exit.run();
    }

    private void showDirectory() {
        hideKeyboard();
        file = null;
        path.setText(directory);
        path.setSelection(path.length());
        preview.clear();
        transfer.setText(R.string.upload);
        root.findViewById(R.id.directory).setVisibility(View.VISIBLE);
    }

    private Location location() {
        View first = list.getChildAt(0);
        return new Location(directory, filter.getText().toString(), list.getFirstVisiblePosition(),
                first == null ? 0 : first.getTop());
    }

    private void open(String input) { open(input, null, false); }

    private void open(String input, Location restore, boolean tail) {
        if (busy || closed) return;
        hideKeyboard();
        Location old = location();
        run(null, files -> {
            Entry next = files.resolve(old.directory(), input);
            if (next.folder()) {
                List<Entry> entries = files.list(next.path());
                return () -> {
                    boolean same = old.directory().equals(next.path());
                    if (restore != null) history.pop();
                    else if (!same && old.directory().startsWith("/")) {
                        if (history.size() == 64) history.removeLast();
                        history.push(old);
                    }
                    directory = next.path();
                    rows.replace(entries);
                    showDirectory();
                    trail();
                    Location position = restore != null ? restore : same ? old : null;
                    filter.setText(position == null ? "" : position.filter());
                    if (position != null) list.setSelectionFromTop(position.first(), position.offset());
                };
            }
            FilePreview.Data data;
            if (FilePreview.document(next)) {
                ui.post(() -> {
                    if (closed) return;
                    root.findViewById(R.id.transfer_bar).setVisibility(View.VISIBLE);
                    status(text("Reading document…", "正在读取文档…"));
                });
                data = preview.document(files, next, monitor(text("Preview", "预览"), next.size()));
                if (cancelled || closed) {
                    preview.discardPending();
                    throw new CancellationException();
                }
            } else data = FilePreview.read(files, next, tail);
            return () -> {
                file = next;
                path.setText(next.path());
                path.setSelection(path.length());
                transfer.setText(R.string.download);
                root.findViewById(R.id.directory).setVisibility(View.GONE);
                atTail = tail;
                preview.show(data, next, tail);
            };
        });
    }

    private void download(Entry source) {
        if (busy || closed) return;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, source.name());
        activity.chooseDocument(intent, uri -> run(text("Download", "下载"), files -> {
            try (var out = activity.getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException();
                files.download(source, out, monitor(text("Download", "下载"), source.size()));
            }
            return () -> toast(text("Saved  ·  ", "已保存到手机  ·  ") + source.name());
        }));
    }

    private void chooseUpload() {
        if (!directory.startsWith("/")) { toast(text("Open a destination folder first", "请先打开目标目录")); return; }
        String target = directory;
        activity.chooseDocument(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), uri ->
                run(null, files -> {
                    String name = "";
                    long length = -1;
                    String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
                    try (var cursor = activity.getContentResolver().query(uri, columns, null, null, null)) {
                        if (cursor != null && cursor.moveToFirst()) {
                            int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                            int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                            if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex);
                            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) length = cursor.getLong(sizeIndex);
                        }
                    }
                    Source source = new Source(uri, name, length);
                    return () -> confirmUpload(target, source);
                }));
    }

    private void confirmUpload(String target, Source source) {
        EditText field = new EditText(activity);
        field.setSingleLine();
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setHint(text("Save as", "保存为"));
        field.setText(source.name());
        int padding = Math.round(22 * activity.getResources().getDisplayMetrics().density);
        LinearLayout wrapper = new LinearLayout(activity);
        wrapper.setPadding(padding, 0, padding, 0);
        wrapper.addView(field, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dialog = new AlertDialog.Builder(activity).setTitle(text("Upload to ", "上传到 ") + terminal.server.name())
                .setMessage(target + "\n" + size(source.bytes()) + text("  ·  Existing files are kept", "  ·  同名文件不会被覆盖"))
                .setView(wrapper).setPositiveButton(R.string.upload, null)
                .setNegativeButton(android.R.string.cancel, null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = field.getText().toString();
            if (!RemoteFiles.validName(name) || name.trim().isEmpty() || name.matches(".*[\\p{Cntrl}].*")) {
                field.setError(text("Enter a valid filename without / or control characters", "请输入有效文件名，不可包含 / 或控制字符"));
                return;
            }
            dialog.dismiss();
            run(text("Upload", "上传"), files -> {
                try (var input = activity.getContentResolver().openInputStream(source.uri())) {
                    if (input == null) throw new IOException();
                    files.upload(target, name, input, source.bytes(), monitor(text("Upload", "上传"), source.bytes()));
                }
                return () -> {
                    toast(text("Uploaded  ·  ", "上传完成  ·  ") + name);
                    filter.setText("");
                    if (name.startsWith(".") && !rows.hiddenShown()) rows.toggleHidden();
                    open(target);
                };
            });
        });
    }

    private void status(String text) {
        ((TextView) root.findViewById(R.id.transfer_status)).setText(text);
    }

    private RemoteFiles.Progress monitor(String label, long total) {
        return new RemoteFiles.Progress() {
            long next;
            @Override public boolean update(long bytes) {
                if (closed || cancelled) return false;
                long now = SystemClock.elapsedRealtime();
                if (now >= next || bytes == total) {
                    next = now + 120;
                    ui.post(() -> {
                        if (cancelled || closed) return;
                        if (total > 0) {
                            progress.setIndeterminate(false);
                            progress.setProgress((int) (1000.0 * bytes / total));
                        }
                        status(label + "  " + size(bytes) + (total >= 0 ? " / " + size(total) : ""));
                    });
                }
                return true;
            }
        };
    }

    private void run(String transferLabel, Job job) {
        if (busy || closed) return;
        busy = true;
        cancelled = false;
        transfer.setEnabled(false);
        progress.setIndeterminate(true);
        progress.setVisibility(View.VISIBLE);
        if (transferLabel != null) {
            root.findViewById(R.id.transfer_bar).setVisibility(View.VISIBLE);
            status(transferLabel + text("…", "中…"));
        }
        worker.execute(() -> {
            Runnable result;
            try {
                if (channel == null) channel = new RemoteFiles(terminal.connection.openFiles());
                result = job.run(channel);
            } catch (Exception e) {
                if (channel != null) channel.close();
                channel = null;
                String message = describe(e) + (text("Download", "下载").equals(transferLabel) ? text(". A partial file may remain on the phone.", "。手机上可能留有不完整文件") : "");
                result = () -> {
                    toast(message);
                    if (directory.equals("~")) ((TextView) root.findViewById(R.id.empty)).setText(message);
                    if (transferLabel == null && file == null) path.requestFocus();
                };
            }
            Runnable done = result;
            ui.post(() -> {
                if (closed) return;
                busy = false;
                progress.setVisibility(View.INVISIBLE);
                root.findViewById(R.id.transfer_bar).setVisibility(View.GONE);
                transfer.setEnabled(true);
                done.run();
            });
        });
    }

    private String describe(Exception e) {
        if (e instanceof CancellationException) return text("Transfer cancelled", "传输已取消");
        if (e instanceof RemoteFiles.Problem) return e.getMessage();
        if (e instanceof JSchException) return text("Unable to open SFTP. Check that the server allows file transfers.", "无法打开 SFTP，请确认服务器允许文件传输");
        if (e instanceof SftpException error) {
            return switch (error.id) {
                case 2 -> text("Path not found. Check your spelling.", "找不到该路径，请检查拼写");
                case 3 -> text("Access denied. Check file permissions.", "服务器拒绝访问，请检查文件权限");
                case 8 -> text("Operation unsupported by the server", "服务器不支持此文件操作");
                default -> text("File operation failed. Refresh and try again.", "服务器文件操作失败，请刷新后重试");
            };
        }
        if (e instanceof SecurityException) return text("Select the file on your phone again", "无法访问手机文件，请重新选择");
        return text("Check connectivity, file permissions and available space", "读写失败，请检查网络、文件权限和可用空间");
    }

    private void toast(String message) {
        Toast.makeText(activity, terminal.server.name() + "  ·  " + message, Toast.LENGTH_LONG).show();
    }

    @Override public void close() {
        closed = true;
        if (dialog != null) dialog.dismiss();
        ui.removeCallbacksAndMessages(null);
        preview.clear();
        worker.execute(() -> {
            preview.discardPending();
            if (channel != null) channel.close();
        });
        worker.shutdown();
    }
}
