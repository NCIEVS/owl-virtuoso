package gov.nih.nci.owlvirtuoso;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.semanticweb.owlapi.io.RDFLiteral;
import org.semanticweb.owlapi.io.RDFNode;
import org.semanticweb.owlapi.io.RDFResource;
import org.semanticweb.owlapi.io.RDFResourceIRI;
import org.semanticweb.owlapi.io.RDFTriple;
import org.semanticweb.owlapi.model.AddOntologyAnnotation;
import org.semanticweb.owlapi.model.AnnotationChange;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotation;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyChange;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.RemoveOntologyAnnotation;
import org.semanticweb.owlapi.rdf.model.RDFTranslator;
import org.semanticweb.owlapi.util.AxiomAppearance;
import org.semanticweb.owlapi.util.IndividualAppearance;

import uk.ac.manchester.cs.owl.owlapi.OWLDataFactoryImpl;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyFactoryImpl;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyImpl;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyManagerImpl;

/**
 * Transforms a changeset (added/removed {@link OWLAxiom}s) into the RDF triples to apply to
 * Virtuoso, reusing owlapi's {@link RDFTranslator} for the OWL 2 -&gt; RDF mapping.
 *
 * <p>The hard part is blank nodes: owlapi assigns them counter-based ids, so the same anonymous
 * structure (a restriction, an {@code owl:Axiom} reification, an {@code intersectionOf} list)
 * renders to a different {@code _:} id each pass, which would make {@code DELETE DATA} fail to match
 * a prior {@code INSERT DATA}. We fix this with <b>per-axiom deterministic skolemization</b>: each
 * axiom is rendered in isolation with a fresh counter, so its blank-node ids are stable across
 * renders, and each blank node becomes {@code urn:skolem:{hash(axiom)}:{localId}}. The axiom hash
 * scopes the skolem to that axiom, so structurally identical anonymous nodes on different axioms do
 * not collide, and rendering the same axiom for an add and a later remove yields identical triples.
 */
public final class ChangesetRdf {

    private ChangesetRdf() {
    }

    /**
     * Reusable renderer holding ONE manager + ontology, so rendering many axioms does not pay the
     * cost of creating a fresh manager and ontology per axiom (the dominant cost of bulk-loading the
     * whole ontology / writing a large inferred graph). Each axiom is still rendered with its own
     * fresh blank-node counter and axiom-scoped skolem hash, so the output is identical to the
     * per-axiom path (delete still matches a prior insert). Not thread-safe.
     */
    public static final class Renderer {
        private final OWLOntologyManager manager = newManager();
        private final OWLOntology ontology;

        public Renderer() {
            try {
                ontology = manager.createOntology();
            } catch (OWLOntologyCreationException e) {
                throw new IllegalStateException("failed to create rendering ontology", e);
            }
        }

        /** Deterministic skolemized triples for a single axiom (same axiom -&gt; identical set). */
        public Set<Triple> render(OWLAxiom axiom) {
            manager.addAxiom(ontology, axiom);
            try {
                // fresh counter per axiom => blank-node ids are stable for this axiom across renders
                RDFTranslator translator = new RDFTranslator(manager, ontology, false,
                    ANY_INDIVIDUAL, REIFY_ANNOTATED_AXIOMS, new AtomicInteger(1));
                axiom.accept(translator);
                String hash = sha256(axiom.toString());
                Set<Triple> triples = new LinkedHashSet<>();
                for (RDFTriple t : translator.getGraph().getAllTriples()) {
                    triples.add(new Triple(term(t.getSubject(), hash), iri(t.getPredicate()),
                        term(t.getObject(), hash)));
                }
                return triples;
            } finally {
                // leave the ontology empty so the next axiom renders in isolation, as a fresh one would
                manager.removeAxiom(ontology, axiom);
            }
        }

        /**
         * Triples for an ontology-level annotation, rendered as an annotation assertion on the
         * ontology IRI -- which produces the identical {@code <ont> <prop> <value>} triple and reads
         * back as an ontology annotation (the subject is typed owl:Ontology). Ontology annotations
         * are not axioms, so without this they never reach the graph.
         */
        public Set<Triple> renderOntologyAnnotation(IRI ontologyIri, OWLAnnotation annotation) {
            return render(manager.getOWLDataFactory().getOWLAnnotationAssertionAxiom(
                annotation.getProperty(), ontologyIri, annotation.getValue(), annotation.getAnnotations()));
        }
    }

    /** Deterministic skolemized triples for a single axiom (same axiom -&gt; identical set). */
    public static Set<Triple> axiomToTriples(OWLAxiom axiom) {
        return new Renderer().render(axiom);
    }

    /** Split a changeset into triples to insert and delete, cancelling any that appear in both. */
    public static RdfChangeSet transform(List<? extends OWLOntologyChange> changes) {
        Renderer renderer = new Renderer();
        Set<Triple> insert = new LinkedHashSet<>();
        Set<Triple> delete = new LinkedHashSet<>();
        for (OWLOntologyChange change : changes) {
            if (change.isAddAxiom()) {
                insert.addAll(renderer.render(change.getAxiom()));
            } else if (change.isRemoveAxiom()) {
                delete.addAll(renderer.render(change.getAxiom()));
            } else if (change instanceof AddOntologyAnnotation) {
                ontologyAnnotationTriples(renderer, (AnnotationChange) change, insert);
            } else if (change instanceof RemoveOntologyAnnotation) {
                ontologyAnnotationTriples(renderer, (AnnotationChange) change, delete);
            }
        }
        Set<Triple> cancelled = new LinkedHashSet<>(insert);
        cancelled.retainAll(delete);
        insert.removeAll(cancelled);
        delete.removeAll(cancelled);
        return new RdfChangeSet(insert, delete);
    }

    private static void ontologyAnnotationTriples(Renderer renderer, AnnotationChange change,
            Set<Triple> target) {
        if (change.getOntology().getOntologyID().getOntologyIRI().isPresent()) {
            IRI ontologyIri = change.getOntology().getOntologyID().getOntologyIRI().get();
            target.addAll(renderer.renderOntologyAnnotation(ontologyIri, change.getAnnotation()));
        }
    }

    /**
     * An insert-only changeset rendering a set of axioms to triples -- for materializing a derived
     * projection (e.g. the inferred hierarchy) into its own named graph in one shot, rather than an
     * incremental add/remove diff.
     */
    public static RdfChangeSet insertsFor(Collection<? extends OWLAxiom> axioms) {
        Renderer renderer = new Renderer();
        Set<Triple> insert = new LinkedHashSet<>();
        for (OWLAxiom axiom : axioms) {
            insert.addAll(renderer.render(axiom));
        }
        return new RdfChangeSet(insert, Collections.emptySet());
    }

    // matches the default RDFRendererBase wiring
    private static final IndividualAppearance ANY_INDIVIDUAL = x -> true;
    private static final AxiomAppearance REIFY_ANNOTATED_AXIOMS =
        ax -> ax.getAnnotations().stream().anyMatch(a -> !a.getAnnotations().isEmpty());

    private static String term(RDFNode node, String axiomHash) {
        if (node.isLiteral()) {
            return literal((RDFLiteral) node);
        }
        RDFResource resource = (RDFResource) node;
        if (resource.isAnonymous()) {
            return "<urn:skolem:" + axiomHash + ":" + sanitize(resource.getNodeIDValue()) + ">";
        }
        return "<" + resource.getResource() + ">";
    }

    private static String iri(RDFResourceIRI predicate) {
        return "<" + predicate.getResource() + ">";
    }

    private static String literal(RDFLiteral lit) {
        String value = "\"" + escape(lit.getLexicalValue()) + "\"";
        String lang = lit.getLang();
        if (lang != null && !lang.isEmpty()) {
            return value + "@" + lang;
        }
        return value + "^^<" + lit.getDatatype() + ">";
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
            .replace("\r", "\\r").replace("\t", "\\t");
    }

    private static String sanitize(String nodeId) {
        return nodeId.replaceAll("[^A-Za-z0-9]", "");
    }

    private static String sha256(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // package-private so tests can obtain a data factory / build ontologies the same way
    static OWLOntologyManager newManager() {
        OWLOntologyManager manager =
            new OWLOntologyManagerImpl(new OWLDataFactoryImpl(), new ReentrantReadWriteLock());
        manager.getOntologyFactories().set(new OWLOntologyFactoryImpl(
            (om, id) -> new OWLOntologyImpl(om, id)));
        return manager;
    }
}
