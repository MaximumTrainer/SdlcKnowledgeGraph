# What an agent may never do (#30 FR3). An agent is judged by exactly the rules a user with the same
# roles and scopes is; this is the one rule that is about agents alone. Administering the graph as a
# whole - applying ontology migrations, archiving, merging nodes - is a person's decision.
package sdlc.authz

import rego.v1

agent_denial := {"policy": "agents", "reason": "agents may not perform admin actions"} if {
	input.subject.kind == "agent"
	input.action == "admin"
}

# #95 FR-2 asks that a service principal may not delete. Off by default, because connectors delete
# what their source no longer reports today (docs/adr/0020); data.sdlc.config.service_may_delete
# turns it on.
service_denial := {"policy": "services.delete", "reason": "a service or agent may not delete"} if {
	input.subject.kind in {"service", "agent"}
	input.action == "delete"
	data.sdlc.config.service_may_delete == false
}

# The agent query API (#31 FR3), POST /graphql/agent, is for agents and services: a person uses
# /graphql, where the same queries are open to them. Which kinds of subject are refused is data,
# data.sdlc.config.agent_api.refused_kinds, so an operator can open it to people without changing Rego.
agent_api_denial := {"policy": "agents.api", "reason": "the agent query API is for agents and services; a person uses /graphql"} if {
	object.get(input, ["context", "api"], "") == "agent"
	input.subject.kind in object.get(data.sdlc.config, ["agent_api", "refused_kinds"], [])
}

# Outbound webhooks (#76, FR5): a subscription makes the API send requests to an address of its
# creator's choosing, signed, for as long as it lives. An agent may read the change feed as any read,
# but may not create, change or remove a subscription through the REST API, whatever its scopes.
agent_subscription_denial := {
	"policy": "agents.subscriptions",
	"reason": "an agent may not manage webhook subscriptions through the REST API",
} if {
	input.subject.kind == "agent"
	input.resource.type == "Subscription"
	input.action in {"create", "update", "delete"}
}

# Proposals (#74, ADR-0025): an agent states what it believes by proposing it, and a person decides.
# No agent may accept or reject a proposal, whatever its roles and scopes, so an agent cannot approve
# its own proposal, nor another agent's. A service holding a role that reviews may, as a user may.
agent_review_denial := {
	"policy": "agents.review",
	"reason": "an agent may not accept or reject proposals; a person decides",
} if {
	input.subject.kind == "agent"
	input.action == "review"
}

# The decision ledger (#78, ADR-0026): an agent or a service records its runs and what it decided in
# them. A person is not an agent run, whatever their role. Which kinds of subject may record is data,
# data.sdlc.config.ledger.recorder_kinds; any other kind, the anonymous reader included, is refused.
agent_ledger_denial := {
	"policy": "agents.ledger",
	"reason": "only an agent or a service records runs and decisions; a person is not an agent run",
} if {
	input.action == "record"
	not input.subject.kind in object.get(data.sdlc.config, ["ledger", "recorder_kinds"], [])
}
