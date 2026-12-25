package io.staffos.datasource.jdbc;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Where the platform may connect. Data sources make the server open connections to addresses users
 * type, so some addresses are refused: listed host names and, by default, link-local addresses
 * (169.254.0.0/16, fe80::/10), where cloud instance metadata services live.
 */
public final class HostPolicy {
    private final Set<String> blockedHosts;
    private final boolean blockLinkLocal;
    private final boolean blockLoopback;

    public HostPolicy(List<String> blockedHosts, boolean blockLinkLocal) {
        this(blockedHosts, blockLinkLocal, false);
    }

    public HostPolicy(List<String> blockedHosts, boolean blockLinkLocal, boolean blockLoopback) {
        this.blockedHosts =
                blockedHosts == null
                        ? Set.of()
                        : blockedHosts.stream()
                                .map(h -> h.strip().toLowerCase(Locale.ROOT))
                                .filter(h -> !h.isEmpty())
                                .collect(Collectors.toUnmodifiableSet());
        this.blockLinkLocal = blockLinkLocal;
        this.blockLoopback = blockLoopback;
    }

    /**
     * Whether connecting to the host is allowed. Resolves the name, so an alias of a blocked address
     * is refused too.
     *
     * @throws UnknownHostException when the name does not resolve
     */
    public boolean allows(String host) throws UnknownHostException {
        if (blockedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            return false;
        }
        for (InetAddress a : InetAddress.getAllByName(host)) {
            if (blockedHosts.contains(a.getHostAddress())) {
                return false;
            }
            if (blockLinkLocal && a.isLinkLocalAddress()) {
                return false;
            }
            if (blockLoopback && (a.isLoopbackAddress() || a.isAnyLocalAddress())) {
                return false;
            }
        }
        return true;
    }
}
