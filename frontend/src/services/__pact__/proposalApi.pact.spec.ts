import { describe, it, expect, afterAll } from 'vitest'
import { PactV3, MatchersV3 } from '@pact-foundation/pact'
import { apiClient } from '../api'
import { proposalApi } from '../proposalApi'

const { like, eachLike, decimal, boolean, regex } = MatchersV3

/**
 * The contract for the review queue (#74, ADR-0025): the pending proposals an agent made, a
 * curator's acceptance and rejection of one, and the link engine's candidates read through the same
 * queue as proposals of type CANDIDATE_LINK (#28).
 *
 * What the review page relies on is the shape: each proposal's payload, proposer, confidence,
 * rationale and evidence, the cursor to the next page, what an acceptance wrote and the reason a
 * rejection keeps. The proposal decided on is seeded under a known id.
 */
const PENDING_PROPOSAL =
  'copilot proposed that github.com/acme/payments depends on github.com/acme/shared-lib'
const PENDING_CANDIDATE =
  'a pending naming candidate links the billing queue to github.com/acme/billing'
const PROPOSAL_ID = 'pact-proposal-1'
const PAYMENTS = 'Repository:github.com/acme/payments'
const SHARED_LIB = 'Repository:github.com/acme/shared-lib'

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

const dependsOn = {
  id: like(PROPOSAL_ID),
  kind: 'edge',
  payload: {
    type: 'DEPENDS_ON',
    fromId: like(PAYMENTS),
    toId: like(SHARED_LIB),
    props: like({ kind: 'library', manifest: 'build.gradle.kts' }),
    op: like('create')
  },
  targetKey: like(`DEPENDS_ON:${PAYMENTS}>${SHARED_LIB}`),
  proposedBy: like('copilot'),
  proposedByKind: like('agent'),
  confidence: decimal(0.9),
  rationale: like('declared in build.gradle.kts line 42'),
  evidence: eachLike('build.gradle.kts:42'),
  createdAt: regex(INSTANT, '2026-12-01T10:00:00Z'),
  provenance: {
    sourceSystem: like('agent:copilot'),
    sourceId: like(PROPOSAL_ID),
    confidence: decimal(0.9),
    inferred: boolean(true)
  }
}

describe('proposal API contract', () => {
  afterAll(() => {
    apiClient.defaults.baseURL = '/api/v1'
  })

  it('lists the pending proposals, oldest first, with the cursor to the next page', async () => {
    provider
      .given(PENDING_PROPOSAL)
      .uponReceiving('a request for the pending proposals')
      .withRequest({
        method: 'GET',
        path: '/api/v1/proposals',
        query: { status: 'pending', limit: '50' }
      })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          items: eachLike({ ...dependsOn, status: 'pending' })
        }
      })

    await provider.executeTest(async mockServer => {
      const page = await against(mockServer.url, () =>
        proposalApi.list({ status: 'pending', limit: 50 })
      )

      expect(page.items[0].payload.type).toBe('DEPENDS_ON')
      expect(page.items[0].rationale).toBe('declared in build.gradle.kts line 42')
      expect(page.items[0].provenance.sourceSystem).toBe('agent:copilot')
      expect(page.nextCursor ?? null).toBeNull()
    })
  })

  it('lists the link engine candidates in the same queue, as CANDIDATE_LINK proposals', async () => {
    provider
      .given(PENDING_CANDIDATE)
      .uponReceiving('a request for the pending CANDIDATE_LINK proposals')
      .withRequest({
        method: 'GET',
        path: '/api/v1/proposals',
        query: { status: 'pending', type: 'CANDIDATE_LINK', limit: '50' }
      })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          items: eachLike({
            id: like('link-candidate:pact-candidate-1'),
            kind: 'edge',
            status: 'pending',
            payload: {
              type: 'CANDIDATE_LINK',
              fromId: like('CloudResource:aws:arn:aws:sqs:eu-west-1:111111111111:billing-prod'),
              toId: like('Repository:github.com/acme/billing'),
              props: like({ rule: 'naming' }),
              op: like('create')
            },
            proposedBy: like('link-engine'),
            proposedByKind: like('service'),
            confidence: decimal(0.4),
            rationale: like('the naming rule proposed it'),
            evidence: eachLike('name=billing-prod')
          })
        }
      })

    await provider.executeTest(async mockServer => {
      const page = await against(mockServer.url, () =>
        proposalApi.list({ status: 'pending', type: 'CANDIDATE_LINK', limit: 50 })
      )

      expect(page.items[0].payload.type).toBe('CANDIDATE_LINK')
      expect(page.items[0].id).toBe('link-candidate:pact-candidate-1')
    })
  })

  it('accepts a proposal, answering with what it wrote', async () => {
    provider
      .given(PENDING_PROPOSAL)
      .uponReceiving('a request to accept a pending proposal')
      .withRequest({ method: 'POST', path: `/api/v1/proposals/${PROPOSAL_ID}/accept` })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          ...dependsOn,
          id: PROPOSAL_ID,
          status: 'accepted',
          decidedBy: like('test-principal'),
          decidedAt: regex(INSTANT, '2026-12-02T10:00:00Z'),
          created: { edge: { type: 'DEPENDS_ON', fromId: like(PAYMENTS), toId: like(SHARED_LIB) } }
        }
      })

    await provider.executeTest(async mockServer => {
      const accepted = await against(mockServer.url, () => proposalApi.accept(PROPOSAL_ID))

      expect(accepted.status).toBe('accepted')
      expect(accepted.created?.edge?.type).toBe('DEPENDS_ON')
    })
  })

  it('rejects a proposal with a reason, which it keeps', async () => {
    provider
      .given(PENDING_PROPOSAL)
      .uponReceiving('a request to reject a pending proposal with a reason')
      .withRequest({
        method: 'POST',
        path: `/api/v1/proposals/${PROPOSAL_ID}/reject`,
        headers: JSON_HEADERS,
        body: { reason: 'shared-lib is vendored, not depended on' }
      })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          ...dependsOn,
          id: PROPOSAL_ID,
          status: 'rejected',
          decidedBy: like('test-principal'),
          decidedAt: regex(INSTANT, '2026-12-02T10:00:00Z'),
          reason: 'shared-lib is vendored, not depended on'
        }
      })

    await provider.executeTest(async mockServer => {
      const rejected = await against(mockServer.url, () =>
        proposalApi.reject(PROPOSAL_ID, 'shared-lib is vendored, not depended on')
      )

      expect(rejected.status).toBe('rejected')
      expect(rejected.reason).toBe('shared-lib is vendored, not depended on')
    })
  })
})
