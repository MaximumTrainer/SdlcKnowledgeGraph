import type { APIRequestContext } from '@playwright/test'
import { expect, test } from './fixtures'

/**
 * Derived lifecycle events through the web interface's proxy (#89, ADR-0024): a deployment of an
 * artifact containing a change that implements a work item makes the work item live, the change
 * feed says so once, filtered by event kind and tier, and the work item's status reconciles to it.
 *
 * Derivation runs after the deployment's writes commit, so the test polls the feed. The stack is
 * shared and not reset between tests, so every repository, sha, URI and environment is unique.
 */
const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.floor(Math.random() * 100000)}`

const uniqueSha = () =>
  `${Date.now().toString(16)}${Math.floor(Math.random() * 0xffff)
    .toString(16)
    .padStart(4, '0')}`

const created = async (request: APIRequestContext, type: string, props: unknown) => {
  const response = await request.post(`/api/v1/nodes/${type}`, { data: { props } })
  expect(response.status(), `${type}: ${await response.text()}`).toBeLessThan(300)
  return (await response.json()).id as string
}

const linked = async (request: APIRequestContext, type: string, fromId: string, toId: string) => {
  const response = await request.post('/api/v1/edges', { data: { type, fromId, toId } })
  expect(response.status(), `${type}: ${await response.text()}`).toBeLessThan(300)
}

interface FeedEvent {
  op: string
  workItemUri?: string
  environmentKey?: string
  environmentTier?: string
  deploymentId?: string
  changeSha?: string
  eventId?: string
}

test.describe('work item lifecycle events', () => {
  test('a deployment carrying a work item makes it live, once, and its status says so', async ({
    request
  }) => {
    const head = await request.get('/api/v1/changes?limit=1')
    expect(head.status()).toBe(200)
    const { latestSequence } = await head.json()

    const repositoryKey = `github.com/acme/${unique('payments')}`
    const sha = uniqueSha()
    const uri = `chorus://task/${unique('01J')}`
    const environment = unique('production')
    const name = `acme/${unique('payments')}`

    const change = await created(request, 'Change', {
      sha,
      repositoryKey,
      committedAt: '2026-09-13T10:00:00Z'
    })
    const workItem = await created(request, 'ExternalWorkItem', { uri, system: 'chorus' })
    await linked(request, 'IMPLEMENTS', change, workItem)
    const artifact = await created(request, 'Artifact', {
      registry: 'ghcr.io',
      name,
      version: '1.4.0',
      artifactType: 'container-image'
    })
    await linked(request, 'CONTAINS', artifact, change)
    const target = await created(request, 'Environment', {
      name: environment,
      type: 'production',
      tier: 'production'
    })
    const environmentKey = target.slice('Environment:'.length)
    const deployment = await created(request, 'Deployment', {
      artifactKey: artifact.slice('Artifact:'.length),
      environmentKey,
      artifactId: artifact.slice('Artifact:'.length),
      environmentId: environmentKey,
      deployedAt: '2026-09-13T11:00:00Z',
      status: 'SUCCESS'
    })
    await linked(request, 'DEPLOYED_TO', artifact, deployment)
    await linked(request, 'TO_ENVIRONMENT', deployment, target)

    const mine = async (): Promise<FeedEvent[]> => {
      const page = await request.get(
        `/api/v1/changes?cursor=${latestSequence}&limit=1000&ops=work_item.live&environmentTiers=production`
      )
      expect(page.status(), await page.text()).toBe(200)
      const body = await page.json()
      return (body.items as FeedEvent[]).filter(event => event.workItemUri === uri)
    }

    await expect.poll(async () => (await mine()).length, { timeout: 15_000 }).toBe(1)
    const [live] = await mine()
    expect(live).toMatchObject({
      op: 'work_item.live',
      environmentKey,
      environmentTier: 'production',
      deploymentId: deployment,
      changeSha: sha
    })
    expect(live.eventId).toMatch(/^[0-9a-f]{64}$/)

    const status = await request.get(`/api/v1/work-items/status?uri=${encodeURIComponent(uri)}`)
    expect(status.status(), await status.text()).toBe(200)
    const body = await status.json()
    expect(body.workItem.uri).toBe(uri)
    expect(body.environments).toEqual([
      expect.objectContaining({
        environment: expect.objectContaining({ key: environmentKey, tier: 'production' }),
        state: 'live',
        deploymentId: deployment
      })
    ])
  })
})
