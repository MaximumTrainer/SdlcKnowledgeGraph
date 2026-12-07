import type { APIRequestContext } from '@playwright/test'
import { expect, test } from './fixtures'

/**
 * The proposal queue (#74), against the real stack.
 *
 * A fact is proposed through the API, as an agent would propose it, and decided on the review page,
 * as a curator would. dan holds no role, so the default policy lets him do both; what is asserted is
 * that the proposal is read on the page with its rationale, that accepting it writes the fact, and
 * that the fact then reads on its node's page as stated by a person rather than inferred.
 *
 * Every name is unique to the test, so the tests run beside each other and again without meeting.
 */
const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.floor(Math.random() * 100000)}`

const createRepository = async (request: APIRequestContext, name: string) => {
  const key = `github.com/acme/${name}`
  const response = await request.post('/api/v1/nodes/Repository', {
    data: {
      props: { url: `https://${key}`, defaultBranch: 'main', topics: [], codeowners: [] }
    }
  })
  expect(response.status(), await response.text()).toBe(201)
  return key
}

const proposeDependency = async (
  request: APIRequestContext,
  from: string,
  to: string,
  rationale: string
) => {
  const response = await request.post('/api/v1/proposals', {
    data: {
      kind: 'edge',
      payload: {
        type: 'DEPENDS_ON',
        fromId: `Repository:${from}`,
        toId: `Repository:${to}`,
        props: { kind: 'library' }
      },
      confidence: 0.9,
      rationale,
      evidence: ['build.gradle.kts:42']
    }
  })
  expect(response.status(), await response.text()).toBe(201)
  return (await response.json()).id as string
}

test.describe('proposal review', () => {
  test('a proposed dependency is read, accepted, and then stands as a stated fact', async ({
    page,
    request
  }) => {
    const dependent = await createRepository(request, unique('payments'))
    const dependency = await createRepository(request, unique('shared'))
    const rationale = `declared in ${dependent} build.gradle.kts`
    const id = await proposeDependency(request, dependent, dependency, rationale)

    await page.goto('/review/proposals?type=DEPENDS_ON')
    const row = page.getByTestId('proposal').filter({ hasText: rationale })
    await expect(row).toHaveCount(1)
    await expect(row.getByTestId('proposal-type')).toHaveText('DEPENDS_ON')
    await expect(row.getByTestId('evidence')).toContainText('build.gradle.kts:42')

    await row.getByTestId('accept').click()
    await expect(row).toHaveCount(0)

    const decided = await (await request.get(`/api/v1/proposals/${id}`)).json()
    expect(decided.status).toBe('accepted')

    await page.goto(`/nodes/Repository/${dependent}`)
    const edge = page
      .locator('[data-test="relationship"][data-relationship="DEPENDS_ON"]')
      .filter({ hasText: dependency })
    await expect(edge).toHaveCount(1)
    await expect(edge.getByTestId('source-badge')).toHaveText('manual')
    await expect(edge.getByTestId('inferred-badge')).toHaveCount(0)
  })

  test('a rejected proposal leaves the queue and writes nothing', async ({ page, request }) => {
    const dependent = await createRepository(request, unique('ledger'))
    const dependency = await createRepository(request, unique('shared'))
    const rationale = `guessed from ${dependent} README`
    const id = await proposeDependency(request, dependent, dependency, rationale)

    await page.goto('/review/proposals?type=DEPENDS_ON')
    const row = page.getByTestId('proposal').filter({ hasText: rationale })
    await row.getByTestId('reject').click()
    await row.getByTestId('reject-reason').fill('the README names a different library')
    await row.getByTestId('confirm-reject').click()
    await expect(row).toHaveCount(0)

    const decided = await (await request.get(`/api/v1/proposals/${id}`)).json()
    expect(decided.status).toBe('rejected')
    expect(decided.reason).toBe('the README names a different library')
    const edges = await (
      await request.get(
        `/api/v1/edges?nodeId=${encodeURIComponent(`Repository:${dependent}`)}&direction=out&edgeType=DEPENDS_ON`
      )
    ).json()
    expect(JSON.stringify(edges)).not.toContain(dependency)
  })
})
