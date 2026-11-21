// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.egress;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.net.http.HttpClient;
import java.time.Duration;

/**
 * The one way the gateway builds an outbound HTTP client.
 * <ul>
 *   <li><b>Hostname verification is on and stated.</b> The JDK client verifies the certificate against
 *       the host it connected to by default; the algorithm is set explicitly so a later change to the
 *       parameters cannot switch it off without a test failing ({@code EgressControlIT}).</li>
 *   <li><b>No redirects.</b> A provider that answers 3xx would otherwise send the request, with its
 *       credentials, to a host nobody put on the allow-list.</li>
 *   <li>HTTP/1.1, one request per connection, explicit connect timeout.</li>
 * </ul>
 */
public final class EgressHttpClients {

    private EgressHttpClients() {
    }

    public static HttpClient create(Duration connectTimeout) {
        return builder(connectTimeout).build();
    }

    /** For tests that must trust a throwaway certificate: same rules, custom trust. */
    public static HttpClient create(Duration connectTimeout, SSLContext sslContext) {
        return builder(connectTimeout).sslContext(sslContext).build();
    }

    private static HttpClient.Builder builder(Duration connectTimeout) {
        SSLParameters tls = new SSLParameters();
        tls.setEndpointIdentificationAlgorithm("HTTPS");
        return HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .sslParameters(tls);
    }
}
