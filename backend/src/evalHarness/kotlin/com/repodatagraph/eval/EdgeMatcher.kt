package com.repodatagraph.eval

/**
 * Matches relationships as typed, directed triples (#32 FR3).
 *
 * An answer may name a relationship by its inverse, as a path walked against an edge does
 * (`OWNED_BY_REPO` from the resource to the repository is the stored `OWNS_RESOURCE` from the
 * repository to the resource). Each triple is put back in its stored form first, so an expectation is
 * written once, as the edge is stored, whichever way the query walked it. Direction counts: the same
 * type between the same two nodes the other way round is a different relationship.
 *
 * @param inverses each relationship type's inverse name, mapped to the type it is the inverse of
 */
class EdgeMatcher(
    private val inverses: Map<String, String> = emptyMap(),
) {
    /** [triple] in the form it is stored in. */
    fun stored(triple: EdgeTriple): EdgeTriple = inverses[triple.type]?.let { EdgeTriple(it, triple.to, triple.from) } ?: triple

    /** The relationships [expected] names that [returned] holds, and those on either side alone. */
    fun match(
        expected: Collection<EdgeTriple>,
        returned: Collection<EdgeTriple>,
    ): EdgeMatch {
        val want = expected.map(::stored).toSet()
        val got = returned.map(::stored).toSet()
        return EdgeMatch(
            found = want intersect got,
            missing = (want - got).sortedBy { it.toString() },
            unexpected = (got - want).sortedBy { it.toString() },
            expected = want.size,
            returned = got.size,
        )
    }
}

/** What [EdgeMatcher.match] found. */
data class EdgeMatch(
    val found: Set<EdgeTriple>,
    val missing: List<EdgeTriple>,
    val unexpected: List<EdgeTriple>,
    val expected: Int,
    val returned: Int,
)
