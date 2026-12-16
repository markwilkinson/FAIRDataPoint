/**
 * The MIT License
 * Copyright © 2017 FAIR Data Team
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package org.fairdatateam.fairdatapoint.search;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.auth.AuthCache;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.auth.BasicAuthCache;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.NoHttpResponseException;
import org.apache.hc.core5.util.Timeout;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.http.HTTPRepository;
import org.eclipse.rdf4j.repository.sparql.SPARQLRepository;
import org.fairdatateam.fairdatapoint.rdf.RdfRepositoryProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Where and how the SPARQL proxy forwards queries (fork-only).
 *
 * <ul>
 *   <li>The HTTP client is built here rather than taken from Spring's shared, auto-configured one: upstream applies
 *   an IP filter to that one ({@code RestClientSecurityConfig}) that refuses private addresses, which is right for
 *   URLs that callers supply (index pings, harvesting) but blocks a triple store on an internal network. The proxy's
 *   target comes from the operator's own configuration, so it is not filtered.</li>
 *   <li>On Virtuoso the proxy logs in to {@code /sparql-auth} (HTTP Digest) as the read-only public user, never as
 *   the FDP's administrative account. Virtuoso then enforces what the public can read.</li>
 *   <li>Each query is given a time limit; Virtuoso's partial "anytime" answer when it runs out (HTTP 206 with
 *   {@code X-SQL-State: S1TAT}) is turned into 504, so callers never mistake partial results for complete ones.</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnProperty(value = "instance.sparqlProxyEnabled", havingValue = "true")
public class SparqlProxyBackend {

    /** Virtuoso's per-query time limit parameter, in milliseconds. */
    public static final String PARAM_VIRTUOSO_TIMEOUT = "timeout";

    private static final String VIRTUOSO_SPARQL_AUTH_PATH = "/sparql-auth";

    private static final String VIRTUOSO_TIMEOUT_STATE = "S1TAT";

    private static final String HEADER_VIRTUOSO_SQL_STATE = "X-SQL-State";

    /** Virtuoso diagnostic headers that would reveal the backend (the Server header is already rewritten). */
    private static final String[] VIRTUOSO_HEADER_PREFIXES = {"X-SQL-", "X-Exec-", "X-SPARQL-"};

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /** Virtuoso can overrun its own limit (about twice it, measured); wait that long before giving up ourselves. */
    private static final int RESPONSE_TIMEOUT_FACTOR = 2;

    private static final Duration RESPONSE_TIMEOUT_MARGIN = Duration.ofSeconds(5);

    @Getter
    private final String endpointUrl;

    @Getter
    private final RestClient restClient;

    @Getter
    private final boolean virtuoso;

    private final SparqlProxyProperties properties;

    private final AtomicBoolean authPrimed = new AtomicBoolean(false);

    /**
     * Constructor
     */
    public SparqlProxyBackend(
            Repository repository,
            RdfRepositoryProperties repositoryProperties,
            SparqlProxyProperties properties,
            RestClient.Builder restClientBuilder
    ) {
        this.properties = properties;
        this.virtuoso = repositoryProperties.getType() == RdfRepositoryProperties.TYPE_VIRTUOSO;
        final Duration responseTimeout = properties.getTimeout().multipliedBy(RESPONSE_TIMEOUT_FACTOR)
                .plus(RESPONSE_TIMEOUT_MARGIN);
        if (virtuoso) {
            final String password = properties.getPublicPassword();
            if (password == null || password.isBlank()) {
                log.warn("SPARQL proxy is enabled but sparql-proxy.public-password is not set: "
                        + "/search/sparql stays unavailable (it never falls back to the FDP's own Virtuoso account)");
                this.endpointUrl = null;
                this.restClient = restClientBuilder.build();
            }
            else {
                this.endpointUrl = stripTrailingSlash(repositoryProperties.getVirtuoso().getUrl())
                        + VIRTUOSO_SPARQL_AUTH_PATH;
                this.restClient = restClientBuilder
                        .requestFactory(requestFactory(URI.create(endpointUrl), properties.getPublicUsername(),
                                password, responseTimeout))
                        .build();
            }
        }
        else {
            // upstream behaviour for other store types: query endpoint of the configured repository, no credentials
            if (repository instanceof SPARQLRepository sparqlRepository) {
                this.endpointUrl = sparqlRepository.toString();
            }
            else if (repository instanceof HTTPRepository httpRepository) {
                this.endpointUrl = httpRepository.getRepositoryURL();
            }
            else {
                this.endpointUrl = null;
            }
            // local stores (in-memory, native) have no endpoint; keep Spring's client so tests can mock it
            this.restClient = endpointUrl == null
                    ? restClientBuilder.build()
                    : restClientBuilder.requestFactory(requestFactory(null, null, null, responseTimeout)).build();
        }
    }

    /**
     * Extra parameters to send with every proxied query, e.g. the backend's own time limit.
     */
    public Map<String, String> extraParameters() {
        if (virtuoso) {
            return Map.of(PARAM_VIRTUOSO_TIMEOUT, Long.toString(properties.getTimeout().toMillis()));
        }
        return Map.of();
    }

    /**
     * Sends one proxied request and post-processes the answer. Before the first request carrying a body, a bodiless
     * request primes the Digest auth cache, because Virtuoso drops unauthenticated requests that carry a body instead
     * of answering 401. If such a request still fails that way (e.g. after the server nonce expired), the cache is
     * primed again and the request retried once.
     */
    public ResponseEntity<byte[]> forward(Supplier<ResponseEntity<byte[]>> request) {
        if (virtuoso && !authPrimed.get()) {
            primeAuth();
        }
        ResponseEntity<byte[]> response;
        try {
            response = request.get();
        }
        catch (ResourceAccessException exception) {
            if (virtuoso && exception.getCause() instanceof NoHttpResponseException) {
                primeAuth();
                response = callWithTimeoutHandling(request);
            }
            else {
                throw translate(exception);
            }
        }
        return postProcess(response);
    }

    private ResponseEntity<byte[]> callWithTimeoutHandling(Supplier<ResponseEntity<byte[]>> request) {
        try {
            return request.get();
        }
        catch (ResourceAccessException exception) {
            throw translate(exception);
        }
    }

    private ResponseStatusException translate(ResourceAccessException exception) {
        if (exception.getCause() instanceof SocketTimeoutException) {
            return timeoutException();
        }
        log.warn("SPARQL proxy could not reach the triple store: {}", exception.getMessage());
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Triple store unavailable");
    }

    private ResponseStatusException timeoutException() {
        return new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                "Query exceeded the time limit of " + properties.getTimeout().toSeconds() + " s");
    }

    private ResponseEntity<byte[]> postProcess(ResponseEntity<byte[]> response) {
        if (!virtuoso) {
            return response;
        }
        if (response.getStatusCode().value() == HttpStatus.PARTIAL_CONTENT.value()
                && VIRTUOSO_TIMEOUT_STATE.equals(response.getHeaders().getFirst(HEADER_VIRTUOSO_SQL_STATE))) {
            throw timeoutException();
        }
        final HttpHeaders headers = new HttpHeaders();
        response.getHeaders().forEach((name, values) -> {
            for (String prefix : VIRTUOSO_HEADER_PREFIXES) {
                if (name.regionMatches(true, 0, prefix, 0, prefix.length())) {
                    return;
                }
            }
            headers.addAll(name, values);
        });
        return ResponseEntity.status(response.getStatusCode()).headers(headers).body(response.getBody());
    }

    private synchronized void primeAuth() {
        final URI askUri = UriComponentsBuilder.fromUriString(endpointUrl)
                .queryParam(SparqlProxyController.PARAM_QUERY, "ASK {}")
                .encode()
                .build()
                .toUri();
        try {
            restClient.get().uri(askUri).retrieve().toBodilessEntity();
            authPrimed.set(true);
        }
        catch (RestClientException exception) {
            log.warn("SPARQL proxy could not log in to Virtuoso as '{}': {}",
                    properties.getPublicUsername(), exception.getMessage());
        }
    }

    private static HttpComponentsClientHttpRequestFactory requestFactory(
            URI credentialsTarget, String username, String password, Duration responseTimeout
    ) {
        final ConnectionConfig connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                .setSocketTimeout(Timeout.of(responseTimeout))
                .build();
        final var builder = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDefaultConnectionConfig(connectionConfig)
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(Timeout.of(responseTimeout))
                        .build());
        if (credentialsTarget != null) {
            final BasicCredentialsProvider credentialsProvider = new BasicCredentialsProvider();
            credentialsProvider.setCredentials(
                    new AuthScope(credentialsTarget.getHost(), credentialsTarget.getPort()),
                    new UsernamePasswordCredentials(username, password.toCharArray())
            );
            builder.setDefaultCredentialsProvider(credentialsProvider);
        }
        final CloseableHttpClient httpClient = builder.build();
        final HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(httpClient);
        if (credentialsTarget != null) {
            // share one auth cache across requests so Digest auth, once negotiated, is sent pre-emptively
            final AuthCache authCache = new BasicAuthCache();
            factory.setHttpContextFactory((method, uri) -> {
                final HttpClientContext context = HttpClientContext.create();
                context.setAuthCache(authCache);
                return context;
            });
        }
        return factory;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
