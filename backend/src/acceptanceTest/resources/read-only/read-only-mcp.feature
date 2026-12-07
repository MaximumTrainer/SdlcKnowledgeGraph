Feature: The read-only instance serves MCP to anyone, for reading
  The dogfood instance runs read-only with no identity provider (#118). Its MCP endpoint answers the
  anonymous reader exactly as its REST reads do (#31, #97): every read tool works without a token,
  and every write tool is refused as the REST write is, in the API's own words.

  Scenario: An anonymous MCP client lists the tools
    When an anonymous MCP client lists the tools
    Then the anonymous tool list includes "describe_ontology, find_node, get_node, traverse, context_pack"

  Scenario: An anonymous MCP client reads the ontology
    When an anonymous MCP client calls "describe_ontology" with "{}"
    Then the anonymous tool call succeeds
    And the anonymous tool result mentions "Repository"

  Scenario: An anonymous MCP client may not write
    When an anonymous MCP client calls "upsert_Team" with "{\"props\": {\"name\": \"platform\"}}"
    Then the anonymous tool call fails with an error starting "forbidden"
    And the anonymous tool error contains "this instance is read-only"

  Scenario: The persisted queries answer the anonymous reader
    When I POST the persisted query "findNode" with variables "{\"id\": \"Repository:github.com/acme/nothing\"}"
    Then the response status is 200
