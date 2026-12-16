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
package org.fairdatateam.fairdatapoint.migration.triplestore.production;

import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.rio.helpers.NTriplesUtil;

import static java.lang.String.format;

/**
 * Removing statements that a migration has read with getStatements.
 */
final class MigrationStatements {

    private MigrationStatements() {
    }

    /**
     * Removes a statement read with getStatements, from the graph it is in. A SPARQL endpoint repository (Virtuoso)
     * returns statements without their graph, and removing a graph-less statement sends DELETE DATA without GRAPH,
     * which Virtuoso refuses (SP031), so the statement is then deleted from whichever graph holds it.
     */
    static void remove(RepositoryConnection conn, Statement statement) {
        if (statement.getContext() != null) {
            conn.remove(statement);
            return;
        }
        final String triple = format("%s %s %s",
                NTriplesUtil.toNTriplesString(statement.getSubject()),
                NTriplesUtil.toNTriplesString(statement.getPredicate()),
                NTriplesUtil.toNTriplesString(statement.getObject()));
        conn.prepareUpdate(format("DELETE { GRAPH ?g { %1$s } } WHERE { GRAPH ?g { %1$s } }", triple)).execute();
    }
}
