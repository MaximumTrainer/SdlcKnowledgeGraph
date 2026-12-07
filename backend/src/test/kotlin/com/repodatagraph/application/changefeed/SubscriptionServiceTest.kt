package com.repodatagraph.application.changefeed

import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.domain.exception.InvalidSubscriptionException
import com.repodatagraph.domain.exception.SubscriptionNotFoundException
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.model.SubscriptionDraft
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.policy.AuthzAction
import com.repodatagraph.domain.policy.AuthzRequest
import com.repodatagraph.domain.policy.Decision
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.SubscriptionStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.core.io.DefaultResourceLoader
import java.net.InetAddress
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Subscriptions (#76, FR5): one is checked before it is kept - where it points and what it filters
 * by - starts at the head of the log, is shown its secret once, and is its creator's own: listed,
 * removed and inspected by them, or by an administrator, and by nobody else.
 */
class SubscriptionServiceTest {
    private val now = Instant.parse("2026-12-01T10:00:00Z")
    private val ops = Subject("ops", SubjectKind.USER, roles = listOf("operator"))
    private val vera = Subject("vera", SubjectKind.USER, roles = listOf("operator"))
    private val root = Subject("root", SubjectKind.USER, roles = listOf("admin"))
    private val store: SubscriptionStore = mock()
    private val log: ChangeLog = mock()
    private val policy: PolicyDecisionPoint = mock()
    private val registry: OntologyRegistry = YamlOntologyLoader(DefaultResourceLoader()).load()

    private val service =
        SubscriptionService(
            store = store,
            validator = WebhookTargetValidator(ChangeFeedSettings()) { listOf(InetAddress.getByName("93.184.216.34")) },
            registry = registry,
            log = log,
            policy = policy,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            ids = { "sub-1" },
            secrets = { "s3cr3t" },
        )

    private fun existing(owner: Subject) =
        Subscription("sub-1", "hook", "https://hooks.example.com", ChangeFilters(), true, owner, now, lastDeliveredSequence = 0)

    @BeforeEach
    fun registry() {
        whenever(log.head()).thenReturn(ChangeLogHead(latestSequence = 42, oldestSequence = 1))
        whenever(policy.decide(any())).thenAnswer { invocation ->
            val request = invocation.arguments[0] as AuthzRequest
            val admin =
                request.action == AuthzAction.ADMIN &&
                    request.subject.roles
                        .orEmpty()
                        .contains("admin")
            Decision(admin, if (admin) "allow" else "roles", "")
        }
    }

    @Test
    fun `a subscription starts at the head of the log, and its secret is shown once`() {
        val created =
            service.create(
                ops,
                SubscriptionDraft("hook", "https://hooks.example.com/sdlc", ChangeFilters(types = setOf("Repository"))),
            )

        assertEquals("s3cr3t", created.secret)
        assertEquals(42, created.subscription.lastDeliveredSequence)
        assertEquals(ops, created.subscription.owner)
        assertEquals(now, created.subscription.createdAt)
        assertTrue(created.subscription.enabled)
        val kept = argumentCaptor<Subscription>()
        verify(store).create(kept.capture(), argThat { this == "s3cr3t" })
        assertEquals("sub-1", kept.firstValue.id)
    }

    @Test
    fun `every problem with a subscription is named at once, and nothing is kept`() {
        val draft =
            SubscriptionDraft(
                name = " ",
                url = "http://hooks.example.com",
                filters = ChangeFilters(types = setOf("Repo"), edgeTypes = setOf("OWNS"), depth = 3),
            )

        val refused = assertThrows<InvalidSubscriptionException> { service.create(ops, draft) }

        assertEquals(
            listOf(
                "name is required",
                "url must use https",
                "unknown node type Repo",
                "unknown edge type OWNS",
                "depth needs a nodeId",
                "depth must be 1 or 2",
            ),
            refused.problems,
        )
        verify(store, never()).create(any(), any())
    }

    @Test
    fun `an event kind or tier the feed does not publish is named too (#89)`() {
        val draft =
            SubscriptionDraft(
                name = "lifecycle",
                url = "https://hooks.example.com/sdlc",
                filters = ChangeFilters(ops = setOf("work_item.live", "work_item.shipped"), environmentTiers = setOf("production", "prod")),
            )

        val refused = assertThrows<InvalidSubscriptionException> { service.create(ops, draft) }

        assertEquals(listOf("unknown event kind work_item.shipped", "unknown environment tier prod"), refused.problems)
    }

    @Test
    fun `a caller lists their own subscriptions, an administrator everyone's`() {
        whenever(store.all()).thenReturn(listOf(existing(ops), existing(vera).copy(id = "sub-2")))

        assertEquals(listOf("sub-1"), service.list(ops).map { it.id })
        assertEquals(listOf("sub-2"), service.list(vera).map { it.id })
        assertEquals(listOf("sub-1", "sub-2"), service.list(root).map { it.id })
    }

    @Test
    fun `someone else's subscription is not found, so its existence is not revealed`() {
        whenever(store.find("sub-1")).thenReturn(existing(ops))

        assertThrows<SubscriptionNotFoundException> { service.delete(vera, "sub-1") }
        assertThrows<SubscriptionNotFoundException> { service.deliveries(vera, "sub-1", 10) }
        verify(store, never()).delete(any())
    }

    @Test
    fun `its owner and an administrator may remove it and read its deliveries`() {
        whenever(store.find("sub-1")).thenReturn(existing(ops))
        whenever(store.delete("sub-1")).thenReturn(true)
        whenever(store.attempts("sub-1", 10)).thenReturn(emptyList<DeliveryAttempt>())

        service.deliveries(root, "sub-1", 10)
        service.delete(ops, "sub-1")

        verify(store).delete("sub-1")
    }

    @Test
    fun `a subscription that does not exist is not found`() {
        assertThrows<SubscriptionNotFoundException> { service.delete(ops, "nope") }
    }
}
