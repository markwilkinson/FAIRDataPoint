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

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class SparqlProxyRateLimiterTest {

    /** A clock the test can move forward. */
    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-12-16T12:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static SparqlProxyProperties limit(int requestsPerMinute) {
        final SparqlProxyProperties properties = new SparqlProxyProperties();
        properties.setRequestsPerMinute(requestsPerMinute);
        return properties;
    }

    @Test
    public void allowsUpToTheLimitThenRefusesWithRetryAfter() {
        final MutableClock clock = new MutableClock();
        final SparqlProxyRateLimiter limiter = new SparqlProxyRateLimiter(limit(20), clock);
        for (int i = 0; i < 20; i++) {
            limiter.check("192.0.2.1");
            clock.advance(Duration.ofSeconds(1));
        }
        assertThatThrownBy(() -> limiter.check("192.0.2.1"))
                .isInstanceOfSatisfying(SparqlProxyRateLimiter.TooManyRequestsException.class, exception -> {
                    assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    // the oldest request (t=0) leaves the window at t=60; now is t=20
                    assertThat(exception.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("40");
                });
    }

    @Test
    public void clientsAreCountedSeparately() {
        final SparqlProxyRateLimiter limiter = new SparqlProxyRateLimiter(limit(1), new MutableClock());
        limiter.check("192.0.2.1");
        limiter.check("192.0.2.2");
        assertThatThrownBy(() -> limiter.check("192.0.2.1"))
                .isInstanceOf(SparqlProxyRateLimiter.TooManyRequestsException.class);
    }

    @Test
    public void windowSlides() {
        final MutableClock clock = new MutableClock();
        final SparqlProxyRateLimiter limiter = new SparqlProxyRateLimiter(limit(2), clock);
        limiter.check("192.0.2.1");
        limiter.check("192.0.2.1");
        clock.advance(Duration.ofSeconds(61));
        limiter.check("192.0.2.1");
        limiter.check("192.0.2.1");
    }

    @Test
    public void zeroMeansNoLimit() {
        final SparqlProxyRateLimiter limiter = new SparqlProxyRateLimiter(limit(0), new MutableClock());
        for (int i = 0; i < 1000; i++) {
            limiter.check("192.0.2.1");
        }
    }
}
