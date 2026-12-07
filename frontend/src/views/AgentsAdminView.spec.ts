import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { createMemoryHistory, createRouter } from 'vue-router'
import { server } from '@/test/msw/server'
import AgentsAdminView from './AgentsAdminView.vue'

/**
 * The agents overview (#78): every run an agent or service recorded, newest first, with its status
 * and how many queries and decisions it made, narrowed by agent or status; a run opens to its
 * decisions and what came of each.
 */
const run = (id: string, overrides = {}) => ({
  id,
  agentId: 'copilot',
  agentKind: 'agent',
  goal: `goal of ${id}`,
  host: 'github-actions',
  status: 'succeeded',
  startedAt: '2026-12-01T10:00:00Z',
  finishedAt: '2026-12-01T10:30:00Z',
  queryCount: 3,
  decisionCount: 1,
  ...overrides
})

const mountView = async () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:any(.*)*', component: { template: '<div />' } }]
  })
  await router.push('/admin/agents')
  const wrapper = mount(AgentsAdminView, { attachTo: document.body, global: { plugins: [router] } })
  await flushPromises()
  return wrapper
}

describe('AgentsAdminView', () => {
  it('lists the runs with their agent, status and counts, and filters them', async () => {
    const asked: URLSearchParams[] = []
    server.use(
      http.get('/api/v1/agent-runs', ({ request }) => {
        asked.push(new URL(request.url).searchParams)
        return HttpResponse.json({
          items: [run('run-1'), run('run-2', { agentId: 'deploy-bot', status: 'abandoned' })]
        })
      })
    )

    const wrapper = await mountView()

    const rows = wrapper.findAll('[data-test="agent-run"]')
    expect(rows).toHaveLength(2)
    expect(rows[0].text()).toContain('copilot')
    expect(rows[0].text()).toContain('goal of run-1')
    expect(rows[0].text()).toContain('succeeded')
    expect(rows[0].find('[data-test="run-decisions"]').text()).toBe('1')
    expect(rows[1].text()).toContain('abandoned')

    await wrapper.find('[data-test="filter-agent"]').setValue('copilot')
    await wrapper.find('[data-test="filter-status"]').setValue('running')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    const last = asked[asked.length - 1]
    expect(last.get('agentId')).toBe('copilot')
    expect(last.get('status')).toBe('running')
    wrapper.unmount()
  })

  it('opens a run to its decisions and their outcomes', async () => {
    server.use(
      http.get('/api/v1/agent-runs', () => HttpResponse.json({ items: [run('run-1')] })),
      http.get('/api/v1/agent-runs/run-1', () =>
        HttpResponse.json({
          ...run('run-1'),
          decisions: [
            {
              id: 'd-1',
              runId: 'run-1',
              agentId: 'copilot',
              kind: 'act',
              action: 'promote-deployment',
              target: 'Repository:github.com/acme/payments',
              rationale: 'blast radius 2 at 0.95',
              decidedAt: '2026-12-01T10:05:00Z',
              decisionRef: 'ref-1',
              trailer: 'Sdlc-Decision: ref-1',
              cites: [{ nodeId: 'Repository:github.com/acme/shared-lib', query: 'blastRadius' }],
              outcomes: [
                {
                  nodeId: 'Deployment:x',
                  outcomeKind: 'deployment.succeeded',
                  observedAt: '2026-12-01T11:00:00Z'
                }
              ]
            }
          ]
        })
      )
    )

    const wrapper = await mountView()
    await wrapper.find('[data-test="agent-run"] button').trigger('click')
    await flushPromises()

    const decision = wrapper.find('[data-test="run-decision"]')
    expect(decision.text()).toContain('promote-deployment')
    expect(decision.text()).toContain('blast radius 2 at 0.95')
    expect(decision.text()).toContain('Sdlc-Decision: ref-1')
    const badge = decision.find('[data-test="outcome-badge"]')
    expect(badge.text()).toBe('deployment.succeeded')
    expect(badge.classes()).toContain('good')
    wrapper.unmount()
  })

  it('says so when no agent has recorded a run', async () => {
    server.use(http.get('/api/v1/agent-runs', () => HttpResponse.json({ items: [] })))

    const wrapper = await mountView()

    expect(wrapper.text()).toContain('No agent has recorded a run yet.')
    wrapper.unmount()
  })
})
