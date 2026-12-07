package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.DeliveryStatus
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.out.SubscriptionStore
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository
import java.time.Instant

/**
 * Webhook subscriptions in Neo4j (#76, FR5, FR6), as nodes of the ontology's Subscription meta type
 * keyed by id.
 *
 * What must never be read through the node API is kept apart, under labels the ontology does not
 * declare and so the node API cannot address: the signing secret and the subject a subscription
 * delivers as - its scopes, roles and teams when it was created - on a `SubscriptionSecret`; and each
 * delivery attempt as a `SubscriptionDelivery`, the most recent [KEPT_ATTEMPTS] of them.
 */
@Repository
@Suppress("TooManyFunctions") // One per SubscriptionStore operation, and the mapping each needs.
class Neo4jSubscriptionStore(
    private val neo4jClient: Neo4jClient,
) : SubscriptionStore {
    override fun create(
        subscription: Subscription,
        secret: String,
    ) {
        val owner = subscription.owner
        neo4jClient
            .query(
                """
                CREATE (s:$LABEL { key: ${'$'}key })
                SET s += ${'$'}props, s.id = '$LABEL:' + ${'$'}key
                CREATE (c:$SECRET { key: ${'$'}key })
                SET c += ${'$'}secret
                """.trimIndent(),
            ).bindAll(
                mapOf(
                    "key" to subscription.id,
                    "props" to properties(subscription) + creation(subscription),
                    "secret" to
                        mapOf(
                            "secret" to secret,
                            "ownerScopes" to owner.scopes.sorted(),
                            "ownerRoles" to owner.roles,
                            "ownerHasRoles" to (owner.roles != null),
                            "ownerTeams" to owner.teams.sorted(),
                        ),
                ),
            ).run()
    }

    override fun find(id: String): Subscription? =
        neo4jClient
            .query("MATCH (s:$LABEL { key: ${'$'}key }) $WITH_SECRET $RETURN")
            .bindAll(mapOf("key" to id))
            .fetch()
            .one()
            .map(::subscription)
            .orElse(null)

    override fun all(): List<Subscription> =
        neo4jClient
            .query("MATCH (s:$LABEL) $WITH_SECRET $RETURN ORDER BY s.createdAt, s.key")
            .fetch()
            .all()
            .map(::subscription)

    override fun delete(id: String): Boolean =
        neo4jClient
            .query(
                """
                MATCH (s:$LABEL { key: ${'$'}key })
                OPTIONAL MATCH (c:$SECRET { key: ${'$'}key })
                OPTIONAL MATCH (d:$DELIVERY { subscriptionId: ${'$'}key })
                WITH s, collect(DISTINCT c) + collect(DISTINCT d) AS kept
                FOREACH (k IN kept | DETACH DELETE k)
                DETACH DELETE s
                RETURN count(*) AS deleted
                """.trimIndent(),
            ).bindAll(mapOf("key" to id))
            .fetchAs(Long::class.javaObjectType)
            .one()
            .orElse(0L) > 0L

    override fun secret(id: String): String? =
        neo4jClient
            .query("MATCH (c:$SECRET { key: ${'$'}key }) RETURN c.secret AS secret")
            .bindAll(mapOf("key" to id))
            .fetchAs(String::class.java)
            .one()
            .orElse(null)

    override fun save(subscription: Subscription) {
        neo4jClient
            .query("MATCH (s:$LABEL { key: ${'$'}key }) SET s += ${'$'}props")
            .bindAll(mapOf("key" to subscription.id, "props" to properties(subscription)))
            .run()
    }

    override fun recordAttempt(
        id: String,
        attempt: DeliveryAttempt,
    ) {
        neo4jClient
            .query(
                """
                CREATE (d:$DELIVERY)
                SET d = ${'$'}attempt
                WITH d
                CALL (d) {
                  MATCH (old:$DELIVERY { subscriptionId: d.subscriptionId })
                  WITH old ORDER BY old.attemptedAt DESC, old.order DESC SKIP ${'$'}kept
                  DELETE old
                }
                """.trimIndent(),
            ).bindAll(
                mapOf(
                    "attempt" to
                        mapOf(
                            "subscriptionId" to id,
                            "deliveryId" to attempt.deliveryId,
                            "firstSequence" to attempt.firstSequence,
                            "lastSequence" to attempt.lastSequence,
                            "attemptedAt" to ProvenanceMapper.storable(attempt.attemptedAt),
                            "order" to System.nanoTime(),
                            "status" to attempt.status.wireName,
                            "responseCode" to attempt.responseCode?.toLong(),
                            "error" to attempt.error,
                        ),
                    "kept" to KEPT_ATTEMPTS,
                ),
            ).run()
    }

    override fun attempts(
        id: String,
        limit: Int,
    ): List<DeliveryAttempt> =
        neo4jClient
            .query(
                """
                MATCH (d:$DELIVERY { subscriptionId: ${'$'}key })
                RETURN d { .* } AS d ORDER BY d.attemptedAt DESC, d.order DESC LIMIT ${'$'}limit
                """.trimIndent(),
            ).bindAll(mapOf("key" to id, "limit" to limit.toLong()))
            .fetch()
            .all()
            .map { row ->
                @Suppress("UNCHECKED_CAST")
                val d = row["d"] as Map<String, Any?>
                DeliveryAttempt(
                    deliveryId = d["deliveryId"].toString(),
                    firstSequence = long(d["firstSequence"]),
                    lastSequence = long(d["lastSequence"]),
                    attemptedAt = ProvenanceMapper.instant(d["attemptedAt"]) ?: Instant.EPOCH,
                    status = DeliveryStatus.entries.firstOrNull { it.wireName == d["status"] } ?: DeliveryStatus.FAILED,
                    responseCode = (d["responseCode"] as? Number)?.toInt(),
                    error = d["error"]?.toString(),
                )
            }

    /** What a save replaces: everything that changes as the subscription is delivered to. */
    private fun properties(subscription: Subscription): Map<String, Any?> =
        mapOf(
            "enabled" to subscription.enabled,
            "lastDeliveredSequence" to subscription.lastDeliveredSequence,
            "failures" to subscription.failures.toLong(),
            "deadLetteredAt" to ProvenanceMapper.storable(subscription.deadLetteredAt),
            "nextAttemptAt" to ProvenanceMapper.storable(subscription.nextAttemptAt),
        )

    /** What a subscription is created with and keeps: where it points, what it follows, whose it is. */
    private fun creation(subscription: Subscription): Map<String, Any?> {
        val filters = subscription.filters
        val at = ProvenanceMapper.storable(subscription.createdAt)
        return mapOf(
            "name" to subscription.name,
            "url" to subscription.url,
            "createdBy" to subscription.owner.id,
            "createdByKind" to subscription.owner.kind.wireName,
            "createdAt" to at,
            "types" to filters.types.toList(),
            "edgeTypes" to filters.edgeTypes.toList(),
            "keyPrefix" to filters.keyPrefix,
            "nodeId" to filters.nodeId,
            "depth" to filters.depth?.toLong(),
            "ops" to filters.ops.toList(),
            "environmentTiers" to filters.environmentTiers.toList(),
            "prov_sourceSystem" to ChangeLogCypher.SELF,
            "prov_ingestedAt" to at,
            "prov_validFrom" to at,
            "prov_confidence" to 1.0,
            "prov_inferred" to false,
            "prov_writtenBy" to subscription.owner.id,
            "prov_principalType" to subscription.owner.kind.wireName,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun subscription(row: Map<String, Any?>): Subscription {
        val s = row["s"] as Map<String, Any?>
        val c = (row["c"] as? Map<String, Any?>).orEmpty()
        val kind = SubjectKind.entries.firstOrNull { it.wireName == s["createdByKind"] } ?: SubjectKind.USER
        val owner =
            Subject(
                id = s["createdBy"].toString(),
                kind = kind,
                scopes = strings(c["ownerScopes"]).toSet(),
                roles = if (c["ownerHasRoles"] == true) strings(c["ownerRoles"]) else null,
                teams = strings(c["ownerTeams"]).toSet(),
            )
        return Subscription(
            id = s["key"].toString(),
            name = s["name"]?.toString().orEmpty(),
            url = s["url"]?.toString().orEmpty(),
            filters =
                ChangeFilters(
                    types = strings(s["types"]).toCollection(linkedSetOf()),
                    edgeTypes = strings(s["edgeTypes"]).toCollection(linkedSetOf()),
                    keyPrefix = s["keyPrefix"]?.toString(),
                    nodeId = s["nodeId"]?.toString(),
                    depth = (s["depth"] as? Number)?.toInt(),
                    ops = strings(s["ops"]).toCollection(linkedSetOf()),
                    environmentTiers = strings(s["environmentTiers"]).toCollection(linkedSetOf()),
                ),
            enabled = s["enabled"] == true,
            owner = owner,
            createdAt = ProvenanceMapper.instant(s["createdAt"]) ?: Instant.EPOCH,
            lastDeliveredSequence = long(s["lastDeliveredSequence"]),
            failures = long(s["failures"]).toInt(),
            deadLetteredAt = ProvenanceMapper.instant(s["deadLetteredAt"]),
            nextAttemptAt = ProvenanceMapper.instant(s["nextAttemptAt"]),
        )
    }

    private fun strings(value: Any?): List<String> = (value as? List<*>).orEmpty().map { it.toString() }

    private fun long(value: Any?): Long = (value as? Number)?.toLong() ?: 0L

    private companion object {
        const val LABEL = Subscription.NODE_TYPE
        const val SECRET = "SubscriptionSecret"
        const val DELIVERY = "SubscriptionDelivery"
        const val KEPT_ATTEMPTS = 100L
        const val WITH_SECRET = "OPTIONAL MATCH (c:$SECRET { key: s.key })"
        const val RETURN = "RETURN s { .* } AS s, c { .* } AS c"
    }
}
