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

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-client-IP limit on proxied SPARQL queries (fork-only): at most
 * {@link SparqlProxyProperties#getRequestsPerMinute()} in any 60-second window. The client IP is the request's remote
 * address, which Tomcat takes from X-Forwarded-For when the request comes through a trusted (internal) reverse proxy.
 */
@Component
@ConditionalOnProperty(value = "instance.sparqlProxyEnabled", havingValue = "true")
public class SparqlProxyRateLimiter {

    static final Duration WINDOW = Duration.ofMinutes(1);

    /** Above this many tracked clients, idle ones are dropped so the map cannot grow without bound. */
    private static final int PRUNE_THRESHOLD = 10_000;

    private final SparqlProxyProperties properties;

    private final Clock clock;

    private final Map<String, Deque<Long>> requestTimes = new ConcurrentHashMap<>();

    /**
     * Constructor
     */
    @Autowired
    public SparqlProxyRateLimiter(SparqlProxyProperties properties) {
        this(properties, Clock.systemUTC());
    }

    SparqlProxyRateLimiter(SparqlProxyProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Records one request from this client, or throws 429 Too Many Requests if it is over the limit.
     */
    public void check(String clientAddress) {
        final int limit = properties.getRequestsPerMinute();
        if (limit <= 0) {
            return;
        }
        final long now = clock.millis();
        final long windowStart = now - WINDOW.toMillis();
        if (requestTimes.size() > PRUNE_THRESHOLD) {
            prune(windowStart);
        }
        final Deque<Long> times = requestTimes.computeIfAbsent(clientAddress, key -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && times.peekFirst() <= windowStart) {
                times.pollFirst();
            }
            if (times.size() >= limit) {
                final long retryAfterSeconds = Math.max(1, (times.peekFirst() - windowStart + 999) / 1000);
                throw new TooManyRequestsException(limit, retryAfterSeconds);
            }
            times.addLast(now);
        }
    }

    private void prune(long windowStart) {
        requestTimes.entrySet().removeIf(entry -> {
            synchronized (entry.getValue()) {
                final Long last = entry.getValue().peekLast();
                return last == null || last <= windowStart;
            }
        });
    }

    /**
     * 429 with a Retry-After header (the base class's headers are read-only).
     */
    static final class TooManyRequestsException extends ResponseStatusException {

        private final transient HttpHeaders headers = new HttpHeaders();

        TooManyRequestsException(int limit, long retryAfterSeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS,
                    "At most " + limit + " SPARQL queries per minute; retry in " + retryAfterSeconds + " s");
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }
}
