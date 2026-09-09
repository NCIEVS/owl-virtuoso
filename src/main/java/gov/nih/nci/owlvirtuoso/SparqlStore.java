package gov.nih.nci.owlvirtuoso;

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

    /** Apply the changeset as one SPARQL Update (delete-then-insert) into the named graph. */
    public void apply(RdfChangeSet changes) {
        String update = buildUpdate(changes);
        if (update.isEmpty()) {
            return;
        }
        try (RepositoryConnection conn = repository.getConnection()) {
            conn.prepareUpdate(QueryLanguage.SPARQL, update).execute();
        }
    }

    /** The single SPARQL Update string for this changeset (delete first, then insert). */
    String buildUpdate(RdfChangeSet changes) {
        StringBuilder sb = new StringBuilder();
        appendData(sb, "DELETE DATA", changes.toDelete());
        appendData(sb, "INSERT DATA", changes.toInsert());
        return sb.toString();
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
