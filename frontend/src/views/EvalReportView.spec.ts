import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { server } from '@/test/msw/server'
import EvalReportView from './EvalReportView.vue'

/**
 * Answer quality (#32): the latest report's F1 overall and per query type with each type's trend,
 * and every question, which opens to the nodes its answer missed and the ones it should not have
 * returned.
 */
const aggregate = (f1: number, overrides = {}) => ({
  precision: f1,
  recall: f1,
  f1,
  weightedRecall: f1,
  latencyP95Ms: 40,
  questions: 1,
  ...overrides
})

const question = (id: string, overrides = {}) => ({
  id,
  query: 'whoOwns',
  tags: [],
  passed: true,
  precision: 1,
  recall: 1,
  f1: 1,
  weightedRecall: 1,
  latencyMs: 12,
  missing: [],
  unexpected: [],
  missingEdges: [],
  unexpectedEdges: [],
  forbiddenHits: [],
  failures: [],
  ...overrides
})

const report = {
  id: 'run-2',
  runAt: '2026-12-02T10:00:00Z',
  gitSha: 'abc1234',
  ontologyVersion: '1.15.0',
  policyRevision: 'sdlc-authz-1.4.0',
  passed: false,
  overall: aggregate(0.88, { questions: 2 }),
  byType: {
    whoOwns: aggregate(0.75),
    blastRadius: aggregate(1, { edgeF1: 1 })
  },
  questions: [
    question('q-blast-radius', { query: 'blastRadius' }),
    question('q-who-owns', {
      passed: false,
      recall: 0.5,
      f1: 0.75,
      missing: ['Team:payments-team'],
      unexpected: ['Team:web-team'],
      failures: [
        { reason: 'below threshold', question: 'q-who-owns', detail: 'recall 0.50 < 1.00' }
      ]
    })
  ],
  failures: [{ reason: 'below threshold', question: 'q-who-owns' }]
}

const summary = (id: string, whoOwns: number) => ({
  id,
  runAt: '2026-12-01T10:00:00Z',
  gitSha: 'abc',
  ontologyVersion: '1.15.0',
  policyRevision: 'sdlc-authz-1.4.0',
  passed: true,
  overall: { f1: whoOwns },
  byType: { whoOwns: { f1: whoOwns }, blastRadius: { f1: 1 } }
})

const mountView = async () => {
  const wrapper = mount(EvalReportView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

describe('EvalReportView', () => {
  it('shows the overall F1 and each query type with its trend', async () => {
    server.use(
      http.get('/api/v1/eval/latest', () => HttpResponse.json(report)),
      http.get('/api/v1/eval/runs', () =>
        HttpResponse.json({ items: [summary('run-2', 0.75), summary('run-1', 1)] })
      )
    )

    const wrapper = await mountView()

    expect(wrapper.find('[data-test="eval-overall-f1"]').text()).toBe('0.88')
    expect(wrapper.find('[data-test="eval-verdict"]').text()).toBe('failed')
    const rows = wrapper.findAll('[data-test="eval-type"]')
    expect(rows.map(row => row.find('th').text())).toEqual(['blastRadius', 'whoOwns'])
    expect(rows[1].find('[data-test="eval-type-f1"]').text()).toBe('0.75')
    expect(wrapper.findAll('[data-test="eval-sparkline"]')).toHaveLength(2)
    wrapper.unmount()
  })

  it('opens a failed question to what its answer missed and added', async () => {
    server.use(
      http.get('/api/v1/eval/latest', () => HttpResponse.json(report)),
      http.get('/api/v1/eval/runs', () => HttpResponse.json({ items: [] }))
    )

    const wrapper = await mountView()

    expect(wrapper.find('[data-test="eval-question-detail"]').exists()).toBe(false)
    const failed = wrapper.findAll('[data-test="eval-question"]')[1]
    await failed.find('button').trigger('click')

    const detail = wrapper.find('[data-test="eval-question-detail"]')
    expect(detail.find('[data-test="eval-missing"]').text()).toContain('Team:payments-team')
    expect(detail.find('[data-test="eval-unexpected"]').text()).toContain('Team:web-team')
    expect(detail.text()).toContain('recall 0.50 < 1.00')
    expect(wrapper.find('[data-test="eval-sparkline"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('says so when no run has been published', async () => {
    server.use(
      http.get('/api/v1/eval/latest', () =>
        HttpResponse.json({ error: 'no eval run has been published' }, { status: 404 })
      ),
      http.get('/api/v1/eval/runs', () => HttpResponse.json({ items: [] }))
    )

    const wrapper = await mountView()

    expect(wrapper.find('[data-test="eval-none"]').exists()).toBe(true)
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('reports a failure to load', async () => {
    server.use(
      http.get('/api/v1/eval/latest', () => new HttpResponse(null, { status: 500 })),
      http.get('/api/v1/eval/runs', () => HttpResponse.json({ items: [] }))
    )

    const wrapper = await mountView()

    expect(wrapper.find('[role="alert"]').text()).toContain('could not be loaded')
    wrapper.unmount()
  })
})
