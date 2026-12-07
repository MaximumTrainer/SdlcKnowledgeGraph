import { describe, expect, it, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { createMemoryHistory, createRouter } from 'vue-router'
import { server } from '@/test/msw/server'
import {
  insufficientScope,
  providing,
  READ_ONLY,
  READ_WRITE,
  sessionWith
} from '@/test/authSession'
import ProposalsView from './ProposalsView.vue'

/**
 * The review queue (#74): every fact an agent or the link engine proposed and nobody has decided.
 * What is asserted is that a curator can read each proposal - what it asserts, who proposed it, how
 * sure they were, why and on what evidence - narrow the queue by type, accept a proposal or reject
 * it with a reason, and see it leave; and that a reader is offered no decision.
 */
const proposal = (id: string, overrides = {}) => ({
  id,
  status: 'pending',
  kind: 'edge',
  payload: {
    type: 'DEPENDS_ON',
    props: { kind: 'library' },
    fromId: `Repository:github.com/acme/${id}`,
    toId: 'Repository:github.com/acme/shared-lib',
    op: 'create'
  },
  targetKey: `DEPENDS_ON:Repository:github.com/acme/${id}>Repository:github.com/acme/shared-lib`,
  proposedBy: 'copilot',
  proposedByKind: 'agent',
  confidence: 0.9,
  rationale: `declared in ${id}/build.gradle.kts`,
  evidence: ['build.gradle.kts:42', 'https://github.com/acme/payments/pull/7'],
  createdAt: '2026-12-01T10:00:00Z',
  provenance: { sourceSystem: 'agent:copilot', sourceId: id, inferred: true, confidence: 0.9 },
  validation: { warnings: [] },
  ...overrides
})

/** Every query the queue was asked for, in order, so a test can say what a filter sent. */
let listed: URLSearchParams[]
let decided: { decision: string; id: string; body: unknown }[]

const serve = (
  reply: (query: URLSearchParams) => Response = () =>
    HttpResponse.json({ items: [proposal('payments'), proposal('ledger')] })
) =>
  server.use(
    http.get('/api/v1/proposals', ({ request }) => {
      const query = new URL(request.url).searchParams
      listed.push(query)
      return reply(query)
    })
  )

const mountView = async (scopes: string[] | null = READ_WRITE, path = '/review/proposals') => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:any(.*)*', component: { template: '<div />' } }]
  })
  await router.push(path)
  const wrapper = mount(ProposalsView, {
    attachTo: document.body,
    global: {
      plugins: [router],
      provide: providing(scopes ? sessionWith(scopes) : null)
    }
  })
  await flushPromises()
  return wrapper
}

const row = (wrapper: Awaited<ReturnType<typeof mountView>>, index: number) =>
  wrapper.findAll('[data-test="proposal"]')[index]

describe('ProposalsView', () => {
  beforeEach(() => {
    listed = []
    decided = []
    document.body.innerHTML = ''
    serve()
    server.use(
      http.post('/api/v1/proposals/:id/:decision', async ({ params, request }) => {
        const text = await request.text()
        decided.push({
          decision: String(params.decision),
          id: String(params.id),
          body: text ? JSON.parse(text) : null
        })
        return HttpResponse.json(proposal(String(params.id), { status: 'accepted' }))
      })
    )
  })

  it('lists each proposal with what it asserts, who proposed it, how sure and why', async () => {
    const wrapper = await mountView()

    expect(wrapper.findAll('[data-test="proposal"]')).toHaveLength(2)
    const first = row(wrapper, 0)
    expect(first.find('[data-test="proposal-type"]').text()).toBe('DEPENDS_ON')
    expect(first.text()).toContain('github.com/acme/payments')
    expect(first.text()).toContain('github.com/acme/shared-lib')
    expect(first.find('[data-test="proposer"]').text()).toContain('copilot')
    expect(first.find('[data-test="confidence-bar"]').attributes('aria-valuenow')).toBe('90')
    expect(first.find('[data-test="rationale"]').text()).toBe(
      'declared in payments/build.gradle.kts'
    )
  })

  it('shows the evidence, a web address as a link and anything else as text', async () => {
    const wrapper = await mountView()

    const evidence = row(wrapper, 0).find('[data-test="evidence"]')
    expect(evidence.text()).toContain('build.gradle.kts:42')
    const links = evidence.findAll('a')
    expect(links).toHaveLength(1)
    expect(links[0].attributes('href')).toBe('https://github.com/acme/payments/pull/7')
    expect(links[0].attributes('rel')).toContain('noopener')
  })

  it('asks for the pending proposals, fifty at a time', async () => {
    await mountView()

    expect(Object.fromEntries(listed[0])).toEqual({ status: 'pending', limit: '50' })
  })

  it('narrows the queue by type, the link engine candidates among them', async () => {
    const wrapper = await mountView()

    const select = wrapper.find('select#filter-type')
    expect(select.findAll('option').map(option => option.element.value)).toContain('CANDIDATE_LINK')
    await select.setValue('DEPENDS_ON')
    await flushPromises()

    expect(Object.fromEntries(listed.at(-1)!)).toEqual({
      status: 'pending',
      type: 'DEPENDS_ON',
      limit: '50'
    })
  })

  it('opens on the type the address names, so a link can lead to the candidates', async () => {
    await mountView(READ_WRITE, '/review/proposals?type=CANDIDATE_LINK')

    expect(listed[0].get('type')).toBe('CANDIDATE_LINK')
  })

  it('accepts a proposal and lists the queue again without it', async () => {
    const wrapper = await mountView()
    serve(() => HttpResponse.json({ items: [proposal('ledger')] }))

    await row(wrapper, 0).find('[data-test="accept"]').trigger('click')
    await flushPromises()

    expect(decided.map(({ decision, id }) => `${decision} ${id}`)).toEqual(['accept payments'])
    expect(wrapper.findAll('[data-test="proposal"]')).toHaveLength(1)
    expect(wrapper.text()).not.toContain('github.com/acme/payments')
  })

  it('rejects a proposal only with a reason, and sends the reason', async () => {
    const wrapper = await mountView()

    await row(wrapper, 1).find('[data-test="reject"]').trigger('click')
    const confirm = row(wrapper, 1).find('[data-test="confirm-reject"]')
    expect(confirm.attributes('disabled')).toBeDefined()

    await row(wrapper, 1).find('[data-test="reject-reason"]').setValue('the manifest says api')
    expect(row(wrapper, 1).find('[data-test="confirm-reject"]').attributes('disabled')).toBe(
      undefined
    )
    await row(wrapper, 1).find('[data-test="confirm-reject"]').trigger('click')
    await flushPromises()

    expect(decided).toEqual([
      { decision: 'reject', id: 'ledger', body: { reason: 'the manifest says api' } }
    ])
  })

  it('offers a reader, and a deployment with no login, no decision', async () => {
    for (const scopes of [READ_ONLY, null]) {
      const wrapper = await mountView(scopes)

      expect(wrapper.findAll('[data-test="proposal"]')).toHaveLength(2)
      expect(wrapper.find('[data-test="accept"]').exists()).toBe(false)
      expect(wrapper.find('[data-test="reject"]').exists()).toBe(false)
      wrapper.unmount()
    }
  })

  it('says why a decision was refused', async () => {
    server.use(
      http.post('/api/v1/proposals/:id/accept', () =>
        HttpResponse.json(insufficientScope, { status: 403 })
      )
    )
    const wrapper = await mountView()

    await row(wrapper, 0).find('[data-test="accept"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role="alert"]').text()).toMatch(/graph:write/)
  })

  it('loads the next page after the cursor the last one gave', async () => {
    serve(query =>
      query.get('cursor') === 'c1'
        ? HttpResponse.json({ items: [proposal('orders')] })
        : HttpResponse.json({ items: [proposal('payments')], nextCursor: 'c1' })
    )
    const wrapper = await mountView()

    await wrapper.find('[data-test="load-more"]').trigger('click')
    await flushPromises()

    expect(listed.at(-1)!.get('cursor')).toBe('c1')
    expect(wrapper.findAll('[data-test="proposal"]')).toHaveLength(2)
    expect(wrapper.find('[data-test="load-more"]').exists()).toBe(false)
  })

  it('says when the queue is empty', async () => {
    serve(() => HttpResponse.json({ items: [] }))
    const wrapper = await mountView()

    expect(wrapper.find('[data-test="no-proposals"]').exists()).toBe(true)
  })
})
