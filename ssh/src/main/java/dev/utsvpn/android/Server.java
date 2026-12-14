package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Locale;

record Server(String name, String host, int port, String user, String hostKey) {
    Server {
        host = host.trim().toLowerCase(Locale.ROOT);
        user = user.trim();
        name = name.trim().isEmpty() ? host : name.trim();
        if (!host.matches("[a-z0-9_:][a-z0-9._:-]{0,252}") || host.startsWith("-")
                || (host.contains(":") && (!host.matches("[0-9a-f:.]+") || host.indexOf(':') == host.lastIndexOf(':')))) {
            throw new IllegalArgumentException(text("Enter a hostname or IP with the port in its own field", "请填写主机名或 IP，端口单独填写"));
        }
        if (name.length() > 253 || name.matches(".*[\\p{Cntrl}].*")) {
            throw new IllegalArgumentException(text("Enter a valid name", "请输入有效名称"));
        }
        if (port < 1 || port > 65535) throw new IllegalArgumentException(text("Port must be 1–65535", "端口范围为 1–65535"));
        if (!user.matches("[^\\p{Cntrl}\\s]{1,128}")) throw new IllegalArgumentException(text("Enter an SSH username", "请填写 SSH 用户名"));
        if (!hostKey.isEmpty() && !hostKey.matches("(ecdsa-sha2-nistp(256|384|521)|ssh-rsa) [A-Za-z0-9+/]+={0,2}")) {
            throw new IllegalArgumentException(text("Unsupported host key", "不支持的主机密钥"));
        }
    }

    String endpoint() { return port == 22 ? host : "[" + host + "]:" + port; }

    String fingerprint() {
        try {
            byte[] raw = Base64.getDecoder().decode(hostKey.split(" ")[1]);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    byte[] knownHosts() {
        if (hostKey.isEmpty()) throw new IllegalArgumentException(text("Verify the host key first", "请先核对主机指纹"));
        return (endpoint() + " " + hostKey + "\n").getBytes(StandardCharsets.US_ASCII);
    }
}
