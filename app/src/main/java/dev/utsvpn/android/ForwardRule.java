package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import java.util.List;

record ForwardRule(String name, String host, int local, int remote, boolean ssh,
                   String user, int sshPort, boolean enabled) {
    static final int LIMIT = 6;

    ForwardRule {
        host = host.trim();
        name = name.trim().isEmpty() ? host : name.trim();
        user = user.trim();
        if (!host.matches("[a-zA-Z0-9_:][a-zA-Z0-9._:-]{0,252}")) {
            throw new IllegalArgumentException(text("Enter a host or IP without a protocol or port", "请输入服务器 IP 或主机名，不含协议和端口"));
        }
        if (local < 1024 || local > 65535) throw new IllegalArgumentException(text("Local port must be 1024–65535", "本机端口范围为 1024–65535"));
        if (remote < 1 || remote > 65535) throw new IllegalArgumentException(text("Remote port must be 1–65535", "远端端口范围为 1–65535"));
        if (ssh && (sshPort < 1 || sshPort > 65535)) throw new IllegalArgumentException(text("SSH port must be 1–65535", "SSH 端口范围为 1–65535"));
        if (ssh && enabled && (user.isEmpty() || user.matches(".*\\s.*"))) {
            throw new IllegalArgumentException(text("Enter an SSH username", "请填写服务器的 SSH 用户名"));
        }
    }

    static List<ForwardRule> defaults() {
        return List.of();
    }

    void validateSlot(List<ForwardRule> rules, int index) {
        if (index == rules.size() && index >= LIMIT) throw new IllegalArgumentException(text("Up to six rules allowed", "最多 6 条规则"));
        for (int i = 0; i < rules.size(); i++) {
            if (i != index && rules.get(i).local == local) throw new IllegalArgumentException(text("Local port already in use", "本机端口已使用"));
        }
    }

    String endpoint() {
        return sshPort == 22 ? host : "[" + host + "]:" + sshPort;
    }
}
