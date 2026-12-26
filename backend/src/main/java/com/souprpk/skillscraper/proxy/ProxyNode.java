package com.souprpk.skillscraper.proxy;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Immutable HTTP proxy endpoint with line-feed parsing for heterogeneous public proxy lists.
 * Supports {@code ip:port}, {@code http://ip:port}, {@code https://ip:port}, and optional
 * {@code user:pass@} credentials while skipping comments and unsupported schemes (SOCKS/FTP).
 */
public record ProxyNode(String host, int port, String username, String password) {

    public ProxyNode(String host, int port) {
        this(host, port, null, null);
    }

    public boolean hasCredentials() {
        return username != null && !username.isBlank();
    }

    public String address() {
        return host + ":" + port;
    }

    /**
     * Serializes this proxy for storage in the Redis ZSET, preserving optional credentials.
     *
     * @return {@code host:port} or {@code username:password@host:port}
     */
    public String toRedisValue() {
        if (hasCredentials()) {
            return username + ":" + (password != null ? password : "") + "@" + address();
        }
        return address();
    }

    /**
     * Parses a multi-line proxy feed body into a deduplicated list of HTTP/HTTPS proxy nodes.
     *
     * @param body raw text downloaded from a proxy list URL
     * @return unique valid proxy nodes in encounter order
     */
    public static List<ProxyNode> parseLines(String body) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        Map<String, ProxyNode> deduped = new LinkedHashMap<>();
        for (String rawLine : body.split("\\R")) {
            parseLine(rawLine).ifPresent(node -> deduped.putIfAbsent(node.address(), node));
        }
        return List.copyOf(deduped.values());
    }

    /**
     * Parses a single line from a proxy feed, ignoring comments and trailing metadata columns.
     *
     * @param rawLine raw feed line
     * @return parsed proxy node, or empty if blank/comment/unsupported
     */
    public static Optional<ProxyNode> parseLine(String rawLine) {
        if (rawLine == null) {
            return Optional.empty();
        }
        String line = rawLine.strip();
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) {
            return Optional.empty();
        }
        int hashIdx = line.indexOf('#');
        if (hashIdx >= 0) {
            line = line.substring(0, hashIdx).strip();
        }
        if (line.isEmpty()) {
            return Optional.empty();
        }
        // take only the first whitespace-delimited token in case a feed appends country/latency columns
        return parse(line.split("\\s+")[0]);
    }

    /**
     * Parses a single proxy specification ({@code ip:port}, {@code http://...}, or {@code https://...}).
     * Non-HTTP schemes such as {@code socks4://} or {@code socks5://} are rejected.
     *
     * @param raw proxy endpoint string
     * @return parsed {@link ProxyNode}, or empty if invalid
     */
    public static Optional<ProxyNode> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String trimmed = raw.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isBlank()) {
            return Optional.empty();
        }

        String withScheme;
        int schemeIdx = trimmed.indexOf("://");
        if (schemeIdx >= 0) {
            String scheme = trimmed.substring(0, schemeIdx).toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) {
                return Optional.empty();
            }
            withScheme = trimmed;
        } else {
            withScheme = "http://" + trimmed;
        }

        try {
            URI uri = URI.create(withScheme);
            String host = uri.getHost();
            int port = uri.getPort();
            if (host == null || host.isBlank() || port < 1 || port > 65535) {
                return Optional.empty();
            }

            String username = null;
            String password = null;
            String userInfo = uri.getUserInfo();
            if (userInfo != null && !userInfo.isBlank()) {
                int colonIdx = userInfo.indexOf(':');
                if (colonIdx >= 0) {
                    username = userInfo.substring(0, colonIdx);
                    password = userInfo.substring(colonIdx + 1);
                } else {
                    username = userInfo;
                    password = "";
                }
            }
            return Optional.of(new ProxyNode(host, port, username, password));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
