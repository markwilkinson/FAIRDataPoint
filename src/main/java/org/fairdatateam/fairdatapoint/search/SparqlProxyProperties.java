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
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings for the public SPARQL proxy at /search/sparql (fork-only; the proxy itself is switched on by upstream's
 * {@code instance.sparqlProxyEnabled}).
 *
 * <p>The proxy is open to anonymous users. What they can read is enforced by the triple store, not by this
 * application: on Virtuoso the proxy logs in as a dedicated read-only user ({@link #publicUsername}) that the FDP
 * creates and that can only read the named graphs of PUBLISHED metadata (see
 * {@code org.fairdatateam.fairdatapoint.rdf.virtuoso.VirtuosoPublicGraphAccess}). The FDP's own administrative
 * Virtuoso account is never used for proxied queries.</p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "sparql-proxy")
public class SparqlProxyProperties {

    private static final long DEFAULT_TIMEOUT_SECONDS = 30;

    private static final int DEFAULT_REQUESTS_PER_MINUTE = 20;

    /** Longest a proxied query may run before the caller gets 504 Gateway Timeout. */
    private Duration timeout = Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS);

    /** Most proxied queries accepted per client IP address per minute; 0 or less means no limit. */
    private int requestsPerMinute = DEFAULT_REQUESTS_PER_MINUTE;

    /** Virtuoso only: the read-only account the proxy uses. Created and kept up to date by the FDP. */
    private String publicUsername = "fdp_public";

    /** Virtuoso only: its password. The proxy stays unavailable (and is logged as such) until this is set. */
    private String publicPassword = "";
}
