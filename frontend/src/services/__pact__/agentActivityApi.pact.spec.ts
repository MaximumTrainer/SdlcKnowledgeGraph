import { describe, it, expect, afterAll } from 'vitest'
import { PactV3, MatchersV3 } from '@pact-foundation/pact'
import { apiClient } from '../api'
import { agentApi } from '../agentApi'

const { like, eachLike, decimal, integer, boolean, regex } = MatchersV3

/**
 * The contract for the agent decision ledger's reads (#78, ADR-0026): the decisions agents made about
 * a node, shown on its page, and the runs the agents overview lists, with one run read whole.
 *
 * What the screens rely on is the shape: each decision's action, kind, rationale and correlation id,
 * the run that made it and the agent behind it, how many facts it cited, and what came of it. The run
 * is seeded under a known id, with one decision whose deployment failed.
 */
const COPILOT_DECIDED =
  'copilot decided to open a pull request on github.com/acme/payments, and its deployment failed'
const RUN_ID = 'pact-run-1'
const PAYMENTS = 'Repository:github.com/acme/payments'

const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$/
const JSON_HEADERS = { 'Content-Type': 'application/json' }

const provider = new PactV3({
  consumer: 'sdlc-graph-frontend',
  provider: 'sdlc-graph-backend',
  dir: '../contracts/pacts'
})

const against = async <T>(mockServerUrl: string, call: () => Promise<T>): Promise<T> => {
  apiClient.defaults.baseURL = `${mockServerUrl}/api/v1`
  return call()
}

const outcome = {
  nodeId: like('Deployment:ghcr.io/acme/payments@sha256:abc#production'),
  outcomeKind: like('deployment.failed'),
  observedAt: regex(INSTANT, '2026-12-01T11:00:00Z')
}

const decision = {
  id: like('pact-decision-1'),
  runId: like(RUN_ID),
  agentId: like('copilot'),
  kind: like('act'),
  action: like('open-pr'),
  target: like(PAYMENTS),
  rationale: like('1 dependent, confidence 0.95'),
  decidedAt: regex(INSTANT, '2026-12-01T10:05:00Z'),
  decisionRef: like('pact-ref-1'),
  trailer: like('Sdlc-Decision: pact-ref-1'),
  cites: eachLike({
    nodeId: like('Repository:github.com/acme/shared-lib'),
    query: like('blastRadius'),
    confidenceSeen: decimal(0.95),
    observedAtSeen: regex(INSTANT, '2026-11-30T09:00:00Z')
  }),
  outcomes: eachLike(outcome)
}

const run = {
  id: like(RUN_ID),
  agentId: like('copilot'),
  agentKind: like('agent'),
  goal: like('bump shared-lib in payments'),
  host: like('github-actions'),
  status: like('succeeded'),
  startedAt: regex(INSTANT, '2026-12-01T10:00:00Z'),
  finishedAt: regex(INSTANT, '2026-12-01T10:30:00Z'),
  queryCount: integer(2),
  decisionCount: integer(1)
}

describe('agent ledger API contract', () => {
  afterAll(() => {
    apiClient.defaults.baseURL = '/api/v1'
  })

  it("reads the agents' decisions about a node, newest first, with what came of each", async () => {
    provider
      .given(COPILOT_DECIDED)
      .uponReceiving("a request for the agents' activity on a repository")
      .withRequest({
        method: 'GET',
        path: '/api/v1/graph/agent-activity',
        query: { nodeId: PAYMENTS }
      })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          items: eachLike({
            decision,
            run: { id: like(RUN_ID), agentId: like('copilot'), host: like('github-actions') },
            citedCount: integer(1),
            outcomes: eachLike(outcome)
          }),
          truncated: boolean(false),
          truncatedByPolicy: integer(0)
        }
      })

    await provider.executeTest(async mockServer => {
      const activity = await against(mockServer.url, () => agentApi.activity(PAYMENTS))
      expect(activity.items[0].decision.action).toBe('open-pr')
      expect(activity.items[0].run.agentId).toBe('copilot')
      expect(activity.items[0].outcomes[0].outcomeKind).toBe('deployment.failed')
    })
  })

  it('lists the runs, newest first', async () => {
    provider
      .given(COPILOT_DECIDED)
      .uponReceiving('a request for the agent runs')
      .withRequest({ method: 'GET', path: '/api/v1/agent-runs', query: { limit: '50' } })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: { items: eachLike(run) }
      })

    await provider.executeTest(async mockServer => {
      const page = await against(mockServer.url, () => agentApi.runs({ limit: 50 }))
      expect(page.items[0].id).toBe(RUN_ID)
      expect(page.items[0].decisionCount).toBe(1)
    })
  })

  it('reads one run with its decisions and their outcomes', async () => {
    provider
      .given(COPILOT_DECIDED)
      .uponReceiving('a request for one agent run')
      .withRequest({ method: 'GET', path: `/api/v1/agent-runs/${RUN_ID}` })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: { ...run, decisions: eachLike(decision) }
      })

    await provider.executeTest(async mockServer => {
      const detail = await against(mockServer.url, () => agentApi.run(RUN_ID))
      expect(detail.decisions[0].trailer).toBe('Sdlc-Decision: pact-ref-1')
    })
  })
})
