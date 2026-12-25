package com.liskovsoft.smartyoutubetv2.common.clash;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Patches user Clash/Mihomo YAML profiles so they safely run as an unprivileged
 * in-app sidecar on Android TV (no TUN device, fixed local mixed-port & REST API).
 */
public class ClashConfigPatcher {
    private static final Set<String> TOP_LEVEL_KEYS_TO_STRIP = new HashSet<>(Arrays.asList(
            "port",
            "socks-port",
            "redir-port",
            "tproxy-port",
            "mixed-port",
            "allow-lan",
            "bind-address",
            "mode",
            "log-level",
            "external-controller",
            "external-controller-tls",
            "external-ui",
            "secret",
            "tun",
            "find-process-mode",
            "ipv6",
            "unified-delay",
            "tcp-concurrent",
            "profile",
            "dns",
            "geodata-mode",
            "geo-auto-update",
            "geox-url"
    ));

    /**
     * Checks whether raw content looks like a Clash/Mihomo YAML configuration.
     */
    public static boolean looksLikeClashYaml(String content) {
        if (content == null) {
            return false;
        }
        String trimmed = content.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        return trimmed.contains("proxies:")
                || trimmed.contains("proxy-providers:")
                || trimmed.contains("proxy-groups:")
                || trimmed.contains("rules:");
    }

    /**
     * Strips conflicting top-level keys (including nested blocks like `tun:`) and prepends
     * safe Android TV sidecar settings.
     */
    public static String patch(String rawYaml, int mixedPort, int apiPort, String mode) {
        String safeMode = (ClashData.MODE_GLOBAL.equals(mode) || ClashData.MODE_DIRECT.equals(mode))
                ? mode
                : ClashData.MODE_RULE;

        StringBuilder header = new StringBuilder();
        header.append("# Patched by SmartTube Built-in Clash (Mihomo)\n");
        header.append("mixed-port: ").append(mixedPort).append("\n");
        header.append("allow-lan: false\n");
        header.append("bind-address: 127.0.0.1\n");
        header.append("mode: ").append(safeMode).append("\n");
        header.append("log-level: info\n");
        header.append("ipv6: false\n");
        header.append("find-process-mode: off\n");
        header.append("unified-delay: true\n");
        header.append("tcp-concurrent: true\n");
        header.append("external-controller: 127.0.0.1:").append(apiPort).append("\n");
        header.append("secret: \"\"\n");
        header.append("profile:\n");
        header.append("  store-selected: true\n");
        header.append("  store-fake-ip: false\n");
        header.append("geodata-mode: true\n");
        header.append("geo-auto-update: false\n");
        header.append("dns:\n");
        header.append("  enable: true\n");
        header.append("  ipv6: false\n");
        header.append("  enhanced-mode: redir-host\n");
        header.append("  default-nameserver:\n");
        header.append("    - 223.5.5.5\n");
        header.append("    - 119.29.29.29\n");
        header.append("    - 114.114.114.114\n");
        header.append("  proxy-server-nameserver:\n");
        header.append("    - 223.5.5.5\n");
        header.append("    - 119.29.29.29\n");
        header.append("    - 114.114.114.114\n");
        header.append("  nameserver:\n");
        header.append("    - 223.5.5.5\n");
        header.append("    - 119.29.29.29\n");
        header.append("    - 114.114.114.114\n");
        header.append("\n");

        if (rawYaml == null || rawYaml.trim().isEmpty()) {
            header.append("proxies: []\n");
            header.append("proxy-groups:\n");
            header.append("  - name: PROXY\n");
            header.append("    type: select\n");
            header.append("    proxies:\n");
            header.append("      - DIRECT\n");
            header.append("rules:\n");
            header.append("  - MATCH,DIRECT\n");
            return header.toString();
        }

        String normalized = rawYaml.replace("\r\n", "\n").replace("\r", "\n");
        // Strip UTF-8 BOM if present
        if (!normalized.isEmpty() && normalized.charAt(0) == '\uFEFF') {
            normalized = normalized.substring(1);
        }

        String[] lines = normalized.split("\n", -1);
        StringBuilder body = new StringBuilder(normalized.length());
        boolean skippingBlock = false;

        for (String line : lines) {
            if (line.trim().isEmpty() || line.trim().startsWith("#")) {
                if (!skippingBlock) {
                    body.append(line).append("\n");
                }
                continue;
            }

            boolean isTopLevel = !Character.isWhitespace(line.charAt(0)) && !line.startsWith("-");
            if (isTopLevel) {
                int colonIdx = line.indexOf(':');
                if (colonIdx > 0) {
                    String key = line.substring(0, colonIdx).trim();
                    // Strip surrounding quotes if any
                    if ((key.startsWith("\"") && key.endsWith("\"")) || (key.startsWith("'") && key.endsWith("'"))) {
                        key = key.substring(1, key.length() - 1);
                    }
                    if (TOP_LEVEL_KEYS_TO_STRIP.contains(key)) {
                        skippingBlock = true;
                        continue;
                    }
                }
                skippingBlock = false;
                body.append(line).append("\n");
            } else {
                if (!skippingBlock) {
                    body.append(line).append("\n");
                }
            }
        }

        return header.toString() + body.toString();
    }
}
