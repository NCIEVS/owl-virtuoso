package gov.nih.nci.owlvirtuoso;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.junit.After;
import org.junit.Before;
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
 * End-to-end proof against a real SPARQL 1.1 engine (in-memory RDF4J): applying the add-changeset
 * inserts the skolemized triples, and applying the remove-changeset (rendered in an independent
 * pass) deletes exactly those triples, leaving the graph empty. If skolemization were not
 * deterministic, the DELETE would miss and the graph would not empty.
 */
public class SparqlStoreTest {

    private static final String NS = "http://ncicb.nci.nih.gov/xml/owl/EVS/Thesaurus.owl#";
    private static final String GRAPH = "http://ncicb.nci.nih.gov/xml/owl/EVS/byCode";

    private final OWLOntologyManager m = ChangesetRdf.newManager();
    private final OWLDataFactory df = m.getOWLDataFactory();
    private final OWLClass a = df.getOWLClass(IRI.create(NS + "A"));
    private final OWLClass b = df.getOWLClass(IRI.create(NS + "B"));
    private final OWLObjectProperty r = df.getOWLObjectProperty(IRI.create(NS + "R"));

    private Repository repo;
    private SparqlStore store;

    @Before
    public void setUp() {
        repo = new SailRepository(new MemoryStore());
        repo.initialize();
        store = new SparqlStore(repo, GRAPH);
    }

    @After
    public void tearDown() {
        repo.shutDown();
    }

    private OWLAxiom restriction() {
        return df.getOWLSubClassOfAxiom(a, df.getOWLObjectSomeValuesFrom(r, b));
    }

    private List<OWLOntologyChange> add(OWLOntology o, OWLAxiom ax) {
        return Arrays.asList(new AddAxiom(o, ax));
    }

    private List<OWLOntologyChange> remove(OWLOntology o, OWLAxiom ax) {
        return Arrays.asList(new RemoveAxiom(o, ax));
    }

    @Test
    public void addThenRemoveRoundTripsGraphToEmpty() throws Exception {
        OWLOntology o = m.createOntology();
        OWLAxiom axiom = restriction();

        RdfChangeSet insert = ChangesetRdf.transform(add(o, axiom));
        store.apply(insert);
        assertEquals("all skolemized triples inserted", insert.toInsert().size(), store.size());

        store.apply(ChangesetRdf.transform(remove(o, axiom)));
        assertEquals("independently-rendered DELETE must match the earlier INSERT", 0L, store.size());
    }

    @Test
    public void everyInsertedTripleIsQueryable() throws Exception {
        OWLOntology o = m.createOntology();
        RdfChangeSet insert = ChangesetRdf.transform(add(o, restriction()));
        store.apply(insert);
        for (Triple t : insert.toInsert()) {
            assertTrue("inserted triple should be queryable: " + t, store.contains(t));
        }
    }

    @Test
    public void revisionMarkerAdvancesWithData() throws Exception {
        OWLOntology o = m.createOntology();
        OWLAxiom axiom = restriction();
        assertEquals(SparqlStore.NO_REVISION, store.lastAppliedRevision());

        store.apply(ChangesetRdf.transform(add(o, axiom)), 5L);
        assertEquals(5L, store.lastAppliedRevision());
        assertTrue("data applied alongside the marker", store.size() > 0);

        store.apply(ChangesetRdf.transform(remove(o, axiom)), 6L);
        assertEquals(6L, store.lastAppliedRevision());
        assertEquals("data graph empty; marker lives in the meta graph", 0L, store.size());
    }

    @Test
    public void dropGraphRemovesDataAndMarker() throws Exception {
        OWLOntology o = m.createOntology();
        store.apply(ChangesetRdf.transform(add(o, restriction())), 5L);
        assertTrue("data present before drop", store.size() > 0);
        assertEquals(5L, store.lastAppliedRevision());

        store.dropGraph();
        assertEquals("graph dropped", 0L, store.size());
        assertEquals("marker removed too", SparqlStore.NO_REVISION, store.lastAppliedRevision());
    }
}
