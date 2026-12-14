package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SocketFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

final class SshConnection implements AutoCloseable {
    interface Dialer { Socket connect(String host, int port) throws IOException; }
    interface Listener {
        void connected();
        void output(byte[] bytes) throws InterruptedException;
        void ended(String reason);
    }

    private final Server server;
    private final Dialer dialer;
    private final Listener listener;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private volatile Socket socket;
    private volatile ChannelShell shell;
    private volatile Session session;
    private volatile OutputStream stdin;

    SshConnection(Server server, Dialer dialer, Listener listener) {
        this.server = server;
        this.dialer = dialer;
        this.listener = listener;
    }

    private Session session(JSch client) throws JSchException {
        Session ssh = client.getSession(server.user(), server.host(), server.port());
        ssh.setConfig("StrictHostKeyChecking", "yes");
        String rsa = "rsa-sha2-512,rsa-sha2-256";
        String algorithms = server.hostKey().isEmpty()
                ? "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521," + rsa
                : server.hostKey().startsWith("ssh-rsa ") ? rsa : server.hostKey().split(" ")[0];
        ssh.setConfig("server_host_key", algorithms);
        ssh.setConfig("kex", "ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521,diffie-hellman-group14-sha256");
        ssh.setConfig("MaxAuthTries", "1");
        ssh.setSocketFactory(new SocketFactory() {
            @Override public Socket createSocket(String host, int port) throws IOException {
                if (closed) throw new IOException();
                Socket s = dialer.connect(host, port);
                socket = s;
                if (closed) {
                    s.close();
                    throw new IOException();
                }
                return s;
            }
            @Override public InputStream getInputStream(Socket s) throws IOException { return s.getInputStream(); }
            @Override public OutputStream getOutputStream(Socket s) throws IOException { return s.getOutputStream(); }
        });
        return ssh;
    }

    // The empty known-hosts store rejects the first key before user authentication.
    // Only a user-confirmed key can later reach run().
    static Server identify(Server candidate, Dialer dialer) throws JSchException {
        try (SshConnection connection = new SshConnection(candidate, dialer, null)) {
            Session ssh = connection.session(new JSch());
            ssh.setConfig("PreferredAuthentications", "none");
            try {
                ssh.connect(15000);
                throw new IllegalStateException("Expected an untrusted host");
            } catch (JSchException rejected) {
                var key = ssh.getHostKey();
                if (key == null) throw rejected;
                return new Server(candidate.name(), candidate.host(), candidate.port(), candidate.user(),
                        key.getType() + " " + key.getKey());
            } finally {
                ssh.disconnect();
            }
        }
    }

    // One foreground user action, one authentication method, no retries.
    void run(byte[] password, SshIdentity identity, int columns, int rows) {
        Session ssh = null;
        String reason = text("Server closed the session", "服务器已结束会话");
        try {
            if (closed) return;
            JSch client = new JSch();
            client.setKnownHosts(new ByteArrayInputStream(server.knownHosts()));
            ssh = session(client);
            if (identity != null) {
                client.addIdentity(identity, null);
                ssh.setConfig("PreferredAuthentications", "publickey");
                ssh.setConfig("PubkeyAcceptedAlgorithms", "rsa-sha2-512,rsa-sha2-256");
            } else {
                ssh.setConfig("PreferredAuthentications", "password");
                ssh.setPassword(password);
                Arrays.fill(password, (byte) 0);
            }
            ssh.setServerAliveInterval(30000);
            ssh.connect(15000);
            if (closed) return;
            shell = (ChannelShell) ssh.openChannel("shell");
            shell.setPtyType("xterm-256color", columns, rows, 0, 0);
            InputStream stdout = shell.getInputStream();
            OutputStream input = shell.getOutputStream();
            shell.connect(10000);
            stdin = input;
            session = ssh;
            listener.connected();
            byte[] buf = new byte[16384];
            int n;
            while (!closed && (n = stdout.read(buf)) != -1) {
                listener.output(Arrays.copyOf(buf, n));
            }
        } catch (JSchException e) {
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("HostKey") || msg.contains("host key")) {
                reason = text("Host key mismatch. Check the fingerprint with the administrator.", "服务器身份与记录不符，已停止登录。请联系管理员核对主机密钥。");
            } else if (msg.contains("Auth fail") || msg.contains("Auth cancel")) {
                reason = identity == null ? text("Password rejected. Check your SSH password or use a registered public key.", "密码登录未通过。请检查 SSH 密码，或使用已登记的手机公钥。")
                        : text("Key rejected. Check that the UTS SSH public key is registered.", "公钥登录未通过。请确认服务器已授权 UTS SSH 的独立公钥。");
            } else if (shell != null) {
                reason = text("The server denied an interactive shell.", "服务器未允许打开交互式终端。");
            } else {
                reason = text("SSH connection failed. Check your VPN and server.", "无法建立 SSH 连接，请检查校园 VPN 和服务器状态。");
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            reason = text("Connection lost. Check the VPN and try again.", "连接中断，请检查校园 VPN 后重试。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (password != null) Arrays.fill(password, (byte) 0);
            boolean report = !closed;
            close();
            if (ssh != null) ssh.disconnect();
            if (report) listener.ended(reason);
        }
    }

    ChannelSftp openFiles() throws JSchException {
        Session current = session;
        if (closed || current == null) throw new JSchException("Disconnected");
        ChannelSftp channel = (ChannelSftp) current.openChannel("sftp");
        try {
            channel.connect(12000);
            return channel;
        } catch (JSchException | RuntimeException e) {
            channel.disconnect();
            throw e;
        }
    }

    void send(byte[] bytes) {
        if (stdin == null || closed) return;
        submit(() -> {
            try {
                stdin.write(bytes);
                stdin.flush();
            } catch (IOException e) {
                closeSocket();
            }
        });
    }

    void resize(int columns, int rows) {
        if (stdin != null && !closed) submit(() -> shell.setPtySize(columns, rows, 0, 0));
    }

    private void submit(Runnable task) {
        try { writer.execute(task); }
        catch (RejectedExecutionException ignored) { /* user just disconnected */ }
    }

    private void closeSocket() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        closed = true;
        session = null;
        writer.shutdownNow();
        closeSocket();
    }
}
