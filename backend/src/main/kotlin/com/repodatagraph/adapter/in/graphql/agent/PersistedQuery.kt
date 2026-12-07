package com.repodatagraph.adapter.`in`.graphql.agent

import graphql.GraphQLException
import graphql.language.AstPrinter
import graphql.language.Field
import graphql.language.FragmentDefinition
import graphql.language.FragmentSpread
import graphql.language.InlineFragment
import graphql.language.NonNullType
import graphql.language.OperationDefinition
import graphql.language.SelectionSet
import graphql.parser.Parser
import java.security.MessageDigest

/**
 * A query an agent may run (#31 FR1, FR2): the committed document, addressed by the SHA-256 of its
 * text, and what is known of it before it runs: the variables it takes, how deep it reaches and how
 * many fields it selects.
 */
class PersistedQuery private constructor(
    val id: String,
    val name: String,
    val description: String,
    val document: String,
    val variables: List<Variable>,
    val depth: Int,
    val complexity: Int,
) {
    /** A variable the query declares, with its GraphQL type as written. */
    data class Variable(
        val name: String,
        val type: String,
        val required: Boolean,
        val defaultValue: String?,
    )

    override fun equals(other: Any?): Boolean = other is PersistedQuery && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "PersistedQuery($name, $id)"

    companion object {
        /** @throws IllegalArgumentException unless [document] is exactly one query. */
        fun of(
            name: String,
            document: String,
            description: String,
        ): PersistedQuery {
            val text = document.replace("\r\n", "\n")
            val parsed =
                try {
                    Parser.parse(text)
                } catch (exception: GraphQLException) {
                    throw IllegalArgumentException("$name is not a GraphQL document: ${exception.message}", exception)
                }
            val operations = parsed.getDefinitionsOfType(OperationDefinition::class.java)
            require(operations.size == 1) { "$name must hold exactly one operation, holds ${operations.size}" }
            val operation = operations.single()
            require(operation.operation == OperationDefinition.Operation.QUERY) {
                "$name is a ${operation.operation.name.lowercase()}: a persisted query may be only a query"
            }
            val fragments = parsed.getDefinitionsOfType(FragmentDefinition::class.java).associateBy { it.name }
            val shape = Shape(fragments).also { it.walk(operation.selectionSet, 0) }
            return PersistedQuery(
                id = sha256(text),
                name = name,
                description = description,
                document = text,
                variables =
                    operation.variableDefinitions.map {
                        Variable(
                            name = it.name,
                            type = AstPrinter.printAst(it.type),
                            required = it.type is NonNullType && it.defaultValue == null,
                            defaultValue = it.defaultValue?.let(AstPrinter::printAst),
                        )
                    },
                depth = shape.depth,
                complexity = shape.fields,
            )
        }

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** How deep a selection reaches and how many fields it selects, fragments spread in place. */
    private class Shape(
        private val fragments: Map<String, FragmentDefinition>,
    ) {
        var depth = 0
        var fields = 0
        private val spreading = mutableSetOf<String>()

        fun walk(
            selections: SelectionSet?,
            level: Int,
        ) {
            selections?.selections?.forEach { selection ->
                when (selection) {
                    is Field -> {
                        fields++
                        depth = maxOf(depth, level + 1)
                        walk(selection.selectionSet, level + 1)
                    }
                    is InlineFragment -> walk(selection.selectionSet, level)
                    is FragmentSpread -> {
                        val fragment = fragments[selection.name]
                        if (fragment != null && spreading.add(fragment.name)) {
                            walk(fragment.selectionSet, level)
                            spreading.remove(fragment.name)
                        }
                    }
                }
            }
        }
    }
}
