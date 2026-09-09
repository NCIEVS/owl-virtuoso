package gov.nih.nci.evs.owlvirtuoso;

import java.util.Objects;

/**
 * An RDF triple whose subject/predicate/object are already serialized to canonical N-Triples term
 * form (so equality is value-based and the triples map straight into SPARQL {@code INSERT/DELETE
 * DATA}). Blank nodes are represented as skolem IRIs, not {@code _:} nodes, so a triple produced
 * for an added axiom is byte-identical to the one produced when that same axiom is later removed.
 */
public final class Triple {

    private final String subject;
    private final String predicate;
    private final String object;

    public Triple(String subject, String predicate, String object) {
        this.subject = subject;
        this.predicate = predicate;
        this.object = object;
    }

    public String subject() {
        return subject;
    }

    public String predicate() {
        return predicate;
    }

    public String object() {
        return object;
    }

    public String toNTriple() {
        return subject + " " + predicate + " " + object + " .";
    }

    @Override
    public String toString() {
        return toNTriple();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Triple)) {
            return false;
        }
        Triple t = (Triple) o;
        return subject.equals(t.subject) && predicate.equals(t.predicate) && object.equals(t.object);
    }

    @Override
    public int hashCode() {
        return Objects.hash(subject, predicate, object);
    }
}
