package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.forward.AcceptAllForwardingFilter;
import org.junit.Test;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class TunnelTest {
    private static final String HOST = "127.0.0.1";

    @Test public void validation() {
        assertTrue(ForwardRule.defaults().isEmpty());
        var rules = List.of(new ForwardRule("demo", HOST, 8080, 8080, true, "", 22, false));
        assertThrows(IllegalArgumentException.class, () -> rules.get(0).validateSlot(rules, 1));
        assertThrows(IllegalArgumentException.class, () ->
                new ForwardRule("x", HOST, 8080, 1, true, "", 22, true));
        assertThrows(IllegalArgumentException.class, () ->
                new ForwardRule("x", HOST, 80, 1, false, "", 22, true));
        assertThrows(IllegalArgumentException.class, () ->
                new ForwardRule("x", HOST, 8080, 65536, false, "", 22, true));
    }

    private static ServerSocket listen() throws IOException {
        return new ServerSocket(0, 8, InetAddress.getByName(HOST));
    }

    private static int freePort() throws IOException {
        try (ServerSocket server = listen()) { return server.getLocalPort(); }
    }

    private static void await(Tunnel tunnel, String expected) throws Exception {
        for (int i = 0; i < 250 && !tunnel.status().startsWith(expected); i++) Thread.sleep(20);
        assertTrue(tunnel.status(), tunnel.status().startsWith(expected));
    }

    private static void roundTrip(Tunnel tunnel, ServerSocket target) throws Exception {
        target.setSoTimeout(4000);
        try (Socket local = new Socket(HOST, tunnel.rule.local()); Socket server = target.accept()) {
            local.setSoTimeout(4000);
            server.setSoTimeout(4000);
            local.getOutputStream().write(44);
            assertEquals(44, server.getInputStream().read());
            server.getOutputStream().write(55);
            assertEquals(55, local.getInputStream().read());
            await(tunnel, text("Listening · 1", "监听中 · 1"));
        }
        await(tunnel, text("Listening · 0", "监听中 · 0"));
    }

    @Test(timeout=15000) public void directAndBindConflict() throws Exception {
        try (ServerSocket target = listen()) {
            var rule = new ForwardRule("x", HOST, freePort(), target.getLocalPort(), false, "", 22, true);
            try (Tunnel tunnel = new Tunnel(rule, Socket::new)) {
                new Thread(() -> tunnel.start(null, null)).start();
                await(tunnel, text("Listening", "监听中"));
                roundTrip(tunnel, target);
                Tunnel duplicate = new Tunnel(rule, Socket::new);
                duplicate.start(null, null);
                assertEquals(text("Local port already in use", "本机端口被占用"), duplicate.status());
            }
            assertThrows(IOException.class, () -> new Socket(HOST, rule.local()));
        }
    }

    @Test(timeout=25000) public void sshTrustAndForward() throws Exception {
        var gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair host = gen.generateKeyPair();
        KeyPair client = gen.generateKeyPair();
        var id = new SshIdentity(client.getPrivate(), (RSAPublicKey) client.getPublic());
        var auth = new AtomicInteger();
        try (ServerSocket target = listen(); SshServer server = SshServer.setUpDefaultServer()) {
            server.setHost(HOST);
            server.setPort(0);
            server.setKeyPairProvider(session -> List.of(host));
            server.setPublickeyAuthenticator((user, key, session) -> {
                auth.incrementAndGet();
                return user.equals("test") && key.equals(client.getPublic());
            });
            server.setForwardingFilter(AcceptAllForwardingFilter.INSTANCE);
            server.start();
            var rule = new ForwardRule("test", HOST, freePort(), target.getLocalPort(), true, "test", server.getPort(), true);
            Tunnel first = new Tunnel(rule, Socket::new);
            first.start(id, null);
            assertNotNull(first.status(), first.pendingKey);
            assertTrue(first.fingerprint.startsWith("SHA256:"));
            assertEquals(0, auth.get());
            Tunnel wrong = new Tunnel(rule, Socket::new);
            wrong.start(id, id.publicLine().replace(" uts-android", ""));
            assertTrue(wrong.status(), wrong.status().contains(text("changed", "变更")));
            assertEquals(0, auth.get());
            try (Tunnel tunnel = new Tunnel(rule, Socket::new)) {
                new Thread(() -> tunnel.start(id, first.pendingKey)).start();
                await(tunnel, text("Listening", "监听中"));
                roundTrip(tunnel, target);
                int count = auth.get();
                assertTrue(count > 0);
                roundTrip(tunnel, target);
                assertEquals(count, auth.get());
            }
        }
    }
}
