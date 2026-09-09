package gov.nih.nci.evs.owlvirtuoso;

import java.util.Collections;
import java.util.Set;

/**
 * The RDF effect of a changeset: the triples to insert and the triples to delete against Virtuoso.
 * A triple that a changeset both adds and removes is cancelled and appears in neither set.
 */
public final class RdfChangeSet {

    private final Set<Triple> toInsert;
    private final Set<Triple> toDelete;

    public RdfChangeSet(Set<Triple> toInsert, Set<Triple> toDelete) {
        this.toInsert = Collections.unmodifiableSet(toInsert);
        this.toDelete = Collections.unmodifiableSet(toDelete);
    }

    public Set<Triple> toInsert() {
        return toInsert;
    }

    public Set<Triple> toDelete() {
        return toDelete;
    }
}
