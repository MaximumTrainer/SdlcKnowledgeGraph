# The one rule about agents alone (#30 FR3): an agent never administers the graph, whatever its role
# or scopes, while a user with the same role and scopes may.
package sdlc.authz_test

import data.sdlc.authz
import rego.v1

test_an_agent_may_never_perform_an_admin_action if {
	superbot := {"id": "superbot", "kind": "agent", "scopes": all_scopes, "roles": ["admin"], "teams": []}
	d := decide_as(superbot, "admin", {"kind": "endpoint"})
	not d.allow
	d.policy == "agents"
	d.reason == "agents may not perform admin actions"
}

test_an_agent_without_roles_may_not_administer_either if {
	bot := {"id": "bot", "kind": "agent", "scopes": all_scopes, "teams": []}
	not decide_as(bot, "admin", {"kind": "endpoint"}).allow
}

test_a_user_with_the_same_role_may if {
	dan := {"id": "dan", "kind": "user", "scopes": all_scopes, "roles": ["admin"], "teams": []}
	decide_as(dan, "admin", {"kind": "endpoint"}).allow
}

test_a_service_that_is_not_an_agent_may if {
	connector := {"id": "c", "kind": "service", "scopes": all_scopes, "teams": []}
	decide_as(connector, "admin", {"kind": "endpoint"}).allow
}

# The agent query API (#31 FR3): /graphql/agent and /mcp are for agents and services. A person uses
# /graphql, where the same queries are open to them; the anonymous reader of a read-only instance is
# not a person who signed in, and reads both, as it reads every other route.
decide_on_agent_api(subject) := d if {
	d := authz.decision with input as {
		"subject": subject,
		"action": "query",
		"resource": {"kind": "endpoint", "filtered": true},
		"context": {"mode": "oidc", "api": "agent"},
	}
}

test_a_person_is_refused_the_agent_api if {
	alice := {"id": "alice", "kind": "user", "scopes": ["graph:read"], "roles": ["viewer"], "teams": []}
	d := decide_on_agent_api(alice)
	not d.allow
	d.policy == "agents.api"
	d.reason == "the agent query API is for agents and services; a person uses /graphql"
}

test_an_agent_may_use_the_agent_api if {
	copilot := {"id": "copilot", "kind": "agent", "scopes": ["graph:read"], "roles": ["agent-reader"], "teams": []}
	decide_on_agent_api(copilot).allow
}

test_a_service_may_use_the_agent_api if {
	connector := {"id": "c", "kind": "service", "scopes": ["graph:read"], "teams": []}
	decide_on_agent_api(connector).allow
}

test_the_anonymous_reader_may_use_the_agent_api_of_a_read_only_instance if {
	d := authz.decision with input as {
		"subject": {"id": "anonymous", "kind": "anonymous", "scopes": [], "teams": []},
		"action": "query",
		"resource": {"kind": "endpoint", "filtered": true},
		"context": {"mode": "anonymous-read-only", "api": "agent"},
	}
	d.allow
}

test_a_person_may_still_query_graphql if {
	alice := {"id": "alice", "kind": "user", "scopes": ["graph:read"], "roles": ["viewer"], "teams": []}
	authz.decision.allow with input as {
		"subject": alice,
		"action": "query",
		"resource": {"kind": "endpoint", "filtered": true},
		"context": {"mode": "oidc"},
	}
}

test_the_refused_kinds_are_configuration if {
	alice := {"id": "alice", "kind": "user", "scopes": ["graph:read"], "roles": ["viewer"], "teams": []}
	d := authz.decision with input as {
		"subject": alice,
		"action": "query",
		"resource": {"kind": "endpoint", "filtered": true},
		"context": {"mode": "oidc", "api": "agent"},
	}
		with data.sdlc.config.agent_api.refused_kinds as []
	d.allow
}

# Outbound webhooks (#76, FR5): an agent may not create, change or remove a subscription through the
# REST API, whatever its scopes and roles; a person or a service with the same ones may. Reading the
# feed is open to it as any read is.
subscription := {"kind": "node", "type": "Subscription"}

test_an_agent_may_not_subscribe_over_rest if {
	bot := {"id": "bot", "kind": "agent", "scopes": all_scopes, "teams": []}
	d := decide_as(bot, "create", subscription)
	not d.allow
	d.policy == "agents.subscriptions"
	d.reason == "an agent may not manage webhook subscriptions through the REST API"
}

test_an_agent_may_not_remove_a_subscription_either if {
	bot := {"id": "bot", "kind": "agent", "scopes": all_scopes, "teams": []}
	not decide_as(bot, "delete", subscription).allow
}

test_an_operator_may_subscribe if {
	ops := {"id": "ops", "kind": "user", "scopes": ["graph:read", "graph:write"], "roles": ["operator"], "teams": []}
	decide_as(ops, "create", subscription).allow
}

test_a_service_may_subscribe if {
	connector := {"id": "c", "kind": "service", "scopes": all_scopes, "teams": []}
	decide_as(connector, "create", subscription).allow
}

test_an_agent_may_read_the_change_feed if {
	copilot := {"id": "copilot", "kind": "agent", "scopes": ["graph:read"], "roles": ["agent-reader"], "teams": []}
	decide_as(copilot, "read", {"kind": "endpoint", "filtered": true}).allow
}

# Proposals (#74, ADR-0025): an agent states a fact only by proposing it, and a person decides.
# agent-curator may propose and may not create, update or link; no agent may review, whatever its
# roles or scopes, while a user or a service holding curator may.
copilot_curator := {"id": "copilot", "kind": "agent", "scopes": ["graph:read", "graph:write"], "roles": ["agent-curator"], "teams": []}

proposal := {"kind": "node", "type": "Proposal"}

test_an_agent_curator_may_propose if {
	decide_as(copilot_curator, "propose", proposal).allow
}

test_an_agent_curator_may_not_write_directly if {
	every action in {"create", "update", "link"} {
		d := decide_as(copilot_curator, action, {"kind": "edge"})
		not d.allow
		d.policy == "roles"
	}
}

test_an_agent_may_never_review_a_proposal if {
	superbot := {"id": "superbot", "kind": "agent", "scopes": all_scopes, "roles": ["admin"], "teams": []}
	d := decide_as(superbot, "review", proposal)
	not d.allow
	d.policy == "agents.review"
	d.reason == "an agent may not accept or reject proposals; a person decides"
}

test_an_agent_without_roles_may_not_review_either if {
	bot := {"id": "bot", "kind": "agent", "scopes": all_scopes, "teams": []}
	not decide_as(bot, "review", proposal).allow
}

test_a_curator_may_review if {
	alice := {"id": "alice", "kind": "user", "scopes": ["graph:read", "graph:write"], "roles": ["curator"], "teams": []}
	decide_as(alice, "review", proposal).allow
}

test_a_viewer_may_neither_propose_nor_review if {
	vera := {"id": "vera", "kind": "user", "scopes": ["graph:read", "graph:write"], "roles": ["viewer"], "teams": []}
	not decide_as(vera, "propose", proposal).allow
	not decide_as(vera, "review", proposal).allow
}

test_proposing_and_reviewing_need_graph_write if {
	reader := {"id": "r", "kind": "user", "scopes": ["graph:read"], "teams": []}
	every action in {"propose", "review"} {
		d := decide_as(reader, action, proposal)
		not d.allow
		d.policy == "scopes"
		d.required == ["graph:write"]
	}
}

# The decision ledger (#78, ADR-0026): an agent or a service records its runs and decisions, which is
# about attribution, not permission - a key that may only read may record what it did. A person is not
# an agent run, whatever their role, and the anonymous reader records nothing.
decide_record(subject) := d if {
	d := authz.decision with input as {
		"subject": subject,
		"action": "record",
		"resource": {"kind": "node", "type": "AgentRun"},
		"context": {"mode": "oidc"},
	}
}

test_an_agent_reader_may_record_what_it_did if {
	copilot := {"id": "copilot", "kind": "agent", "scopes": ["graph:read"], "roles": ["agent-reader"], "teams": []}
	decide_record(copilot).allow
}

test_an_agent_with_any_known_role_may_record if {
	every role in ["viewer", "curator", "operator", "admin", "agent-reader", "agent-curator"] {
		decide_record({"id": "bot", "kind": "agent", "scopes": ["graph:read"], "roles": [role], "teams": []}).allow
	}
}

test_a_service_may_record if {
	decide_record({"id": "deploy-bot", "kind": "service", "scopes": ["graph:read"], "teams": []}).allow
}

test_a_person_may_not_record_a_run if {
	alice := {"id": "alice", "kind": "user", "scopes": all_scopes, "roles": ["admin"], "teams": []}
	d := decide_record(alice)
	not d.allow
	d.policy == "agents.ledger"
	d.reason == "only an agent or a service records runs and decisions; a person is not an agent run"
}

test_recording_needs_graph_read if {
	d := decide_record({"id": "copilot", "kind": "agent", "scopes": [], "roles": ["agent-reader"], "teams": []})
	not d.allow
	d.policy == "scopes"
	d.required == ["graph:read"]
}

test_the_anonymous_reader_may_not_record if {
	d := authz.decision with input as {
		"subject": {"id": "anonymous", "kind": "anonymous"},
		"action": "record",
		"resource": {"kind": "node", "type": "AgentRun"},
		"context": {"mode": "anonymous-read-only"},
	}
	not d.allow
}

test_who_may_record_is_data if {
	alice := {"id": "alice", "kind": "user", "scopes": ["graph:read"], "roles": ["viewer"], "teams": []}
	decide_record(alice).allow with data.sdlc.config.ledger.recorder_kinds as ["agent", "service", "user"]
}
