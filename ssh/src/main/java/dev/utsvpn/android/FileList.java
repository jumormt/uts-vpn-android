package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;
import dev.utsvpn.android.RemoteFiles.Entry;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

final class FileList extends BaseAdapter {
    private final SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd  HH:mm", Locale.ROOT);
    private final Consumer<Entry> download;
    private List<Entry> directory = new ArrayList<>();
    private final List<Entry> visible = new ArrayList<>();
    private boolean hidden;
    private int order;
    static final String[] ORDERS = {text("Name", "名称"), text("Newest", "最新修改"), text("Largest", "最大文件")};

    FileList(Consumer<Entry> download) { this.download = download; }
    void replace(List<Entry> entries) { directory = entries; sort(order); }
    void sort(int next) {
        order = next;
        Comparator<Entry> byName = Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER);
        Comparator<Entry> comparator = switch (order) {
            case 1 -> Comparator.comparingLong(Entry::modified).reversed().thenComparing(byName);
            case 2 -> Comparator.comparingLong(Entry::size).reversed().thenComparing(byName);
            default -> byName;
        };
        directory.sort(Comparator.comparing(Entry::folder).reversed().thenComparing(comparator));
    }
    boolean hiddenShown() { return hidden; }
    void toggleHidden() { hidden = !hidden; }
    void filter(String input) {
        String query = input.toLowerCase(Locale.ROOT);
        visible.clear();
        for (Entry entry : directory) {
            String name = entry.name();
            if (!hidden && name.startsWith(".") && !query.startsWith(".")) continue;
            if (query.isEmpty() || name.toLowerCase(Locale.ROOT).contains(query)) visible.add(entry);
        }
        notifyDataSetChanged();
    }

    @Override public int getCount() { return visible.size(); }
    @Override public Entry getItem(int i) { return visible.get(i); }
    @Override public long getItemId(int i) { return i; }

    @Override public View getView(int i, View row, ViewGroup parent) {
        if (row == null) row = LayoutInflater.from(parent.getContext()).inflate(R.layout.file_row, parent, false);
        Entry entry = getItem(i);
        ((ImageView) row.findViewById(R.id.file_icon)).setImageResource(
                entry.folder() ? R.drawable.folder : R.drawable.document);
        ((TextView) row.findViewById(R.id.file_name)).setText(entry.name());
        String kind = entry.link() ? text("Link", "链接") : entry.folder() ? text("Folder", "目录") : size(entry.size());
        ((TextView) row.findViewById(R.id.file_meta)).setText(parent.getResources().getString(
                R.string.file_info, kind, date.format(new Date(entry.modified()))));
        View save = row.findViewById(R.id.file_get);
        save.setVisibility(entry.folder() || entry.link() ? View.GONE : View.VISIBLE);
        save.setOnClickListener(v -> download.accept(entry));
        return row;
    }

    static String size(long n) {
        if (n < 0) return text("Unknown size", "未知大小");
        if (n < 1024) return n + " B";
        double scaled = n;
        String[] units = {"KiB", "MiB", "GiB", "TiB", "PiB", "EiB"};
        int i = -1;
        do { scaled /= 1024; i++; } while (scaled >= 1024 && i < units.length - 1);
        return String.format(Locale.ROOT, "%.1f %s", scaled, units[i]);
    }
}
