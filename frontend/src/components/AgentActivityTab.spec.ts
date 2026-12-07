import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { createMemoryHistory, createRouter } from 'vue-router'
import { server } from '@/test/msw/server'
import AgentActivityTab from './AgentActivityTab.vue'

/**
 * The agent activity on a node's page (#78): each decision an agent made about the node, newest
 * first - what it did, which agent, when, why - with a badge for each outcome, coloured by whether
 * it went well, and the citations the policy withheld counted rather than shown.
 */
const PAYMENTS = 'Repository:github.com/acme/payments'

const item = (action: string, outcomes: { outcomeKind: string }[], kind = 'act') => ({
  decision: {
    id: `d-${action}`,
    runId: 'run-1',
    agentId: 'copilot',
    kind,
    action,
    target: PAYMENTS,
    rationale: `why ${action}`,
    decidedAt: '2026-12-01T10:05:00Z',
    decisionRef: `ref-${action}`,
    trailer: `Sdlc-Decision: ref-${action}`,
    cites: [],
    outcomes: []
  },
  run: { id: 'run-1', agentId: 'copilot', host: 'github-actions' },
  citedCount: 2,
  outcomes: outcomes.map(o => ({
    nodeId: 'Deployment:ghcr.io/acme/payments#production',
    observedAt: '2026-12-01T11:00:00Z',
    ...o
  }))
})

const mountTab = async () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:any(.*)*', component: { template: '<div />' } }]
  })
  const wrapper = mount(AgentActivityTab, {
    props: { nodeId: PAYMENTS },
    global: { plugins: [router] }
  })
  await flushPromises()
  return wrapper
}

describe('AgentActivityTab', () => {
  it('lists each decision with its agent, action, rationale and outcome badges', async () => {
    let asked: string | null = null
    server.use(
      http.get('/api/v1/graph/agent-activity', ({ request }) => {
        asked = new URL(request.url).searchParams.get('nodeId')
        return HttpResponse.json({
          items: [
            item('open-pr', [{ outcomeKind: 'deployment.failed' }]),
            item('no-change', [], 'abstain')
          ],
          truncated: false,
          truncatedByPolicy: 1
        })
      })
    )

    const wrapper = await mountTab()

    expect(asked).toBe(PAYMENTS)
    const rows = wrapper.findAll('[data-test="agent-decision"]')
    expect(rows).toHaveLength(2)
    expect(rows[0].text()).toContain('copilot')
    expect(rows[0].text()).toContain('open-pr')
    expect(rows[0].text()).toContain('why open-pr')
    expect(rows[0].text()).toContain('2 cited')
    const badge = rows[0].find('[data-test="outcome-badge"]')
    expect(badge.text()).toBe('deployment.failed')
    expect(badge.classes()).toContain('bad')
    expect(rows[1].text()).toContain('abstain')
    expect(rows[1].find('[data-test="outcome-badge"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="agent-activity-withheld"]').text()).toContain('1')
  })

  it('says so when no agent has acted on the node', async () => {
    const wrapper = await mountTab()

    expect(wrapper.findAll('[data-test="agent-decision"]')).toHaveLength(0)
    expect(wrapper.text()).toContain('No agent has recorded a decision about this node.')
  })

  it('says so when the activity cannot be read', async () => {
    server.use(
      http.get('/api/v1/graph/agent-activity', () => new HttpResponse(null, { status: 500 }))
    )

    const wrapper = await mountTab()

    expect(wrapper.text()).toContain('The agent activity could not be loaded.')
  })
})
