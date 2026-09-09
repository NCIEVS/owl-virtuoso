package gov.nih.nci.owlvirtuoso;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.util.Arrays;
import java.util.List;

import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.repository.sparql.SPARQLRepository;
import org.junit.Test;
import org.semanticweb.owlapi.model.AddAxiom;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyChange;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.RemoveAxiom;

/**
 * On-demand round-trip against a real Virtuoso (the same RDF4J {@code SPARQLRepository} the server
 * uses). Skipped unless an endpoint is supplied, and it only touches a dedicated test graph:
 *
 *   mvn test -Dvirtuoso.endpoint=http://localhost:8890/sparql
 *
 * Proves the skolemized DELETE matches the INSERT on the actual store, not just in-memory RDF4J.
 */
public class VirtuosoIntegrationTest {

    private static final String NS = "http://ncicb.nci.nih.gov/xml/owl/EVS/Thesaurus.owl#";
    private static final String TEST_GRAPH = "urn:owl-virtuoso-test";

    @Test
    public void addRemoveRoundTripsAgainstRealVirtuoso() throws Exception {
        String endpoint = System.getProperty("virtuoso.endpoint");
        assumeTrue("set -Dvirtuoso.endpoint=<url> to run", endpoint != null && !endpoint.isEmpty());

        Repository repo = new SPARQLRepository(endpoint);
        repo.initialize();
        try {
            clearTestGraph(repo);
            SparqlStore store = new SparqlStore(repo, TEST_GRAPH);

            OWLOntologyManager m = ChangesetRdf.newManager();
            OWLDataFactory df = m.getOWLDataFactory();
            OWLClass a = df.getOWLClass(IRI.create(NS + "TestA"));
            OWLClass b = df.getOWLClass(IRI.create(NS + "TestB"));
            OWLObjectProperty r = df.getOWLObjectProperty(IRI.create(NS + "R123"));
            OWLAxiom axiom = df.getOWLSubClassOfAxiom(a, df.getOWLObjectSomeValuesFrom(r, b));
            OWLOntology o = m.createOntology();

            RdfChangeSet insert = ChangesetRdf.transform(changes(new AddAxiom(o, axiom)));
            store.apply(insert);
            assertEquals("triples inserted into Virtuoso", insert.toInsert().size(), store.size());

            store.apply(ChangesetRdf.transform(changes(new RemoveAxiom(o, axiom))));
            assertEquals("skolemized DELETE matched the INSERT in Virtuoso", 0L, store.size());
        } finally {
            clearTestGraph(repo);
            repo.shutDown();
        }
    }

    private static List<OWLOntologyChange> changes(OWLOntologyChange change) {
        return Arrays.asList(change);
    }

    private static void clearTestGraph(Repository repo) {
        try (RepositoryConnection conn = repo.getConnection()) {
            conn.prepareUpdate(QueryLanguage.SPARQL, "CLEAR GRAPH <" + TEST_GRAPH + ">").execute();
        }
    }
}
