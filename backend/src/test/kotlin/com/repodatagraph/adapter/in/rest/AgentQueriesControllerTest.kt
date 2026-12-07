package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQueries
import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQuery
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * `GET /api/v1/agent/queries` (#31 FR9): every persisted query an agent may run, with the id to send,
 * what it answers and the variables it takes, so `describe_ontology` can tell an agent what to ask.
 */
@WebMvcTest(AgentQueriesController::class)
@Import(AgentQueriesControllerTest.Fixtures::class)
class AgentQueriesControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @TestConfiguration
    class Fixtures {
        @Bean
        fun queries() =
            PersistedQueries(
                listOf(
                    PersistedQuery.of(
                        "blastRadius",
                        "query blastRadius(\$nodeId: ID!, \$depth: Int = 3) {\n" +
                            "  impact(nodeId: \$nodeId, depth: \$depth) {\n    truncated\n  }\n}\n",
                        "What a change to a node reaches",
                    ),
                ),
            )
    }

    @Test
    fun `each query is listed with its id, description and variables`() {
        mockMvc
            .perform(get("/api/v1/agent/queries"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.endpoint").value("/graphql/agent"))
            .andExpect(jsonPath("$.items[0].name").value("blastRadius"))
            .andExpect(jsonPath("$.items[0].id").isString)
            .andExpect(jsonPath("$.items[0].description").value("What a change to a node reaches"))
            .andExpect(jsonPath("$.items[0].variables[0].name").value("nodeId"))
            .andExpect(jsonPath("$.items[0].variables[0].type").value("ID!"))
            .andExpect(jsonPath("$.items[0].variables[0].required").value(true))
            .andExpect(jsonPath("$.items[1]").doesNotExist())
            .andExpect(jsonPath("$.items[0].variables[1].name").value("depth"))
            .andExpect(jsonPath("$.items[0].variables[1].required").value(false))
            .andExpect(jsonPath("$.items[0].variables[1].defaultValue").value("3"))
            .andExpect(jsonPath("$.items[0].document").isString)
    }
}
