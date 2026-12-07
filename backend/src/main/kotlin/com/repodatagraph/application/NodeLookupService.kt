package com.repodatagraph.application

import com.repodatagraph.domain.exception.InvalidGitRemoteException
import com.repodatagraph.domain.identity.GitRemoteParser
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.`in`.NodeLookupUseCase
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.NodeSearch
import org.springframework.stereotype.Service

/**
 * Resolves an identifier an agent was handed to the node it names (#97 FR-2 `resolve_node`), trying
 * each form in turn, most specific first:
 *
 * 1. a node id, `Type:key`, for a type the registry knows;
 * 2. a cloud ARN, which is a CloudResource's key behind its provider, `aws:<arn>`;
 * 3. a git remote in any form the parser reads, which reduces to a Repository's key;
 * 4. a bare key, of whichever type holds it;
 * 5. a service-management identifier, a `sysId` or a `number` such as CHG0001234, of whichever
 *    type records it.
 *
 * The first form that names a node answers. A form that does not is not an error: the next is tried,
 * and an identifier no form resolves resolves to nothing.
 */
@Service
class NodeLookupService(
    private val store: GraphStore,
    private val search: NodeSearch,
    private val registry: OntologyRegistry,
) : NodeLookupUseCase {
    private val remotes = GitRemoteParser()

    override fun resolve(identifier: String): GraphNode? {
        val text = identifier.trim()
        if (text.isEmpty()) return null
        return byId(text) ?: byArn(text) ?: byRemote(text) ?: byKey(text) ?: byServiceIdentifier(text)
    }

    override fun search(
        text: String,
        type: String?,
        limit: Int,
    ): List<GraphNode> {
        if (type != null && !registry.isKnownNodeType(type)) return emptyList()
        return search.search(text.trim(), type, limit.coerceIn(1, MAX_SEARCH))
    }

    private fun byId(text: String): GraphNode? {
        val type = text.substringBefore(':', "")
        val key = text.substringAfter(':', "")
        if (type.isEmpty() || key.isEmpty() || !registry.isKnownNodeType(type)) return null
        return store.findNode(NodeKey(type, key))
    }

    private fun byArn(text: String): GraphNode? =
        if (text.startsWith(ARN) && registry.isKnownNodeType(CLOUD_RESOURCE)) store.findNode(NodeKey(CLOUD_RESOURCE, "aws:$text")) else null

    private fun byRemote(text: String): GraphNode? {
        if ('/' !in text || !registry.isKnownNodeType(REPOSITORY)) return null
        val remote =
            try {
                remotes.parse(text)
            } catch (_: InvalidGitRemoteException) {
                null
            }
        return remote?.let { store.findNode(NodeKey(REPOSITORY, it.key)) }
    }

    private fun byKey(text: String): GraphNode? =
        registry.allNodeTypes().filterNot { it.meta }.firstNotNullOfOrNull { store.findNode(NodeKey(it.name, text)) }

    private fun byServiceIdentifier(text: String): GraphNode? =
        SERVICE_IDENTIFIERS.firstNotNullOfOrNull { property ->
            registry
                .allNodeTypes()
                .filter { !it.meta && it.property(property) != null }
                .firstNotNullOfOrNull { store.findNodes(it.name, mapOf(property to text), null, 1).firstOrNull() }
        }

    private companion object {
        const val MAX_SEARCH = 50
        const val ARN = "arn:"
        const val CLOUD_RESOURCE = "CloudResource"
        const val REPOSITORY = "Repository"
        val SERVICE_IDENTIFIERS = listOf("sysId", "number")
    }
}
