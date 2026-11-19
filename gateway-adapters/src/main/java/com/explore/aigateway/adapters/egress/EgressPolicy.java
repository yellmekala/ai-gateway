// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.egress;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Where the gateway is allowed to send traffic. The base URL of every provider is fixed in
 * configuration and checked here at startup; no caller-supplied URL or model name ever reaches it.
 * <p>
 * The checks:
 * <ul>
 *   <li>https only. Plain http is allowed for loopback and only when {@code allowLoopbackHttp} is on
 *       (local runs and tests against a fake provider);</li>
 *   <li>the host is on an explicit allow-list;</li>
 *   <li>no user-info, query or fragment in the base URL;</li>
 *   <li>every address the host resolves to is public. Loopback, private, link-local (including the
 *       cloud metadata address), carrier-grade NAT, unique-local and wildcard addresses are refused,
 *       so an allowed name that has been pointed at an internal address does not pass.</li>
 * </ul>
 * <b>What this does not do.</b> The name is resolved here and again by the HTTP client when it
 * connects, so a name that changes its answer in between is not caught by this class. That window is
 * closed by the network layer (egress proxy and security-group rules in the reference deployment),
 * not by application code. TLS certificate and hostname validation is the client's job and is pinned
 * in {@link EgressHttpClients}.
 */
public final class EgressPolicy {

    private final Set<String> allowedHosts;
    private final boolean allowLoopbackHttp;
    private final Function<String, InetAddress[]> resolver;

    public EgressPolicy(Set<String> allowedHosts, boolean allowLoopbackHttp) {
        this(allowedHosts, allowLoopbackHttp, EgressPolicy::resolve);
    }

    EgressPolicy(Set<String> allowedHosts, boolean allowLoopbackHttp, Function<String, InetAddress[]> resolver) {
        this.allowedHosts = Set.copyOf(allowedHosts.stream().map(h -> h.toLowerCase(Locale.ROOT)).toList());
        this.allowLoopbackHttp = allowLoopbackHttp;
        this.resolver = resolver;
    }

    /** Returns the parsed URI, or throws {@link EgressViolationException} saying which rule failed. */
    public URI requireAllowed(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            throw new EgressViolationException("the base URL is not a valid URI");
        }
        String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
        if (host == null) {
            throw new EgressViolationException("the base URL has no host");
        }
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new EgressViolationException("the base URL for " + host + " must not carry user-info, a query or a fragment");
        }
        if (!allowedHosts.contains(host)) {
            throw new EgressViolationException("host " + host + " is not on gateway.egress.allowed-hosts");
        }
        InetAddress[] addresses = resolver.apply(host);
        boolean loopbackOnly = addresses.length > 0 && java.util.Arrays.stream(addresses).allMatch(InetAddress::isLoopbackAddress);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals("http")) {
            if (!(allowLoopbackHttp && loopbackOnly)) {
                throw new EgressViolationException("host " + host + " must be reached over https");
            }
        } else if (!scheme.equals("https")) {
            throw new EgressViolationException("scheme " + scheme + " is not allowed for " + host);
        }
        for (InetAddress a : addresses) {
            if (a.isLoopbackAddress() && allowLoopbackHttp) {
                continue;
            }
            if (!isPublic(a)) {
                throw new EgressViolationException("host " + host + " resolves to a non-public address");
            }
        }
        return uri;
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int first = b[0] & 0xFF;
            int second = b[1] & 0xFF;
            // 100.64.0.0/10 carrier-grade NAT; 0.0.0.0/8
            return !(first == 100 && second >= 64 && second <= 127) && first != 0;
        }
        // fc00::/7 unique-local, which Java's isSiteLocalAddress does not cover
        return (b[0] & 0xFE) != 0xFC;
    }

    private static InetAddress[] resolve(String host) {
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            // Fail closed: a name that cannot be resolved cannot be shown to be safe.
            throw new EgressViolationException("host " + host + " could not be resolved");
        }
    }
}
