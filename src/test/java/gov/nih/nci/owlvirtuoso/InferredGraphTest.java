package gov.nih.nci.owlvirtuoso;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLOntologyManager;

/**
 * Proof that a classification result can be materialized into its own inferred named graph as a
 * derived projection: the inferred direct-subclass edges land as triples with a revision marker, and
 * re-running (a re-classify at a later revision) fully replaces the old edges and advances the marker.
 * Runs against an in-memory RDF4J SPARQL engine, so it is CI-safe.
 */
public class InferredGraphTest {

    private static final String NS = "http://ncicb.nci.nih.gov/xml/owl/EVS/Thesaurus.owl#";
    private static final String INFERRED_GRAPH = "http://ncicb.nci.nih.gov/xml/owl/EVS/byCode/inferred";
    private static final String SUBCLASS_OF = "http://www.w3.org/2000/01/rdf-schema#subClassOf";

    private final OWLOntologyManager m = ChangesetRdf.newManager();
    private final OWLDataFactory df = m.getOWLDataFactory();
    private final OWLClass a = df.getOWLClass(IRI.create(NS + "A"));
    private final OWLClass b = df.getOWLClass(IRI.create(NS + "B"));
    private final OWLClass c = df.getOWLClass(IRI.create(NS + "C"));

    private Repository repo;
    private SparqlStore store;

    @Before
    public void setUp() {
        repo = new SailRepository(new MemoryStore());
        repo.initialize();
        store = new SparqlStore(repo, INFERRED_GRAPH);
    }

    @After
    public void tearDown() {
        repo.shutDown();
    }

    private Triple subClassOf(OWLClass sub, OWLClass sup) {
        return new Triple("<" + sub.getIRI() + ">", "<" + SUBCLASS_OF + ">", "<" + sup.getIRI() + ">");
    }

    @Test
    public void materializesInferredEdgesWithMarker() {
        store.replaceGraph(ChangesetRdf.insertsFor(Arrays.asList(
                df.getOWLSubClassOfAxiom(b, a),
                df.getOWLSubClassOfAxiom(c, a))), 5);

        assertTrue(store.contains(subClassOf(b, a)));
        assertTrue(store.contains(subClassOf(c, a)));
        assertEquals(2, store.size());
        assertEquals(5, store.lastAppliedRevision());
    }

    @Test
    public void reclassifyReplacesOldEdgesAndAdvancesMarker() {
        store.replaceGraph(ChangesetRdf.insertsFor(Arrays.asList(df.getOWLSubClassOfAxiom(b, a))), 5);
        assertTrue(store.contains(subClassOf(b, a)));

        // A later re-classify moves b under c; the graph must reflect only the new hierarchy.
        store.replaceGraph(ChangesetRdf.insertsFor(Arrays.asList(df.getOWLSubClassOfAxiom(b, c))), 9);

        assertFalse(store.contains(subClassOf(b, a)));
        assertTrue(store.contains(subClassOf(b, c)));
        assertEquals(1, store.size());
        assertEquals(9, store.lastAppliedRevision());
    }
}
