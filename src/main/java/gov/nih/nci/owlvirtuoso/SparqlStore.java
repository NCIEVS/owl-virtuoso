package gov.nih.nci.owlvirtuoso;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.TupleQueryResult;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;

/**
 * Applies a changeset's RDF effect to a SPARQL 1.1 store (Virtuoso in production, an in-memory
 * RDF4J store in tests) as a single Update per commit: {@code DELETE DATA} then {@code INSERT DATA}
 * into the project's named graph. Because {@link ChangesetRdf} skolemizes blank nodes, the delete
 * for a removed axiom matches the insert made when it was added.
 *
 * <p>This is the server-only write path. The endpoint and graph come from the metaproject project
 * the server runs against (endpoint = {@code TRIPLESTORE} config property; graph = project
 * {@code namespace/name}), never from client preferences.
 */
public final class SparqlStore {

    private final Repository repository;
    private final String graphIri;

    public SparqlStore(Repository repository, String graphIri) {
        this.repository = repository;
        this.graphIri = graphIri;
    }

    /** Sentinel for "no revision applied yet" / "do not touch the marker". */
    public static final long NO_REVISION = -1L;

    private static final String META_GRAPH = "urn:owl-virtuoso:meta";
    private static final String LAST_REVISION = "urn:owl-virtuoso:lastAppliedRevision";
    private static final String XSD_INTEGER = "http://www.w3.org/2001/XMLSchema#integer";

    // Virtuoso's SPARQL compiler exhausts memory (SP030) on very large INSERT DATA statements, so a
    // from-scratch projection is inserted in batches of at most this many triples per Update.
    private static final int MAX_INSERT_BATCH = 500;

    // A DROP/CLEAR of a multi-million-triple graph exceeds Virtuoso's anytime timeout and returns
    // partial results, leaving the graph partly populated. dropGraph instead deletes a fixed,
    // server-selected slice per Update (each bounded delete completes well within the timeout) and
    // loops until the graph is empty. The cap only guards against a non-terminating loop; each batch
    // provably removes up to this many triples, so it is never reached in practice.
    private static final int DELETE_BATCH = 100000;
    private static final int MAX_DELETE_BATCHES = 100000;

    /** Apply a changeset without advancing the revision marker (e.g. tests). */
    public void apply(RdfChangeSet changes) {
        apply(changes, NO_REVISION);
    }

    /**
     * Empty the project's named graph (server-only). Used before a full reload of the graph from a
     * freshly-written snapshot (squash / disaster recovery); the revision marker lives in a separate
     * meta graph and is not touched here.
     */
    public void clearGraph() {
        try (RepositoryConnection conn = repository.getConnection()) {
            conn.prepareUpdate(QueryLanguage.SPARQL, "CLEAR SILENT GRAPH <" + graphIri + ">").execute();
        }
    }

    /**
     * Fully remove the project's graph when the project itself is deleted (not merely rebuilt): drop
     * the named graph and delete its last-applied-revision marker from the meta graph, so no orphaned
     * triples or stale marker survive. Unlike {@link #clearGraph()} this also removes the marker.
     */
    public void dropGraph() {
        String deleteBatch = "DELETE { GRAPH <" + graphIri + "> { ?s ?p ?o } } WHERE { "
            + "{ SELECT ?s ?p ?o WHERE { GRAPH <" + graphIri + "> { ?s ?p ?o } } LIMIT "
            + DELETE_BATCH + " } }";
        String probe = "SELECT ?s WHERE { GRAPH <" + graphIri + "> { ?s ?p ?o } } LIMIT 1";
        try (RepositoryConnection conn = repository.getConnection()) {
            int batches = 0;
            while (batches < MAX_DELETE_BATCHES && hasRows(conn, probe)) {
                conn.prepareUpdate(QueryLanguage.SPARQL, deleteBatch).execute();
                batches++;
            }
            // The revision marker is a single statement in the small meta graph -- drop it directly.
            conn.prepareUpdate(QueryLanguage.SPARQL,
                "DELETE WHERE { GRAPH <" + META_GRAPH + "> { <" + graphIri + "> <" + LAST_REVISION + "> ?r } }")
                .execute();
        }
    }

    private boolean hasRows(RepositoryConnection conn, String selectLimit1) {
        TupleQueryResult r = conn.prepareTupleQuery(QueryLanguage.SPARQL, selectLimit1).evaluate();
        try {
            return r.hasNext();
        } finally {
            r.close();
        }
    }

    /**
     * Apply the changeset as one SPARQL Update (delete-then-insert) into the named graph and, if a
     * revision is given, advance the last-applied-revision marker as the final operation of the same
     * request. Writing the marker last means a mid-request failure leaves it behind head, so the next
     * startup replays the (idempotent) changesets from marker+1 — the recovery model from the
     * server-as-transaction-boundary decision.
     */
    public void apply(RdfChangeSet changes, long revision) {
        String update = buildUpdate(changes, revision);
        if (update.isEmpty()) {
            return;
        }
        try (RepositoryConnection conn = repository.getConnection()) {
            conn.prepareUpdate(QueryLanguage.SPARQL, update).execute();
        }
    }

    /**
     * Materialize a derived projection into the named graph: empty it, then insert the changeset and
     * set the revision marker. For a graph rebuilt from scratch on demand (e.g. the inferred hierarchy
     * after a classify) rather than advanced incrementally. The inserts are chunked to stay under
     * Virtuoso's statement-size limit, and the marker is written last, so a failure partway leaves a
     * stale marker behind head and the next rebuild simply overwrites -- the projection is derived,
     * never a source of truth.
     */
    public void replaceGraph(RdfChangeSet inserts, long revision) {
        clearGraph();
        List<Triple> triples = new ArrayList<>(inserts.toInsert());
        for (int i = 0; i < triples.size(); i += MAX_INSERT_BATCH) {
            Set<Triple> batch = new LinkedHashSet<>(
                triples.subList(i, Math.min(i + MAX_INSERT_BATCH, triples.size())));
            apply(new RdfChangeSet(batch, Collections.<Triple>emptySet()));
        }
        // Advance the marker as a final, separate op once every batch has landed.
        apply(new RdfChangeSet(Collections.<Triple>emptySet(), Collections.<Triple>emptySet()), revision);
    }

    /** The single SPARQL Update string for this changeset (delete, insert, then marker). */
    String buildUpdate(RdfChangeSet changes, long revision) {
        StringBuilder sb = new StringBuilder();
        appendData(sb, "DELETE DATA", changes.toDelete());
        appendData(sb, "INSERT DATA", changes.toInsert());
        if (revision != NO_REVISION) {
            appendRevisionMarker(sb, revision);
        }
        return sb.toString();
    }

    private void appendRevisionMarker(StringBuilder sb, long revision) {
        if (sb.length() > 0) {
            sb.append(";\n");
        }
        sb.append("DELETE WHERE { GRAPH <").append(META_GRAPH).append("> { <").append(graphIri)
            .append("> <").append(LAST_REVISION).append("> ?r } };\n");
        sb.append("INSERT DATA { GRAPH <").append(META_GRAPH).append("> { <").append(graphIri)
            .append("> <").append(LAST_REVISION).append("> \"").append(revision)
            .append("\"^^<").append(XSD_INTEGER).append("> } }");
    }

    /** The highest revision fully applied to this graph, or {@link #NO_REVISION} if none. */
    public long lastAppliedRevision() {
        String q = "SELECT ?r WHERE { GRAPH <" + META_GRAPH + "> { <" + graphIri + "> <"
            + LAST_REVISION + "> ?r } }";
        try (RepositoryConnection conn = repository.getConnection()) {
            TupleQueryResult r = conn.prepareTupleQuery(QueryLanguage.SPARQL, q).evaluate();
            try {
                return r.hasNext() ? Long.parseLong(r.next().getValue("r").stringValue()) : NO_REVISION;
            } finally {
                r.close();
            }
        }
    }

    private void appendData(StringBuilder sb, String op, Set<Triple> triples) {
        if (triples.isEmpty()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(";\n");
        }
        sb.append(op).append(" { GRAPH <").append(graphIri).append("> {\n");
        for (Triple t : triples) {
            sb.append("  ").append(t.toNTriple()).append('\n');
        }
        sb.append("} }");
    }

    /** Test/diagnostic helper: is this triple present in the named graph? */
    boolean contains(Triple t) {
        String ask = "ASK { GRAPH <" + graphIri + "> { " + t.toNTriple() + " } }";
        try (RepositoryConnection conn = repository.getConnection()) {
            return conn.prepareBooleanQuery(QueryLanguage.SPARQL, ask).evaluate();
        }
    }

    /** Test/diagnostic helper: number of triples in the named graph. */
    long size() {
        String q = "SELECT (COUNT(*) AS ?n) WHERE { GRAPH <" + graphIri + "> { ?s ?p ?o } }";
        try (RepositoryConnection conn = repository.getConnection()) {
            TupleQueryResult r = conn.prepareTupleQuery(QueryLanguage.SPARQL, q).evaluate();
            try {
                return r.hasNext() ? Long.parseLong(r.next().getValue("n").stringValue()) : 0L;
            } finally {
                r.close();
            }
        }
    }
}
