package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SocketFactory;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** One loopback listener. All clients of an SSH rule share one authenticated session. */
final class Tunnel implements AutoCloseable {
    interface Dialer {
        Socket connect(String host, int port) throws IOException;
    }

    static final String LOOPBACK = "127.0.0.1";
    static final int TIMEOUT = 15000;
    final ForwardRule rule;
    private final Dialer dialer;
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final Set<Socket> outgoing = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket listener;
    private volatile Session session;
    private volatile boolean stopped;
    private volatile String state = text("Starting", "正在启动");
    volatile String pendingKey;
    volatile String fingerprint;

    Tunnel(ForwardRule rule, Dialer dialer) {
        this.rule = rule;
        this.dialer = dialer;
    }

    void failed() {
        close();
        state = text("Check your phone key and network", "无法初始化，请检查手机密钥和网络");
    }

    String status() {
        return state.equals(text("Listening", "监听中")) ? state + " · " + clients.size() + text(" connected", " 个连接") : state;
    }

    void start(SshIdentity identity, String knownKey) {
        if (stopped) return;
        try {
            if (rule.ssh() && !login(identity, knownKey)) return;
            if (stopped) return;
            listener = new ServerSocket(rule.local(), 16, InetAddress.getByName(LOOPBACK));
            listener.setSoTimeout(2000);
            state = text("Listening", "监听中");
            while (!stopped) {
                if (rule.ssh() && !session.isConnected()) {
                    state = text("SSH disconnected. Restart forwarding.", "SSH 已断开，请重新启动转发");
                    return;
                }
                Socket client;
                try {
                    client = listener.accept();
                } catch (java.net.SocketTimeoutException idle) {
                    continue;
                }
                if (clients.size() >= 16) {
                    client.close();
                    continue;
                }
                clients.add(client);
                if (stopped) break;
                workers.execute(() -> serve(client));
            }
        } catch (BindException e) {
            state = text("Local port already in use", "本机端口被占用");
        } catch (JSchException e) {
            if (pendingKey == null) {
                state = e.getMessage() != null && e.getMessage().contains("Auth fail")
                        ? text("SSH sign-in failed. Check your username and public key.", "SSH 登录失败，请检查用户名和公钥") : text("Check the VPN, host and port", "SSH 连接失败，请检查 VPN、服务器和端口");
            }
        } catch (IOException | RejectedExecutionException e) {
            state = text("Cannot start listener", "监听失败");
        } finally {
            close();
        }
    }

    private boolean login(SshIdentity identity, String knownKey) throws JSchException {
        state = text("Connecting to SSH", "正在连接 SSH");
        JSch jsch = new JSch();
        jsch.addIdentity(identity, null);
        if (knownKey != null) {
            String entry = rule.endpoint() + " " + knownKey + "\n";
            jsch.setKnownHosts(new ByteArrayInputStream(entry.getBytes(StandardCharsets.US_ASCII)));
        }
        Session ssh = jsch.getSession(rule.user(), rule.host(), rule.sshPort());
        session = ssh;
        ssh.setConfig("StrictHostKeyChecking", "yes");
        ssh.setConfig("PreferredAuthentications", "publickey");
        ssh.setConfig("PubkeyAcceptedAlgorithms", "rsa-sha2-512,rsa-sha2-256");
        ssh.setConfig("server_host_key", "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256");
        ssh.setConfig("kex", "ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521,diffie-hellman-group14-sha256");
        ssh.setServerAliveInterval(30000);
        ssh.setSocketFactory(new SocketFactory() {
            @Override public Socket createSocket(String host, int port) throws IOException {
                return dial(host, port);
            }
            @Override public InputStream getInputStream(Socket s) throws IOException { return s.getInputStream(); }
            @Override public OutputStream getOutputStream(Socket s) throws IOException { return s.getOutputStream(); }
        });
        try {
            ssh.connect(TIMEOUT);
            return true;
        } catch (JSchException failure) {
            HostKey key = ssh.getHostKey();
            if (key != null) {
                String presented = key.getType() + " " + key.getKey();
                if (knownKey == null) {
                    fingerprint = fingerprint(key.getKey());
                    pendingKey = presented;
                    state = text("Verify the host fingerprint before connecting", "首次连接，请核对主机指纹");
                    return false;
                }
                if (!knownKey.equals(presented)) {
                    state = text("Host key changed. Connection blocked.", "主机密钥变更，已阻止连接");
                    return false;
                }
            }
            throw failure;
        }
    }

    static String fingerprint(String base64) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(base64));
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private Socket dial(String host, int port) throws IOException {
        if (stopped) throw new IOException("Stopped");
        Socket socket = dialer.connect(host, port);
        outgoing.add(socket);
        if (stopped) {
            socket.close();
            throw new IOException("Stopped");
        }
        return socket;
    }

    private void serve(Socket client) {
        ChannelDirectTCPIP channel = null;
        Socket remote = null;
        try {
            InputStream fromServer;
            OutputStream toServer;
            if (rule.ssh()) {
                channel = (ChannelDirectTCPIP) session.openChannel("direct-tcpip");
                channel.setHost(LOOPBACK);
                channel.setPort(rule.remote());
                channel.setOrgIPAddress(LOOPBACK);
                channel.setOrgPort(client.getPort());
                fromServer = channel.getInputStream();
                toServer = channel.getOutputStream();
                channel.connect(TIMEOUT);
            } else {
                remote = dial(rule.host(), rule.remote());
                fromServer = remote.getInputStream();
                toServer = remote.getOutputStream();
            }
            state = text("Listening", "监听中");
            Socket upstream = remote;
            workers.execute(() -> {
                try {
                    copy(client.getInputStream(), toServer);
                    if (upstream != null) upstream.shutdownOutput();
                    else toServer.close(); // Send SSH EOF, still allow a response.
                } catch (IOException e) {
                    quietClose(client);
                    if (upstream != null) quietClose(upstream);
                    else quietClose(toServer);
                }
            });
            copy(fromServer, client.getOutputStream());
        } catch (IOException | JSchException | RejectedExecutionException e) {
            if (!stopped && !client.isClosed()) state = text("Listening, remote unavailable", "监听中，远端连接失败");
        } finally {
            if (channel != null) channel.disconnect();
            if (remote != null) {
                quietClose(remote);
                outgoing.remove(remote);
            }
            quietClose(client);
            clients.remove(client);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] bytes = new byte[16384];
        int count;
        while ((count = in.read(bytes)) != -1) {
            out.write(bytes, 0, count);
            out.flush();
        }
    }

    private static void quietClose(Closeable resource) {
        try { resource.close(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        stopped = true;
        if (listener != null) quietClose(listener);
        for (Socket client : clients) quietClose(client);
        for (Socket s : outgoing) quietClose(s);
        workers.shutdownNow();
        if (session != null) session.disconnect();
    }
}
