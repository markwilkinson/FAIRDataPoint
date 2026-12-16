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

import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.query.Dataset;
import org.eclipse.rdf4j.query.MalformedQueryException;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.algebra.Distinct;
import org.eclipse.rdf4j.query.algebra.FunctionCall;
import org.eclipse.rdf4j.query.algebra.Projection;
import org.eclipse.rdf4j.query.algebra.ProjectionElem;
import org.eclipse.rdf4j.query.algebra.QueryRoot;
import org.eclipse.rdf4j.query.algebra.Service;
import org.eclipse.rdf4j.query.algebra.Slice;
import org.eclipse.rdf4j.query.algebra.StatementPattern;
import org.eclipse.rdf4j.query.algebra.TupleExpr;
import org.eclipse.rdf4j.query.algebra.Var;
import org.eclipse.rdf4j.query.algebra.helpers.AbstractQueryModelVisitor;
import org.eclipse.rdf4j.query.parser.ParsedQuery;
import org.eclipse.rdf4j.query.parser.ParsedTupleQuery;
import org.eclipse.rdf4j.query.parser.QueryParserUtil;
import org.fairdatateam.fairdatapoint.common.error.ValidationException;

import java.util.List;
import java.util.Locale;

import static org.fairdatateam.fairdatapoint.search.SparqlQueryValidator.MESSAGE_INVALID_QUERY;

/**
 * Extra checks for queries from the public, anonymous SPARQL proxy (fork-only). Runs after upstream's
 * {@link SparqlQueryValidator}, which already rejects updates and malformed queries.
 *
 * <ul>
 *   <li>Rejects {@code SERVICE} (federated query): it would make the triple store fetch arbitrary URLs from inside
 *   the back-end network.</li>
 *   <li>Rejects Virtuoso {@code sql:} function calls, which run SQL stored procedures (user and permission
 *   management among them). Virtuoso already refuses them for the read-only public account; this is a second
 *   layer. {@code bif:} built-ins stay allowed (e.g. {@code bif:contains} for full-text search): Virtuoso blocks the
 *   dangerous ones for that account.</li>
 *   <li>Virtuoso answers exactly {@code SELECT DISTINCT ?g WHERE { GRAPH ?g { ?s ?p ?o } }} (optionally with LIMIT or
 *   OFFSET) from its internal list of graph names without checking graph permissions, so it would list the names
 *   of DRAFT graphs (not their content). Verified on Virtuoso 7.2.17, 2026-12-16; adding {@code ORDER BY ?g}
 *   avoids that code path and gives the same rows. For that shape only, the query is rewritten with ORDER BY.</li>
 * </ul>
 */
public final class PublicSparqlQueryGuard {

    public static final String MESSAGE_SERVICE_DENIED = "SERVICE (federated query) is not allowed";

    public static final String MESSAGE_SQL_DENIED = "Virtuoso sql: procedure calls are not allowed";

    /** Virtuoso's {@code sql:} functions call SQL stored procedures; its IRIs come in both of these forms. */
    private static final String VIRTUOSO_SQL_PREFIX = "sql:";

    private static final String VIRTUOSO_SQL_NAMESPACE = "http://www.openlinksw.com/schemas/sql#";

    private PublicSparqlQueryGuard() {
    }

    /**
     * Returns the query to forward: the same text, or a rewritten equivalent.
     *
     * @throws ValidationException if the query must not be forwarded
     */
    public static String check(String query) {
        final ParsedQuery parsedQuery;
        try {
            parsedQuery = QueryParserUtil.parseQuery(QueryLanguage.SPARQL, query, null);
        }
        catch (MalformedQueryException exception) {
            throw new ValidationException(MESSAGE_INVALID_QUERY);
        }
        if (containsService(parsedQuery.getTupleExpr())) {
            throw new ValidationException(MESSAGE_SERVICE_DENIED);
        }
        if (callsSqlProcedure(parsedQuery.getTupleExpr())) {
            throw new ValidationException(MESSAGE_SQL_DENIED);
        }
        if (parsedQuery instanceof ParsedTupleQuery) {
            final String rewritten = rewriteBareGraphListing(parsedQuery.getTupleExpr(), parsedQuery.getDataset());
            if (rewritten != null) {
                return rewritten;
            }
        }
        return query;
    }

    private static boolean containsService(TupleExpr tupleExpr) {
        final boolean[] found = {false};
        tupleExpr.visit(new AbstractQueryModelVisitor<RuntimeException>() {
            @Override
            public void meet(Service node) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static boolean callsSqlProcedure(TupleExpr tupleExpr) {
        final boolean[] found = {false};
        tupleExpr.visit(new AbstractQueryModelVisitor<RuntimeException>() {
            @Override
            public void meet(FunctionCall node) {
                final String uri = node.getURI().toLowerCase(Locale.ROOT);
                if (uri.startsWith(VIRTUOSO_SQL_PREFIX) || uri.startsWith(VIRTUOSO_SQL_NAMESPACE)) {
                    found[0] = true;
                }
                super.meet(node);
            }
        });
        return found[0];
    }

    /**
     * If the query is exactly the leaking shape, returns an equivalent query with ORDER BY; otherwise null.
     */
    private static String rewriteBareGraphListing(TupleExpr root, Dataset dataset) {
        TupleExpr node = root instanceof QueryRoot queryRoot ? queryRoot.getArg() : root;
        Slice slice = null;
        if (node instanceof Slice sliceNode) {
            slice = sliceNode;
            node = sliceNode.getArg();
        }
        final String graphVariable = bareGraphListingVariable(node);
        if (graphVariable == null) {
            return null;
        }
        return orderedGraphListing(graphVariable, dataset, slice);
    }

    /**
     * The graph variable if the node is {@code DISTINCT ?g} over a single {@code GRAPH ?g { ?s ?p ?o }} pattern
     * with only variables; otherwise null.
     */
    private static String bareGraphListingVariable(TupleExpr node) {
        if (!(node instanceof Distinct distinct) || !(distinct.getArg() instanceof Projection projection)
                || !(projection.getArg() instanceof StatementPattern pattern)) {
            return null;
        }
        final List<ProjectionElem> elements = projection.getProjectionElemList().getElements();
        final Var graph = pattern.getContextVar();
        if (elements.size() != 1 || graph == null || pattern.getScope() != StatementPattern.Scope.NAMED_CONTEXTS
                || !onlyVariables(pattern)) {
            return null;
        }
        final ProjectionElem element = elements.get(0);
        final boolean projectsGraph = graph.getName().equals(element.getName())
                && element.getProjectionAlias().map(alias -> alias.equals(graph.getName())).orElse(true);
        return projectsGraph ? graph.getName() : null;
    }

    private static boolean onlyVariables(StatementPattern pattern) {
        return !pattern.getContextVar().hasValue() && !pattern.getSubjectVar().hasValue()
                && !pattern.getPredicateVar().hasValue() && !pattern.getObjectVar().hasValue();
    }

    private static String orderedGraphListing(String graphVariable, Dataset dataset, Slice slice) {
        final String g = "?" + graphVariable;
        final StringBuilder rewritten = new StringBuilder("SELECT DISTINCT ").append(g);
        if (dataset != null) {
            for (IRI iri : dataset.getDefaultGraphs()) {
                rewritten.append(" FROM <").append(iri.stringValue()).append('>');
            }
            for (IRI iri : dataset.getNamedGraphs()) {
                rewritten.append(" FROM NAMED <").append(iri.stringValue()).append('>');
            }
        }
        // triple variables derived from the graph variable's name, so they can never collide with it
        rewritten.append(" WHERE { GRAPH ").append(g).append(" { ").append(g).append("_s ").append(g).append("_p ")
                .append(g).append("_o } } ORDER BY ").append(g);
        if (slice != null && slice.getLimit() >= 0) {
            rewritten.append(" LIMIT ").append(slice.getLimit());
        }
        if (slice != null && slice.getOffset() >= 0) {
            rewritten.append(" OFFSET ").append(slice.getOffset());
        }
        return rewritten.toString();
    }
}
