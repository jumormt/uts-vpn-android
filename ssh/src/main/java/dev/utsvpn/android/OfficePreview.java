package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

/** Read only the selected XML parts. Never extract paths or follow relationships. */
final class OfficePreview {
    record Result(String text, String note) {}
    private final ZipFile zip;
    private final StringBuilder out = new StringBuilder();
    private final List<String> strings = new ArrayList<>();
    private int remaining = 12 * 1024 * 1024;
    private static final int LIMIT = 256 * 1024;

    private OfficePreview(ZipFile zip) { this.zip = zip; }

    static Result read(File file, String name) throws Exception {
        try (ZipFile zip = new ZipFile(file)) {
            if (zip.size() > 20000) throw new IOException();
            OfficePreview doc = new OfficePreview(zip);
            if (name.endsWith(".zip")) return doc.list();
            if (name.endsWith(".docx")) {
                doc.words("word/document.xml");
                return doc.finish(text("Word text", "Word 文字"));
            }
            boolean sheets = name.endsWith(".xlsx");
            if (sheets && zip.getEntry("xl/sharedStrings.xml") != null) doc.sharedStrings();
            String prefix = sheets ? "xl/worksheets/sheet" : "ppt/slides/slide";
            TreeMap<Integer, String> parts = new TreeMap<>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                String path = entries.nextElement().getName();
                if (!path.startsWith(prefix) || !path.endsWith(".xml")) continue;
                String number = path.substring(prefix.length(), path.length() - 4);
                if (number.matches("[0-9]{1,8}")) parts.put(Integer.parseInt(number), path);
            }
            if (parts.isEmpty()) throw new IOException();
            for (var entry : parts.entrySet()) {
                if (doc.out.length() >= LIMIT) break;
                doc.out.append(sheets ? text("▸ Sheet ", "▸ 工作表 ") : text("▸ Slide ", "▸ 幻灯片 ")).append(entry.getKey()).append("\n\n");
                if (sheets) doc.sheet(entry.getValue());
                else doc.words(entry.getValue());
                doc.out.append("\n");
            }
            return doc.finish(sheets ? text("Excel cells", "Excel 单元格") : text("PowerPoint text", "PowerPoint 文字"));
        }
    }

    private Result list() {
        var entries = zip.entries();
        while (entries.hasMoreElements() && out.length() < LIMIT) {
            ZipEntry item = entries.nextElement();
            out.append(item.getName());
            if (!item.isDirectory()) out.append("    ").append(FileList.size(item.getSize()));
            out.append('\n');
        }
        return finish("ZIP · " + zip.size() + text(" items", " 项"));
    }

    private Result finish(String title) {
        if (out.length() >= LIMIT) {
            out.setLength(LIMIT);
            title += text(" · Excerpt", " · 节选");
        }
        if (out.toString().trim().isEmpty()) return new Result(text("No text to display", "没有可显示的文字"), title);
        return new Result(out.toString(), title);
    }

    private XmlPullParser xml(String path) throws Exception {
        ZipEntry item = zip.getEntry(path);
        if (item == null || item.getSize() > remaining) throw new IOException();
        ByteArrayOutputStream xml = new ByteArrayOutputStream();
        try (var in = zip.getInputStream(item)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                remaining -= n;
                if (remaining < 0) throw new IOException();
                xml.write(buf, 0, n);
            }
        }
        XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        }
        parser.setInput(new ByteArrayInputStream(xml.toByteArray()), null);
        return parser;
    }

    private boolean next(XmlPullParser parser) throws Exception {
        if (out.length() >= LIMIT) return false;
        int event = parser.nextToken();
        if (event == XmlPullParser.DOCDECL || parser.getDepth() > 100) throw new IOException();
        return event != XmlPullParser.END_DOCUMENT;
    }

    private void words(String path) throws Exception {
        XmlPullParser p = xml(path);
        while (next(p)) {
            String tag = p.getName();
            if (p.getEventType() == XmlPullParser.START_TAG) {
                if ("t".equals(tag)) out.append(p.nextText());
                else if ("tab".equals(tag)) out.append('\t');
                else if ("br".equals(tag)) out.append('\n');
            } else if (p.getEventType() == XmlPullParser.END_TAG && "p".equals(tag)) out.append('\n');
        }
    }

    private void sharedStrings() throws Exception {
        XmlPullParser p = xml("xl/sharedStrings.xml");
        StringBuilder s = new StringBuilder();
        while (next(p)) {
            if (p.getEventType() == XmlPullParser.START_TAG && "t".equals(p.getName())) {
                s.append(p.nextText());
            } else if (p.getEventType() == XmlPullParser.END_TAG && "si".equals(p.getName())) {
                if (strings.size() >= 50000) throw new IOException();
                strings.add(s.toString());
                s.setLength(0);
            }
        }
    }

    private void sheet(String path) throws Exception {
        XmlPullParser p = xml(path);
        String type = null;
        while (next(p)) {
            String tag = p.getName();
            if (p.getEventType() == XmlPullParser.START_TAG) {
                if ("c".equals(tag)) {
                    type = p.getAttributeValue(null, "t");
                    String ref = p.getAttributeValue(null, "r");
                    if (ref != null) out.append(ref).append("  ");
                } else if ("v".equals(tag) || "t".equals(tag)) {
                    String value = p.nextText();
                    if ("s".equals(type)) value = strings.get(Integer.parseInt(value));
                    if ("b".equals(type)) value = "1".equals(value) ? "TRUE" : "FALSE";
                    out.append(value);
                }
            } else if (p.getEventType() == XmlPullParser.END_TAG) {
                if ("c".equals(tag)) out.append("    ");
                if ("row".equals(tag)) out.append('\n');
            }
        }
    }
}
