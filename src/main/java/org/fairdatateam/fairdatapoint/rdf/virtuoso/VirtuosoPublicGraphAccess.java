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
package org.fairdatateam.fairdatapoint.rdf.virtuoso;

import lombok.extern.slf4j.Slf4j;
import org.eclipse.rdf4j.common.exception.RDF4JException;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.query.TupleQueryResult;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.rio.helpers.NTriplesUtil;
import org.fairdatateam.fairdatapoint.rdf.RdfRepositoryProperties;
import org.fairdatateam.fairdatapoint.rdf.metadata.Metadata;
import org.fairdatateam.fairdatapoint.rdf.metadata.MetadataState;
import org.fairdatateam.fairdatapoint.rdf.metadata.MetadataStateListener;
import org.fairdatateam.fairdatapoint.rdf.metadata.MetadataStateRepository;
import org.fairdatateam.fairdatapoint.rdf.vocabulary.FDP;
import org.fairdatateam.fairdatapoint.search.SparqlProxyProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Keeps Virtuoso's read permissions for the public SPARQL proxy user in step with publication (fork-only).
 *
 * <p>Each FDP metadata resource lives in its own named graph, named by the resource's URI. The public user
 * ({@code sparql-proxy.public-username}) may only run SELECT-type queries (Virtuoso role SPARQL_SELECT) and has no
 * default read permission on any graph; this class grants it read on the graph of every PUBLISHED metadata resource
 * (a graph the FDP wrote, which states its own {@code fdp-o:metadataIdentifier}) and removes it for everything else
 * it has a record of. Graphs the FDP does not know about (for example data written into the same Virtuoso by
 * other tools) are never granted. So anonymous callers can read exactly the published metadata, enforced by
 * Virtuoso itself, whatever query they send.</p>
 *
 * <ul>
 *   <li>On startup it creates the user if needed (or resets its password to the configured one), gives it the
 *   SPARQL_SELECT role, sets its default graph permission to none, then re-syncs all graph permissions. This also
 *   brings existing installs into line without a manual step.</li>
 *   <li>After every recorded state change it grants or revokes that one graph.</li>
 * </ul>
 *
 * <p>All calls go through the FDP's existing administrative SPARQL connection, as Virtuoso SQL procedures invoked
 * with the {@code sql:} prefix. Failures are logged, never thrown: a resource whose grant failed is simply not
 * visible through the public proxy until the next startup (it fails closed).</p>
 *
 * <p>Not covered: graphs written by index mode (harvested FDPs have no DRAFT/PUBLISHED state), so they are not
 * visible through the proxy. Sextans does not run the FDP as an index.</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(value = "instance.sparqlProxyEnabled", havingValue = "true")
public class VirtuosoPublicGraphAccess implements MetadataStateListener {

    private static final Pattern SAFE_USERNAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    private static final String ROLE_SPARQL_SELECT = "SPARQL_SELECT";

    /** Virtuoso's error when the role is already granted; harmless on re-runs. */
    private static final String ERROR_ROLE_ALREADY_GRANTED = "U0013";

    private static final int PERMISSION_READ = 1;

    private static final int PERMISSION_NONE = 0;

    private static final int BATCH_SIZE = 200;

    /** The graph IRI from the VALUES clause, as a string argument. */
    private static final String GRAPH_ARGUMENT = "STR(?g)";

    private static final String NOT_SET_UP = "; public SPARQL access is not set up";

    private final Repository repository;

    private final MetadataStateRepository metadataStateRepository;

    private final SparqlProxyProperties properties;

    private final boolean active;

    /**
     * Constructor
     */
    public VirtuosoPublicGraphAccess(
            Repository repository,
            RdfRepositoryProperties repositoryProperties,
            MetadataStateRepository metadataStateRepository,
            SparqlProxyProperties properties
    ) {
        this.repository = repository;
        this.metadataStateRepository = metadataStateRepository;
        this.properties = properties;
        this.active = repositoryProperties.getType() == RdfRepositoryProperties.TYPE_VIRTUOSO
                && isUsable(properties, repositoryProperties);
    }

    private static boolean isUsable(SparqlProxyProperties properties, RdfRepositoryProperties repositoryProperties) {
        final String username = properties.getPublicUsername();
        if (properties.getPublicPassword() == null || properties.getPublicPassword().isBlank()) {
            // SparqlProxyBackend already logs that the proxy is unavailable
            return false;
        }
        if (username == null || !SAFE_USERNAME.matcher(username).matches()) {
            log.error("sparql-proxy.public-username must be letters, digits and underscores{}", NOT_SET_UP);
            return false;
        }
        // USER_CREATE resets the password of an existing account, so never point it at a real one
        final String adminUsername = repositoryProperties.getVirtuoso().getUsername();
        if ("dba".equals(username.toLowerCase(Locale.ROOT))
                || adminUsername != null && adminUsername.equalsIgnoreCase(username)) {
            log.error("sparql-proxy.public-username must be a dedicated account, not '{}'{}", username, NOT_SET_UP);
            return false;
        }
        return true;
    }

    /**
     * Sets up the public user and re-syncs every graph's permission. Runs once the application (including its
     * migrations) has started.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!active) {
            return;
        }
        try {
            ensurePublicUser();
            syncAll();
        }
        catch (RDF4JException | DataAccessException exception) {
            log.error("Could not set up public SPARQL access in Virtuoso; /search/sparql will not return metadata "
                    + "until this succeeds (it is retried on the next start): {}", exception.getMessage());
        }
    }

    @Override
    public void onStateRecorded(String metadataUri, MetadataState state) {
        if (!active) {
            return;
        }
        try {
            final List<String> graph = List.of(metadataUri);
            if (state == MetadataState.PUBLISHED && !fdpMetadataGraphs(graph).isEmpty()) {
                setPermission(graph, PERMISSION_READ);
            }
            else {
                setPermission(graph, PERMISSION_NONE);
            }
        }
        catch (RDF4JException exception) {
            log.error("Could not update public SPARQL access for {} ({}): {}", metadataUri, state,
                    exception.getMessage());
        }
    }

    private void ensurePublicUser() {
        final String user = literal(properties.getPublicUsername());
        executeSingle(procedureCall("USER_CREATE", user, literal(properties.getPublicPassword())));
        try {
            executeSingle(procedureCall("USER_GRANT_ROLE", user, literal(ROLE_SPARQL_SELECT)));
        }
        catch (RDF4JException exception) {
            if (exception.getMessage() == null || !exception.getMessage().contains(ERROR_ROLE_ALREADY_GRANTED)) {
                throw exception;
            }
        }
        executeSingle(procedureCall("RDF_DEFAULT_USER_PERMS_SET", user, Integer.toString(PERMISSION_NONE)));
    }

    private void syncAll() {
        final List<String> published = new ArrayList<>();
        final List<String> hidden = new ArrayList<>();
        for (Metadata metadata : metadataStateRepository.findAll()) {
            if (metadata.getUri() == null) {
                continue;
            }
            if (metadata.getState() == MetadataState.PUBLISHED) {
                published.add(metadata.getUri());
            }
            else {
                hidden.add(metadata.getUri());
            }
        }
        // Upstream's Rdf_Migration_0002 marks every graph present at first start as PUBLISHED, including
        // Virtuoso's own system graphs and any other data already in a shared store; only real FDP metadata counts.
        final Set<String> readable = fdpMetadataGraphs(published);
        for (String uri : published) {
            if (!readable.contains(uri)) {
                hidden.add(uri);
            }
        }
        setPermission(hidden, PERMISSION_NONE);
        setPermission(new ArrayList<>(readable), PERMISSION_READ);
        log.info("Public SPARQL access synced: {} published metadata graphs readable, {} other graphs hidden",
                readable.size(), hidden.size());
    }

    /**
     * Those of the given graphs that are FDP metadata: graphs the FDP wrote, which always state their own
     * {@code fdp-o:metadataIdentifier}. Excludes system graphs and other tools' data, whatever their recorded state.
     */
    private Set<String> fdpMetadataGraphs(List<String> graphUris) {
        final Set<String> found = new HashSet<>();
        for (int start = 0; start < graphUris.size(); start += BATCH_SIZE) {
            final String query = "SELECT DISTINCT ?g WHERE { "
                    + valuesClause(graphUris.subList(start, Math.min(start + BATCH_SIZE, graphUris.size())))
                    + " GRAPH ?g { ?g " + NTriplesUtil.toNTriplesString(FDP.METADATAIDENTIFIER) + " ?id } }";
            try (RepositoryConnection connection = repository.getConnection();
                 TupleQueryResult result = connection.prepareTupleQuery(query).evaluate()) {
                while (result.hasNext()) {
                    found.add(result.next().getValue("g").stringValue());
                }
            }
        }
        return found;
    }

    private void setPermission(List<String> graphUris, int permission) {
        final String user = literal(properties.getPublicUsername());
        final String call = permission == PERMISSION_NONE
                ? procedureCall("RDF_GRAPH_USER_PERMS_DEL", GRAPH_ARGUMENT, user)
                : procedureCall("RDF_GRAPH_USER_PERMS_SET", GRAPH_ARGUMENT, user, Integer.toString(permission));
        for (int start = 0; start < graphUris.size(); start += BATCH_SIZE) {
            execute("SELECT ?g (" + call + " AS ?r) WHERE { "
                    + valuesClause(graphUris.subList(start, Math.min(start + BATCH_SIZE, graphUris.size()))) + " }");
        }
    }

    private static String valuesClause(List<String> graphUris) {
        final StringBuilder values = new StringBuilder("VALUES ?g { ");
        for (String uri : graphUris) {
            values.append(NTriplesUtil.toNTriplesString(SimpleValueFactory.getInstance().createIRI(uri))).append(' ');
        }
        return values.append('}').toString();
    }

    /** {@code sql:NAME(arg, ...)}: a Virtuoso SQL procedure called from SPARQL. */
    private static String procedureCall(String procedure, String... arguments) {
        return "sql:" + procedure + '(' + String.join(", ", arguments) + ')';
    }

    private void executeSingle(String call) {
        execute("SELECT (" + call + " AS ?r) WHERE {}");
    }

    private void execute(String query) {
        try (RepositoryConnection connection = repository.getConnection();
             TupleQueryResult result = connection.prepareTupleQuery(query).evaluate()) {
            while (result.hasNext()) {
                result.next();
            }
        }
    }

    /** A SPARQL string literal, escaped. */
    private static String literal(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
                + '"';
    }
}
