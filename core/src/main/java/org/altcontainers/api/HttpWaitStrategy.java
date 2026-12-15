/*
 * Copyright (c) 2026-present Douglas Hoard
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.altcontainers.api;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import nonapi.org.altcontainers.api.AltcontainersProperties;
import nonapi.org.altcontainers.api.Durations;
import nonapi.org.altcontainers.api.ManagedWaitStrategy;

/**
 * A readiness strategy that issues an HTTP or HTTPS GET against the mapped
 * host port and considers the container ready when the response status falls
 * within an inclusive range. Stateless; each call to {@link #check(Container)}
 * issues a fresh request.
 *
 * <p>Unlike {@link PortWaitStrategy}, which can be satisfied by Docker's
 * userland proxy binding the published host port before the in-container
 * process is serving, an HTTP response in range proves the service is
 * actually handling requests.
 *
 * <p>Created directly or via
 * {@link Wait#forHttpResponse(Protocol, int, String, int, int)}.
 *
 * <p>The {@link Protocol} enum encodes SSL trust behavior:
 *
 * <ul>
 *   <li>{@link Protocol#HTTP} — plaintext, no SSL.
 *   <li>{@link Protocol#HTTPS_INSECURE} — HTTPS, trust-all certificates,
 *       hostname verification disabled. The default for HTTPS probes.
 *   <li>{@link Protocol#HTTPS_VERIFY} — HTTPS, strict certificate and
 *       hostname validation (JVM default).
 * </ul>
 *
 * <pre>{@code
 * // Direct construction
 * WaitStrategy http = new HttpWaitStrategy(Protocol.HTTP, 8080, "/health", 200, 399);
 *
 * // Factory
 * WaitStrategy http = Wait.forHttpResponse(Protocol.HTTP, 8080, "/health", 200, 399);
 * }</pre>
 */
public final class HttpWaitStrategy implements ManagedWaitStrategy {

    /**
     * Default lower bound (inclusive) for an acceptable response status.
     */
    public static final int DEFAULT_MIN_STATUS = 200;

    /**
     * Default upper bound (inclusive) for an acceptable response status.
     */
    public static final int DEFAULT_MAX_STATUS = 399;

    /**
     * HTTP protocol variant for container readiness probes.
     *
     * <p>Encodes both the URI scheme and the SSL trust policy:
     *
     * <ul>
     *   <li>{@link #HTTP} — plaintext over {@code http://}.
     *   <li>{@link #HTTPS_INSECURE} — encrypted over {@code https://},
     *       trusts any certificate and disables hostname verification.
     *   <li>{@link #HTTPS_VERIFY} — encrypted over {@code https://},
     *       validates certificates and hostnames with the JVM default
     *       {@link SSLContext}.
     * </ul>
     */
    public enum Protocol {

        /**
         * Hypertext Transfer Protocol (unencrypted).
         */
        HTTP("http"),

        /**
         * HTTPS with trust-all: accepts any certificate and disables
         * hostname verification. The default for HTTPS probes.
         */
        HTTPS_INSECURE("https"),

        /**
         * HTTPS with strict certificate and hostname validation
         * (JVM default {@link javax.net.ssl.SSLContext}).
         */
        HTTPS_VERIFY("https");

        private final String scheme;

        Protocol(String scheme) {
            this.scheme = scheme;
        }

        /**
         * Returns the URI scheme for this protocol.
         *
         * @return the URI scheme ({@code "http"} or {@code "https"})
         */
        String scheme() {
            return scheme;
        }
    }

    private static final Map<Duration, Map<Protocol, HttpClient>> HTTP_CLIENTS = new ConcurrentHashMap<>();

    private final int containerPort;
    private final String path;
    private final Protocol protocol;
    private final int minStatus;
    private final int maxStatus;
    private final Duration requestTimeout;
    private final HttpClient httpClient;
    private volatile String lastUrl;

    /**
     * Returns the HTTP client. Package-private for testing.
     *
     * @return the HTTP client
     */
    HttpClient httpClient() {
        return httpClient;
    }

    private volatile Integer lastStatus;
    private volatile String lastError = "not probed yet";

    /**
     * Creates an HTTP-wait strategy probing the given container port and path,
     * requiring a response status in the inclusive range
     * {@code [minStatus, maxStatus]}.
     *
     * <p>The path is normalized to begin with {@code /} if it does not
     * already. It is treated as a literal URI path, not a request target with
     * a query string: for example, {@code /health?deep=true} is sent as
     * {@code /health%3Fdeep=true}, with no query. Inputs are validated; callers can also validate via
     * {@code GenericContainerSpec.Builder#waitForHttpResponse(int)} or
     * equivalent.
     *
     * @param protocol the HTTP protocol variant; must not be {@code null}.
     *     See {@link Protocol} for SSL trust semantics
     * @param containerPort the container port whose mapped host port is
     *     probed; must be in {@code 1..65535}
     * @param path the request path; normalized to begin with {@code /};
     *     must not be {@code null} or blank
     * @param minStatus inclusive lower bound for an acceptable status;
     *     must be in {@code 100..599}
     * @param maxStatus inclusive upper bound for an acceptable status;
     *     must be in {@code 100..599}, and {@code >= minStatus}
     * @throws NullPointerException if {@code protocol} is {@code null}
     * @throws IllegalArgumentException if any other parameter is invalid
     */
    public HttpWaitStrategy(Protocol protocol, int containerPort, String path, int minStatus, int maxStatus) {
        if (!ContainerPorts.isValid(containerPort)) {
            throw new IllegalArgumentException(
                    "containerPort must be in " + ContainerPorts.range() + ", was " + containerPort);
        }
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("path must not be blank");
        }
        if (minStatus < 100 || minStatus > 599) {
            throw new IllegalArgumentException("minStatus must be in 100..599, was " + minStatus);
        }
        if (maxStatus < 100 || maxStatus > 599) {
            throw new IllegalArgumentException("maxStatus must be in 100..599, was " + maxStatus);
        }
        if (minStatus > maxStatus) {
            throw new IllegalArgumentException("minStatus must be <= maxStatus, was " + minStatus + " > " + maxStatus);
        }
        this.containerPort = containerPort;
        this.path = normalizePath(path);
        Objects.requireNonNull(protocol, "protocol must not be null");
        this.protocol = protocol;
        this.minStatus = minStatus;
        this.maxStatus = maxStatus;
        this.requestTimeout = AltcontainersProperties.instance().httpProbeTimeout();
        this.httpClient = clientFor(protocol, this.requestTimeout);
    }

    /**
     * Returns the shared {@link HttpClient} for the given protocol and
     * connect timeout, building and caching it on first use. Clients are
     * keyed by timeout so a changed probe timeout never reuses a client
     * with a stale connect timeout.
     *
     * @param protocol the protocol variant
     * @param connectTimeout the connect timeout baked into the client
     * @return the shared client instance
     */
    private static HttpClient clientFor(Protocol protocol, Duration connectTimeout) {
        return HTTP_CLIENTS
                .computeIfAbsent(
                        connectTimeout,
                        timeout -> Map.of(
                                Protocol.HTTP, buildHttpClient(Protocol.HTTP, timeout),
                                Protocol.HTTPS_INSECURE, buildHttpClient(Protocol.HTTPS_INSECURE, timeout),
                                Protocol.HTTPS_VERIFY, buildHttpClient(Protocol.HTTPS_VERIFY, timeout)))
                .get(protocol);
    }

    /**
     * Returns {@code this}; this strategy is stateless.
     *
     * @return this instance
     */
    @Override
    public ManagedWaitStrategy newAttemptCondition() {
        return this;
    }

    /**
     * Returns {@code true} iff a GET to
     * {@code <protocol>://<container.host()>:<mappedPort><path>} returns a
     * status in {@code [minStatus, maxStatus]}.
     *
     * <p>Returns {@code false} if the port is unmapped ({@link Container#hostPort(int)}
     * returns {@code null}), the request fails or times out (any {@link IOException}), or
     * the status is out of range. On {@link InterruptedException} the interrupt status is
     * restored and {@code false} is returned, so the outer readiness loop
     * propagates the interrupt.
     *
     * @param container the container to evaluate against
     * @return {@code true} if an acceptable HTTP/HTTPS response was received
     */
    @Override
    public boolean check(Container container) {
        String host = container.host();
        Integer hostPort = container.hostPort(containerPort);
        if (hostPort == null) {
            lastUrl = protocol.scheme() + "://" + host + ":<unmapped>" + path;
            lastStatus = null;
            lastError = "mapped host port unavailable";
            return false;
        }

        URI uri;
        try {
            uri = buildUri(protocol.scheme(), host, hostPort, path);
        } catch (RuntimeException e) {
            lastUrl = protocol.scheme() + "://" + host + ":" + hostPort + path;
            lastStatus = null;
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            return false;
        }
        lastUrl = uri.toString();
        HttpRequest request =
                HttpRequest.newBuilder().uri(uri).timeout(requestTimeout).GET().build();
        try {
            // Readiness depends on the status, not on downloading an arbitrarily long body.
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                int status = response.statusCode();
                lastStatus = status;
                lastError = null;
                return status >= minStatus && status <= maxStatus;
            }
        } catch (IOException e) {
            // Connect refused, connection reset, or read timeout: not ready — retry on next poll.
            lastStatus = null;
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            return false;
        } catch (InterruptedException e) {
            // Restore the interrupt status so the outer readiness loop observes it via its
            // Thread.sleep and propagates as ContainerException. Never swallow an interrupt.
            Thread.currentThread().interrupt();
            lastStatus = null;
            lastError = "InterruptedException: " + e.getMessage();
            return false;
        }
    }

    /**
     * Returns a timeout diagnostic including the URL, expected status range, and
     * last observed response status or error.
     *
     * @param container the container that did not become ready
     * @param startupTimeout the readiness timeout
     * @return a diagnostic message
     */
    @Override
    public String timeoutDiagnostic(Container container, Duration startupTimeout) {
        String status = lastStatus != null ? String.valueOf(lastStatus) : "none";
        String error = lastError != null ? "; last error: " + lastError : "";
        String url = lastUrl != null ? lastUrl : protocol.scheme() + "://<unprobed>:" + containerPort + path;
        return "HttpWaitStrategy failed for image " + container.image() + ", container " + container.id() + ", URL "
                + url + ", expected status " + minStatus + ".." + maxStatus + ", last status " + status
                + " within " + Durations.format(startupTimeout) + error;
    }

    private static String normalizePath(String path) {
        return path.startsWith("/") ? path : "/" + path;
    }

    private static URI buildUri(String scheme, String host, int port, String path) {
        try {
            return new URI(scheme, null, host, port, path, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid wait URL host/path", e);
        }
    }

    private static HttpClient buildHttpClient(Protocol protocol, Duration connectTimeout) {
        if (protocol != Protocol.HTTPS_INSECURE) {
            return HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        }
        try {
            SSLContext sslContext = SSLContext.getInstance("TLS");
            // An X509ExtendedTrustManager is required: JSSE wraps a plain X509TrustManager and
            // performs endpoint (hostname) identification itself, and the JDK HttpClient enables
            // that identification regardless of the SSLParameters supplied below.
            TrustManager[] trustAll = new TrustManager[] {
                new X509ExtendedTrustManager() {
                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }

                    @Override
                    public void checkClientTrusted(X509Certificate[] certs, String authType) {
                        // trust all
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] certs, String authType) {
                        // trust all
                    }

                    @Override
                    public void checkClientTrusted(X509Certificate[] certs, String authType, Socket socket) {
                        // trust all
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] certs, String authType, Socket socket) {
                        // trust all, without hostname verification
                    }

                    @Override
                    public void checkClientTrusted(X509Certificate[] certs, String authType, SSLEngine engine) {
                        // trust all
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] certs, String authType, SSLEngine engine) {
                        // trust all, without hostname verification
                    }
                }
            };
            sslContext.init(null, trustAll, new SecureRandom());
            SSLParameters sslParams = new SSLParameters();
            sslParams.setEndpointIdentificationAlgorithm("");
            return HttpClient.newBuilder()
                    .connectTimeout(connectTimeout)
                    .sslContext(sslContext)
                    .sslParameters(sslParams)
                    .build();
        } catch (NoSuchAlgorithmException | KeyManagementException e) {
            throw new ContainerException("Failed to create trust-all SSL context", e);
        }
    }

    /**
     * Returns a new builder for configuring an HTTP-wait strategy.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Mutable builder for configuring a {@link HttpWaitStrategy}.
     *
     * <p>Defaults: protocol {@link Protocol#HTTP}, status range
     * {@value #DEFAULT_MIN_STATUS}..{@value #DEFAULT_MAX_STATUS}.
     *
     * <p>Instances are mutable and not thread-safe.
     */
    public static final class Builder {

        private int port = -1;
        private String path;
        private Protocol protocol = Protocol.HTTP;
        private int minStatus = DEFAULT_MIN_STATUS;
        private int maxStatus = DEFAULT_MAX_STATUS;

        /**
         * Creates a new builder. Use {@link HttpWaitStrategy#builder()}
         * instead of calling this constructor directly.
         */
        private Builder() {
            // Intentionally empty
        }

        /**
         * Sets the container port to probe.
         *
         * @param port the container port; must be in {@code 1..65535}
         * @return this builder
         */
        public Builder port(int port) {
            this.port = port;
            return this;
        }

        /**
         * Sets the literal request path, normalized to begin with {@code /}.
         * A {@code ?} in the path is encoded as {@code %3F}, not used to start a query.
         *
         * @param path the request path; must not be {@code null} or blank
         * @return this builder
         */
        public Builder path(String path) {
            this.path = path;
            return this;
        }

        /**
         * Sets the protocol. Default is {@link Protocol#HTTP}.
         *
         * @param protocol the protocol; must not be {@code null}
         * @return this builder
         */
        public Builder protocol(Protocol protocol) {
            this.protocol = Objects.requireNonNull(protocol, "protocol");
            return this;
        }

        /**
         * Sets the acceptable response status range (inclusive).
         * Default is {@value HttpWaitStrategy#DEFAULT_MIN_STATUS}..
         * {@value HttpWaitStrategy#DEFAULT_MAX_STATUS}.
         *
         * @param minStatus inclusive lower bound; must be in
         *     {@code 100..599}
         * @param maxStatus inclusive upper bound; must be in
         *     {@code 100..599} and {@code >= minStatus}
         * @return this builder
         */
        public Builder statusRange(int minStatus, int maxStatus) {
            this.minStatus = minStatus;
            this.maxStatus = maxStatus;
            return this;
        }

        /**
         * Builds an immutable {@link HttpWaitStrategy}.
         *
         * @return a new HTTP-wait strategy
         * @throws IllegalArgumentException if {@code port} or
         *     {@code path} is invalid, or if the status range is invalid
         */
        public HttpWaitStrategy build() {
            if (!ContainerPorts.isValid(port)) {
                throw new IllegalArgumentException("port must be set in " + ContainerPorts.range() + ", was " + port);
            }
            return new HttpWaitStrategy(protocol, port, path, minStatus, maxStatus);
        }
    }
}
