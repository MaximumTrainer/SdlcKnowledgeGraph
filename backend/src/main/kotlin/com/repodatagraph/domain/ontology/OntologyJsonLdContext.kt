package com.repodatagraph.domain.ontology

/**
 * The ontology as a JSON-LD context (#79, FR6): served whole at `GET /api/v1/ontology/context.jsonld`
 * and, cut to the terms a pack uses, at the head of every JSON-LD pack.
 *
 * Every term lives under one vocabulary, `urn:sdlc:`, also bound to the prefix `sdlc`, so a node is
 * `sdlc:Repository:github.com/acme/payments` and its properties need no term of their own. A node type
 * is a class; an edge type is a property whose values are node ids (`@type: @id`); and an edge's
 * inverse name reads the same property backwards (`@reverse`), unless it would shadow another term.
 * A URN rather than a URL, because nothing is published at it: the context is the API's to serve.
 */
object OntologyJsonLdContext {
    const val VOCABULARY = "urn:sdlc:"
    const val PREFIX = "sdlc"
    private const val ID = "@id"
    private const val TYPE = "@type"

    /** The whole ontology's context, as a document a JSON-LD processor resolves. */
    fun document(registry: OntologyRegistry): Map<String, Any?> =
        linkedMapOf(
            "@context" to
                context(registry, registry.allNodeTypes().map { it.name }, registry.allEdgeTypes().map { it.name }, inverses = true),
        )

    /** The terms for [types] and [edges], in the order the registry declares them; [inverses] adds the reverse names. */
    fun context(
        registry: OntologyRegistry,
        types: Collection<String>,
        edges: Collection<String>,
        inverses: Boolean = false,
    ): Map<String, Any?> {
        val context = linkedMapOf<String, Any?>("@vocab" to VOCABULARY, PREFIX to VOCABULARY)
        val typeNames = types.toSet()
        val edgeNames = edges.toSet()
        registry.allNodeTypes().filter { it.name in typeNames }.forEach { context[it.name] = "$PREFIX:${it.name}" }
        val declared = registry.allEdgeTypes().filter { it.name in edgeNames }
        declared.forEach { context[it.name] = linkedMapOf(ID to "$PREFIX:${it.name}", TYPE to ID) }
        if (inverses) {
            declared.filter { it.inverse.isNotBlank() && it.inverse !in context }.forEach {
                context[it.inverse] = linkedMapOf("@reverse" to "$PREFIX:${it.name}", TYPE to ID)
            }
        }
        return context
    }

    /** A node's JSON-LD id: `sdlc:<Type>:<key>`, its graph id under the vocabulary. */
    fun nodeId(id: String): String = "$PREFIX:$id"
}
