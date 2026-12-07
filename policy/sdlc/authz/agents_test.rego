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
