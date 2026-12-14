package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/** One SFTP channel, used serially by a single file pane. No shell interpretation. */
final class RemoteFiles implements AutoCloseable {
    record Entry(String path, String name, boolean folder, boolean link, long size, long modified) {
    }
    interface Progress { boolean update(long bytes); }
    static class Problem extends IOException {
        Problem(String message) { super(message); }
    }
    private final ChannelSftp sftp;
    RemoteFiles(ChannelSftp sftp) { this.sftp = sftp; }
    @Override public void close() { sftp.disconnect(); }

    static String child(String dir, String name) {
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    static boolean validName(String name) {
        return !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\0') < 0;
    }

    // JSch treats these characters as glob syntax in stat, ls and transfers, but not realpath.
    private static String literal(String path) {
        return path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?");
    }

    Entry resolve(String dir, String input) throws SftpException, Problem {
        if (input.isEmpty() || input.indexOf('\0') >= 0) throw new Problem(text("Enter a path", "请输入路径"));
        String path;
        if (input.equals("~") || input.startsWith("~/")) {
            path = input.equals("~") ? sftp.getHome() : child(sftp.getHome(), input.substring(2));
        } else {
            path = input.startsWith("/") ? input : child(dir, input);
        }
        SftpATTRS attrs = sftp.stat(literal(path));
        if (!attrs.isDir() && !attrs.isReg()) throw new Problem(text("Only folders and regular files are supported", "仅支持目录和普通文件"));
        if (attrs.isDir()) path = sftp.realpath(path);
        return entry(path, attrs);
    }

    private static Entry entry(String path, SftpATTRS attrs) {
        String name = path.equals("/") ? "/" : path.substring(path.lastIndexOf('/') + 1);
        return new Entry(path, name, attrs.isDir(), attrs.isLink(), attrs.getSize(),
                Integer.toUnsignedLong(attrs.getMTime()) * 1000L);
    }

    List<Entry> list(String dir) throws SftpException, Problem {
        List<Entry> rows = new ArrayList<>();
        int limit = 50000;
        sftp.ls(literal(dir), item -> {
            String name = item.getFilename();
            if (validName(name)) rows.add(entry(child(dir, name), item.getAttrs()));
            return rows.size() <= limit ? ChannelSftp.LsEntrySelector.CONTINUE
                    : ChannelSftp.LsEntrySelector.BREAK;
        });
        if (rows.size() > limit) throw new Problem(text("Over 50,000 entries. Enter a more specific path.", "目录超过 5 万项，请输入更具体的路径"));
        return rows;
    }

    byte[] preview(Entry file, int limit) throws IOException, SftpException {
        return preview(file, limit, 0L);
    }

    byte[] preview(Entry file, int limit, long offset) throws IOException, SftpException {
        try (InputStream input = sftp.get(literal(file.path()), null, offset)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[32768];
            while (out.size() < limit) {
                int n = input.read(buffer, 0, Math.min(buffer.length, limit - out.size()));
                if (n < 0) break;
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void copy(InputStream in, OutputStream out, long expected, Progress progress)
            throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        while (true) {
            if (!progress.update(total)) throw new CancellationException();
            int n = in.read(buffer);
            if (n == -1) break;
            if (expected >= 0 && n > expected - total) throw new Problem(text("File size changed. Refresh and try again.", "文件大小发生变化，请刷新后重试"));
            out.write(buffer, 0, n);
            total += n;
        }
        if (expected >= 0 && total != expected) throw new Problem(text("File size changed. Refresh and try again.", "文件大小发生变化，请刷新后重试"));
    }

    void download(Entry file, OutputStream out, Progress progress) throws IOException, SftpException {
        Entry source = resolve("/", file.path());
        if (source.folder()) throw new Problem(text("Choose one file", "请选择单个文件"));
        stream(source, out, progress);
    }

    void stream(Entry source, OutputStream out, Progress progress) throws IOException, SftpException {
        try (InputStream in = sftp.get(literal(source.path()))) {
            copy(in, out, source.size(), progress);
        }
    }

    private void requireNew(String path) throws SftpException, Problem {
        try {
            sftp.lstat(literal(path));
            throw new Problem(text("Name already in use. Choose a different name.", "已有同名文件或目录，请换个名字"));
        } catch (SftpException e) {
            if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e;
        }
    }

    void upload(String dir, String name, InputStream in, long size, Progress progress)
            throws IOException, SftpException {
        if (!validName(name)) throw new Problem(text("Enter a filename without / and avoid . and ..", "文件名不能为空、包含 / 或使用 . 和 .."));
        String dest = child(dir, name);
        requireNew(dest);
        String temp = child(dir, ".uts-" + UUID.randomUUID() + ".part");
        boolean cleanup = false;
        try {
            try (OutputStream out = sftp.put(literal(temp))) {
                cleanup = true;
                copy(in, out, size, progress);
            }
            requireNew(dest);
            // OpenSSH posix-rename replaces existing files. Publish with a non-replacing
            // link instead, including when another client wins the race after lstat.
            if ("1".equals(sftp.getExtension("posix-rename@openssh.com"))) {
                sftp.hardlink(literal(temp), literal(dest));
            } else {
                sftp.rename(literal(temp), literal(dest));
                cleanup = false;
            }
        } finally {
            if (cleanup) {
                try { sftp.rm(literal(temp)); } catch (SftpException ignored) {
                    // A lost connection may leave the unique staging file on the server.
                }
            }
        }
    }
}
