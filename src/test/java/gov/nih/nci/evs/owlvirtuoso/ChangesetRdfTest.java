package gov.nih.nci.evs.owlvirtuoso;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;
import org.semanticweb.owlapi.model.AddAxiom;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotation;
import org.semanticweb.owlapi.model.OWLAnnotationProperty;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.RemoveAxiom;

/**
 * Proves the one invariant the whole write path depends on: a blank-node-bearing axiom renders to
 * the <b>same</b> skolemized triples every time, so a later {@code DELETE} matches its earlier
 * {@code INSERT}. Exercised on the three anonymous-structure cases (restriction, reified annotation)
 * plus named cases, and confirms distinct axioms never share skolems.
 */
public class ChangesetRdfTest {

    private static final String NS = "http://ncicb.nci.nih.gov/xml/owl/EVS/Thesaurus.owl#";

    private final OWLOntologyManager m = ChangesetRdf.newManager();
    private final OWLDataFactory df = m.getOWLDataFactory();
    private final OWLClass a = df.getOWLClass(IRI.create(NS + "A"));
    private final OWLClass b = df.getOWLClass(IRI.create(NS + "B"));
    private final OWLClass c = df.getOWLClass(IRI.create(NS + "C"));
    private final OWLObjectProperty r = df.getOWLObjectProperty(IRI.create(NS + "R"));

    private OWLAxiom restriction(OWLClass sub) {
        return df.getOWLSubClassOfAxiom(sub, df.getOWLObjectSomeValuesFrom(r, b));
    }

    private OWLAxiom reifiedSynonym() {
        OWLAnnotationProperty p108 = df.getOWLAnnotationProperty(IRI.create(NS + "P108"));
        OWLAnnotationProperty p383 = df.getOWLAnnotationProperty(IRI.create(NS + "P383"));
        OWLAnnotation qualifier = df.getOWLAnnotation(p383, df.getOWLLiteral("PT"));
        return df.getOWLAnnotationAssertionAxiom(p108, a.getIRI(), df.getOWLLiteral("Name"),
            Collections.singleton(qualifier));
    }

    @Test
    public void restrictionRendersDeterministicallyWithSkolems() {
        Set<Triple> first = ChangesetRdf.axiomToTriples(restriction(a));
        Set<Triple> second = ChangesetRdf.axiomToTriples(restriction(a));
        assertFalse("expected triples", first.isEmpty());
        assertEquals("same axiom must render identically", first, second);
        assertTrue("restriction must introduce a skolemized blank node", hasSkolem(first));
    }

    @Test
    public void reifiedAnnotationRendersDeterministicallyAndIsReified() {
        Set<Triple> first = ChangesetRdf.axiomToTriples(reifiedSynonym());
        Set<Triple> second = ChangesetRdf.axiomToTriples(reifiedSynonym());
        assertEquals(first, second);
        assertTrue("reified qualifier must produce a blank node", hasSkolem(first));
        assertTrue("expected owl:Axiom reification",
            first.stream().anyMatch(t -> t.toString().contains("annotatedSource")
                || t.toString().contains("owl#Axiom")));
    }

    @Test
    public void namedSubclassHasNoBlankNodes() {
        Set<Triple> triples = ChangesetRdf.axiomToTriples(df.getOWLSubClassOfAxiom(a, b));
        assertEquals(1, triples.size());
        assertFalse(hasSkolem(triples));
    }

    @Test
    public void addThenRemoveOfSameAxiomCancels() throws Exception {
        OWLOntology o = m.createOntology();
        OWLAxiom axiom = restriction(a);
        List<?> changes = Arrays.asList(new AddAxiom(o, axiom), new RemoveAxiom(o, axiom));
        @SuppressWarnings("unchecked")
        RdfChangeSet cs = ChangesetRdf.transform(
            (List<org.semanticweb.owlapi.model.OWLOntologyChange>) changes);
        assertTrue("adds and removes of the same axiom cancel", cs.toInsert().isEmpty());
        assertTrue(cs.toDelete().isEmpty());
    }

    @Test
    public void structurallyIdenticalRestrictionsOnDifferentSubjectsGetDistinctSkolems() {
        Set<String> skolemsA = skolems(ChangesetRdf.axiomToTriples(restriction(a)));
        Set<String> skolemsC = skolems(ChangesetRdf.axiomToTriples(restriction(c)));
        assertFalse(skolemsA.isEmpty());
        assertFalse(skolemsC.isEmpty());
        assertTrue("distinct axioms must not share a skolem node",
            Collections.disjoint(skolemsA, skolemsC));
    }

    private static boolean hasSkolem(Set<Triple> triples) {
        return triples.stream().anyMatch(t -> t.toString().contains("urn:skolem:"));
    }

    private static Set<String> skolems(Set<Triple> triples) {
        Set<String> out = new LinkedHashSet<>();
        for (Triple t : triples) {
            if (t.subject().contains("urn:skolem:")) {
                out.add(t.subject());
            }
            if (t.object().contains("urn:skolem:")) {
                out.add(t.object());
            }
        }
        return out;
    }
}
