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

import org.fairdatateam.fairdatapoint.common.error.ValidationException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class PublicSparqlQueryGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * WHERE { SERVICE <http://example.org/sparql> { ?s ?p ?o } }",
            "SELECT * WHERE { ?s ?p ?o OPTIONAL { SERVICE SILENT <http://mongo:27017/> { ?s ?q ?r } } }",
            "ASK { SERVICE <http://example.org/sparql> { ?s ?p ?o } }",
    })
    public void serviceIsDenied(String query) {
        assertThatThrownBy(() -> PublicSparqlQueryGuard.check(query))
                .isInstanceOf(ValidationException.class)
                .hasMessage(PublicSparqlQueryGuard.MESSAGE_SERVICE_DENIED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "PREFIX sql: <sql:> SELECT (sql:USER_CREATE(\"x\", \"y\") AS ?r) WHERE {}",
            "PREFIX s: <http://www.openlinksw.com/schemas/sql#> SELECT * WHERE { ?a ?b ?c FILTER(s:RDF_X(?a)) }",
            "PREFIX sql: <SQL:> SELECT * WHERE { BIND(sql:RDF_GRAPH_USER_PERMS_SET(\"g\", \"u\", 1) AS ?r) }",
    })
    public void sqlProcedureCallsAreDenied(String query) {
        assertThatThrownBy(() -> PublicSparqlQueryGuard.check(query))
                .isInstanceOf(ValidationException.class)
                .hasMessage(PublicSparqlQueryGuard.MESSAGE_SQL_DENIED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "PREFIX bif: <bif:> SELECT ?s WHERE { ?s ?p ?o . ?o bif:contains \"rare\" }",
            "PREFIX bif: <http://www.openlinksw.com/schemas/bif#> SELECT (bif:upper(\"a\") AS ?x) WHERE {}",
    })
    public void bifFunctionsAreLeftToVirtuoso(String query) {
        assertThat(PublicSparqlQueryGuard.check(query)).isEqualTo(query);
    }

    /**
     * The exact shapes that made Virtuoso list draft graph names (verified live, 2026-12-16) get ORDER BY.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT DISTINCT ?g WHERE { GRAPH ?g { ?s ?p ?o } }"
                    + "|SELECT DISTINCT ?g WHERE { GRAPH ?g { ?g_s ?g_p ?g_o } } ORDER BY ?g",
            "select distinct ?x { graph ?x { ?a ?b ?c } }"
                    + "|SELECT DISTINCT ?x WHERE { GRAPH ?x { ?x_s ?x_p ?x_o } } ORDER BY ?x",
            "SELECT DISTINCT ?g WHERE { GRAPH ?g { ?s ?p ?o } } LIMIT 5 OFFSET 2"
                    + "|SELECT DISTINCT ?g WHERE { GRAPH ?g { ?g_s ?g_p ?g_o } } ORDER BY ?g LIMIT 5 OFFSET 2",
            "SELECT DISTINCT ?g FROM NAMED <http://ex.org/a> WHERE { GRAPH ?g { ?s ?p ?o } }"
                    + "|SELECT DISTINCT ?g FROM NAMED <http://ex.org/a> WHERE { GRAPH ?g { ?g_s ?g_p ?g_o } } "
                    + "ORDER BY ?g",
    })
    public void bareGraphListingGetsOrderBy(String query, String expected) {
        assertThat(PublicSparqlQueryGuard.check(query)).isEqualTo(expected);
    }

    /**
     * Shapes Virtuoso answered correctly (with permissions) are forwarded unchanged.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * WHERE { ?s ?p ?o }",
            "SELECT DISTINCT ?g ?s WHERE { GRAPH ?g { ?s ?p ?o } }",
            "SELECT DISTINCT ?g WHERE { GRAPH ?g { ?s ?p ?o } } ORDER BY ?g",
            "SELECT REDUCED ?g WHERE { GRAPH ?g { ?s ?p ?o } }",
            "SELECT ?g WHERE { GRAPH ?g { ?s ?p ?o } } GROUP BY ?g",
            "SELECT DISTINCT ?g WHERE { GRAPH ?g { ?s a ?t } }",
            "SELECT DISTINCT ?s WHERE { GRAPH ?g { ?s ?p ?o } }",
            "SELECT (COUNT(DISTINCT ?g) AS ?n) WHERE { GRAPH ?g { ?s ?p ?o } }",
            "CONSTRUCT { ?s ?p ?o } WHERE { GRAPH ?g { ?s ?p ?o } }",
    })
    public void otherQueriesAreUnchanged(String query) {
        assertThat(PublicSparqlQueryGuard.check(query)).isEqualTo(query);
    }
}
