import { describe, it, expect, afterAll } from 'vitest'
import { PactV3, MatchersV3 } from '@pact-foundation/pact'
import { apiClient } from '../api'
import { evalApi } from '../evalApi'

const { like, eachLike, decimal, integer, boolean, regex } = MatchersV3

/**
 * The contract for the answer-quality reports (#32, ADR-0027): the latest report the eval view shows,
 * and the runs its trend is drawn from.
 *
 * What the view relies on is the shape: the run's verdict and build, its scores overall and per query
 * type, and each question's scores with the nodes its answer missed or added. The run is seeded with
 * one failed whoOwns question.
 */
const EVAL_RUN_PUBLISHED = 'an eval run has been published'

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

const scores = {
  precision: decimal(0.75),
  recall: decimal(0.75),
  f1: decimal(0.75),
  weightedRecall: decimal(0.75)
}

const aggregate = { ...scores, latencyP95Ms: integer(40), questions: integer(1) }

const run = {
  id: like('pact-eval-run-1'),
  runAt: regex(INSTANT, '2026-12-01T10:00:00Z'),
  gitSha: like('abc1234'),
  ontologyVersion: like('1.15.0'),
  policyRevision: like('sdlc-authz-1.4.0'),
  passed: boolean(false)
}

describe('answer-quality API contract', () => {
  afterAll(() => {
    apiClient.defaults.baseURL = '/api/v1'
  })

  it('reads the latest report with its scores and what each question missed', async () => {
    provider
      .given(EVAL_RUN_PUBLISHED)
      .uponReceiving('a request for the latest eval report')
      .withRequest({ method: 'GET', path: '/api/v1/eval/latest' })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          ...run,
          overall: aggregate,
          byType: { whoOwns: aggregate },
          questions: eachLike({
            id: like('q-who-owns-payments'),
            query: like('whoOwns'),
            tags: eachLike('ownership'),
            passed: boolean(false),
            ...scores,
            latencyMs: integer(40),
            missing: eachLike('Team:payments-team'),
            unexpected: eachLike('Team:web-team'),
            missingEdges: [],
            unexpectedEdges: [],
            forbiddenHits: [],
            failures: eachLike({
              reason: like('below threshold'),
              question: like('q-who-owns-payments'),
              detail: like('recall 0.75 < 1.00')
            })
          }),
          failures: eachLike({
            reason: like('below threshold'),
            question: like('q-who-owns-payments')
          })
        }
      })

    await provider.executeTest(async mockServer => {
      const report = await against(mockServer.url, () => evalApi.latest())
      expect(report.passed).toBe(false)
      expect(report.byType.whoOwns.f1).toBe(0.75)
      expect(report.questions[0].missing).toContain('Team:payments-team')
    })
  })

  it('lists the published runs, newest first', async () => {
    provider
      .given(EVAL_RUN_PUBLISHED)
      .uponReceiving('a request for the eval runs')
      .withRequest({ method: 'GET', path: '/api/v1/eval/runs', query: { limit: '20' } })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          items: eachLike({ ...run, overall: scores, byType: { whoOwns: scores } })
        }
      })

    await provider.executeTest(async mockServer => {
      const page = await against(mockServer.url, () => evalApi.runs())
      expect(page.items[0].byType.whoOwns.f1).toBe(0.75)
    })
  })
})
