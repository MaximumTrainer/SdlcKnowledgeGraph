import type { APIRequestContext } from '@playwright/test'
import { TOKEN_ENDPOINT } from '../support/session'
import { expect, test } from './fixtures'

/**
 * The agent decision ledger (#78), against the real stack.
 *
 * triage-agent, a client of the development realm registered as an agent, opens a run, records a
 * decision to open a pull request on a repository with the repository it cited, and finishes the
 * run, as an agent host would through the API. The pull request then lands in the graph naming the
 * decision's correlation id, as a connector would write it. What is asserted is that the repository's
 * page shows the decision with its agent and an outcome badge, and the agents overview lists the run.
 * `request` carries dan's token; every name is unique to the test, so it runs again without meeting.
 */
const AGENT = 'triage-agent'
const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.floor(Math.random() * 100000)}`

const agentToken = async (request: APIRequestContext) => {
  const team = await request.post('/api/v1/nodes/Team', {
    data: { props: { name: 'team-agents' } }
  })
  expect([201, 409]).toContain(team.status())
  const registered = await request.post('/api/v1/service-principals', {
    data: { name: AGENT, ownedBy: 'team-agents', description: 'The triage agent', kind: 'agent' }
  })
  expect([201, 409]).toContain(registered.status())
  const token = await request.post(TOKEN_ENDPOINT, {
    form: {
      grant_type: 'client_credentials',
      client_id: AGENT,
      client_secret: 'triage-agent-dev-only'
    }
  })
  expect(token.ok()).toBeTruthy()
  return { Authorization: `Bearer ${(await token.json()).access_token}` }
}

test('a decision an agent recorded is read on the node it acted on and in the agents overview', async ({
  page,
  request
}) => {
  const name = unique('ledger-payments')
  const key = `github.com/acme/${name}`
  const created = await request.post('/api/v1/nodes/Repository', {
    data: { props: { url: `https://${key}`, defaultBranch: 'main', topics: [], codeowners: [] } }
  })
  expect(created.status(), await created.text()).toBe(201)
  const agent = await agentToken(request)

  const goal = `bump shared-lib in ${name}`
  const run = await request.post('/api/v1/agent-runs', {
    headers: agent,
    data: { goal, host: 'github-actions' }
  })
  expect(run.status(), await run.text()).toBe(201)
  const runId = (await run.json()).id as string
  const rationale = `1 dependent of ${name}, confidence 0.95`
  const decision = await request.post(`/api/v1/agent-runs/${runId}/decisions`, {
    headers: agent,
    data: {
      kind: 'act',
      action: 'open-pr',
      target: `Repository:${key}`,
      rationale,
      cites: [{ nodeId: `Repository:${key}`, query: 'blastRadius' }]
    }
  })
  expect(decision.status(), await decision.text()).toBe(201)
  const { decisionRef, trailer } = await decision.json()
  expect(trailer).toBe(`Sdlc-Decision: ${decisionRef}`)
  const finished = await request.post(`/api/v1/agent-runs/${runId}/finish`, {
    headers: agent,
    data: { status: 'succeeded' }
  })
  expect(finished.status(), await finished.text()).toBe(200)

  const pullRequest = await request.post('/api/v1/nodes/PullRequest', {
    data: {
      props: {
        repositoryKey: key,
        number: 7,
        url: `https://${key}/pull/7`,
        title: 'Bump shared-lib',
        state: 'open',
        decisionRef
      }
    }
  })
  expect(pullRequest.status(), await pullRequest.text()).toBe(201)

  await page.goto(`/nodes/Repository/${key}`)
  const row = page.getByTestId('agent-decision').filter({ hasText: rationale })
  await expect(row).toHaveCount(1)
  await expect(row).toContainText(AGENT)
  await expect(row).toContainText('open-pr')
  await expect(row.getByTestId('outcome-badge')).toHaveText('pr.opened')

  await page.goto('/admin/agents')
  await page.getByTestId('filter-agent').fill(AGENT)
  await page.getByTestId('filter-status').selectOption('succeeded')
  await page.getByTestId('filter-apply').click()
  const listed = page.getByTestId('agent-run').filter({ hasText: goal })
  await expect(listed).toHaveCount(1)
  await expect(listed.getByTestId('run-decisions')).toHaveText('1')
})
