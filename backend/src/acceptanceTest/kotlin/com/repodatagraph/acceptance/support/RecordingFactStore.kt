package com.repodatagraph.acceptance.support

import com.repodatagraph.domain.model.AuditEvent
import com.repodatagraph.domain.port.out.FactStorePort
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The audit trail (#3) as the suite can read it back: the application records an AuditEvent through
 * [FactStorePort], whose real adapter posts it to an external fact store that no acceptance run has.
 * This one keeps every event in memory instead, so a scenario can say an event was recorded.
 */
@TestConfiguration(proxyBeanMethods = false)
class RecordingFactStore {
    @Bean
    @Primary
    fun recordingFactStorePort(): FactStorePort =
        object : FactStorePort {
            override fun recordEvent(event: AuditEvent) {
                recorded += event
            }

            override fun queryEvents(repoId: String): List<AuditEvent> = recorded.filter { it.repoId == repoId }
        }

    companion object {
        /** Every event recorded since the context started; a scenario reads the ones it caused. */
        val recorded: MutableList<AuditEvent> = CopyOnWriteArrayList()
    }
}
