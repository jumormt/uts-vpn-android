package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import static org.junit.Assert.*;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.command.AbstractCommandSupport;
import org.junit.Test;

public class SshConnectionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test(timeout=30000) public void filesAlongsideShell() throws Exception {
        roundTrip(true, false, temp.newFolder().toPath());
    }

    private void checkFiles(SshConnection connection, Path root) throws Exception {
        byte[] data = new byte[513123];
        new java.util.Random(42).nextBytes(data);
        String dir = "测试 data*?";
        String name = "a *?.bin";
        Path folder = Files.createDirectory(root.resolve(dir));
        Files.write(folder.resolve("a 23.bin"), "unchanged".getBytes(StandardCharsets.UTF_8));
        try (var files = new RemoteFiles(connection.openFiles())) {
            assertEquals("/", files.resolve("/", "~").path());
            var sub = files.resolve("/", "~/" + dir);
            assertTrue(sub.folder());
            assertEquals("/", files.resolve(sub.path(), "..").path());
            files.upload(sub.path(), name, new ByteArrayInputStream(data), data.length, n -> true);
            assertArrayEquals(data, Files.readAllBytes(folder.resolve(name)));
            assertEquals(2, files.list(sub.path()).size());
            var file = files.resolve(sub.path(), name);
            assertEquals(file, files.resolve("/", "/" + dir + "/" + name));
            assertArrayEquals(java.util.Arrays.copyOf(data, 257), files.preview(file, 257));
            assertArrayEquals(java.util.Arrays.copyOfRange(data, data.length - 4096, data.length),
                    files.preview(file, 4096, data.length - 4096L));
            var out = new ByteArrayOutputStream();
            files.download(file, out, n -> true);
            assertArrayEquals(data, out.toByteArray());
            assertThrows(RemoteFiles.Problem.class, () -> files.upload(sub.path(), name,
                    new ByteArrayInputStream(new byte[0]), 0, n -> true));
            assertThrows(RemoteFiles.Problem.class, () -> files.upload(sub.path(), "../bad",
                    new ByteArrayInputStream(data), data.length, n -> true));
            assertThrows(CancellationException.class, () -> files.upload(sub.path(), "partial",
                    new ByteArrayInputStream(data), data.length, n -> n < 4096));
            assertThrows(CancellationException.class, () -> files.download(file,
                    new ByteArrayOutputStream(), n -> n < 4096));
            assertThrows(RemoteFiles.Problem.class, () -> files.upload(sub.path(), "short",
                    new ByteArrayInputStream(new byte[123]), 124, n -> true));
            assertEquals(2, files.list(sub.path()).size());
            assertEquals("unchanged", new String(Files.readAllBytes(folder.resolve("a 23.bin")), StandardCharsets.UTF_8));
            assertArrayEquals(data, Files.readAllBytes(folder.resolve(name)));
        }
    }

    @Test public void profileValidation() {
        Server input = new Server("", " SSH.Example.org ", 2222, "demo", "");
        assertEquals("ssh.example.org", input.name());
        assertEquals("[ssh.example.org]:2222", input.endpoint());
        assertThrows(IllegalArgumentException.class, input::knownHosts);
        for (String host : List.of("other,example.org", "host name", "*.example.org",
                "foo:22", "https://host", "a\nserver")) {
            assertThrows(IllegalArgumentException.class, () -> new Server("", host, 22, "demo", ""));
        }
        assertThrows(IllegalArgumentException.class, () -> new Server("", "host", 0, "user", ""));
        assertThrows(IllegalArgumentException.class, () -> new Server("", "host", 22, "", ""));
    }

    @Test(timeout=20000) public void password() throws Exception { roundTrip(false, false); }
    @Test(timeout=20000) public void publicKey() throws Exception { roundTrip(true, false); }
    @Test(timeout=20000) public void rejectChangedHostBeforeLogin() throws Exception { roundTrip(false, true); }

    private void roundTrip(boolean keyLogin, boolean changedHost) throws Exception {
        roundTrip(keyLogin, changedHost, null);
    }

    private void roundTrip(boolean keyLogin, boolean changedHost, Path root) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair client = gen.generateKeyPair();
        SshIdentity identity = new SshIdentity(client.getPrivate(), (RSAPublicKey) client.getPublic());
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(256);
        KeyPair host = ec.generateKeyPair();
        var count = new AtomicInteger();
        try (SshServer server = SshServer.setUpDefaultServer()) {
            server.setHost("127.0.0.1");
            server.setPort(0);
            server.setKeyPairProvider(session -> List.of(host));
            server.setPasswordAuthenticator((user, pass, session) -> {
                count.incrementAndGet();
                return !keyLogin && user.equals("test") && pass.equals("temporary");
            });
            server.setPublickeyAuthenticator((user, key, session) -> {
                count.incrementAndGet();
                return keyLogin && user.equals("test") && key.equals(client.getPublic());
            });
            server.setShellFactory(channel -> new AbstractCommandSupport("echo", null) {
                @Override public void run() {
                    try {
                        int b = getInputStream().read();
                        getOutputStream().write(b);
                        getOutputStream().flush();
                        onExit(0);
                    } catch (IOException e) { onExit(1); }
                }
            });
            if (root != null) {
                server.setFileSystemFactory(new VirtualFileSystemFactory(root));
                server.setSubsystemFactories(List.of(new SftpSubsystemFactory.Builder().build()));
            }
            server.start();
            String pin = org.apache.sshd.common.config.keys.PublicKeyEntry.toString(
                    (changedHost ? ec.generateKeyPair() : host).getPublic());
            Server endpoint = new Server("test", "127.0.0.1", server.getPort(), "test", pin);
            if (!changedHost) {
                Server unverified = new Server("test", "127.0.0.1", server.getPort(), "test", "");
                Server verified = SshConnection.identify(unverified, Socket::new);
                assertEquals(0, count.get());
                assertEquals(endpoint, verified);
                String expected = Base64.getEncoder().withoutPadding().encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(pin.split(" ")[1])));
                assertEquals("SHA256:" + expected, verified.fingerprint());
            }
            var events = new ArrayBlockingQueue<String>(10);
            var listener = new SshConnection.Listener() {
                @Override public void connected() { events.add("ready"); }
                @Override public void output(byte[] bytes) { events.add(new String(bytes, StandardCharsets.UTF_8)); }
                @Override public void ended(String text) { events.add(text); }
            };
            byte[] pass = "temporary".getBytes(StandardCharsets.UTF_8);
            try (var connection = new SshConnection(endpoint, Socket::new, listener)) {
                Thread ssh = new Thread(() -> connection.run(keyLogin ? null : pass,
                        keyLogin ? identity : null, 80, 24));
                ssh.start();
                String first = events.poll(7, TimeUnit.SECONDS);
                if (changedHost) {
                    assertNotNull(first);
                    assertTrue(first, first.contains(text("Host key", "身份")));
                    assertEquals(0, count.get());
                } else {
                    assertEquals("ready", first);
                    if (root != null) {
                        int logins = count.get();
                        checkFiles(connection, root);
                        assertEquals(logins, count.get());
                    }
                    connection.resize(100, 32);
                    connection.send(new byte[]{'X'});
                    assertEquals("X", events.poll(4, TimeUnit.SECONDS));
                }
                if (!keyLogin) assertArrayEquals(new byte[pass.length], pass);
                ssh.join(2000);
                assertFalse(ssh.isAlive());
            }
        }
    }
}
