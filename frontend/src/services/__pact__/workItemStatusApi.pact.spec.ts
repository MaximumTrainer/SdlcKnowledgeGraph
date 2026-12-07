import { describe, it, expect, afterAll } from 'vitest'
import { PactV3, MatchersV3 } from '@pact-foundation/pact'
import { apiClient, lineageApi } from '../api'

const { like, eachLike, regex } = MatchersV3

/**
 * The contract for a work item's status (#89, FR5): its state in each environment, computed by the
 * derivation that publishes `work_item.live` and `work_item.regressed` on the change feed, so a
 * consumer that missed events can reconcile.
 *
 * The work item travels as a query parameter, as for its deployments (#85): a URI holds `//`, which
 * no path segment can carry. What the consumer relies on is each environment with its key and tier,
 * one of the four states, and the deployment that decided it.
 */
const LIVE = 'work item chorus://task/01JABC is live in production'
const EMPTY = 'no work items exist'

const WORK_ITEM_URI = 'chorus://task/01JABC'
const WORK_ITEM_ID = `ExternalWorkItem:${WORK_ITEM_URI}`
const DEPLOYMENT_ID = 'Deployment:acme/payments:1.4.0#production#1789297200'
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

describe('work item status API contract', () => {
  afterAll(() => {
    apiClient.defaults.baseURL = '/api/v1'
  })

  it('answers the state of a work item in each environment', async () => {
    provider
      .given(LIVE)
      .uponReceiving('a request for the status of chorus://task/01JABC')
      .withRequest({
        method: 'GET',
        path: '/api/v1/work-items/status',
        query: { uri: WORK_ITEM_URI }
      })
      .willRespondWith({
        status: 200,
        headers: JSON_HEADERS,
        body: {
          workItem: { id: WORK_ITEM_ID, uri: WORK_ITEM_URI, system: 'chorus' },
          environments: eachLike({
            environment: {
              id: like('Environment:production'),
              key: 'production',
              tier: like('other')
            },
            state: regex(/^(live|regressed|never_deployed|unknown)$/, 'live'),
            deploymentId: like(DEPLOYMENT_ID),
            deployedAt: regex(INSTANT, '2026-09-13T11:00:00Z'),
            changes: eachLike('a1b2c3')
          })
        }
      })

    await provider.executeTest(async mockServer => {
      const status = await against(mockServer.url, () => lineageApi.workItemStatus(WORK_ITEM_URI))

      expect(status.workItem.uri).toBe(WORK_ITEM_URI)
      expect(status.environments[0].environment.key).toBe('production')
      expect(status.environments[0].state).toBe('live')
      expect(status.environments[0].changes).toEqual(['a1b2c3'])
    })
  })

  it('refuses a work item the graph does not hold, naming it', async () => {
    provider
      .given(EMPTY)
      .uponReceiving('a request for the status of a work item that does not exist')
      .withRequest({
        method: 'GET',
        path: '/api/v1/work-items/status',
        query: { uri: 'chorus://task/nothing' }
      })
      .willRespondWith({
        status: 404,
        headers: JSON_HEADERS,
        body: { error: 'node not found', missing: ['ExternalWorkItem:chorus://task/nothing'] }
      })

    await provider.executeTest(async mockServer => {
      const failure = await against(mockServer.url, () =>
        lineageApi.workItemStatus('chorus://task/nothing').catch(error => error.response)
      )

      expect(failure.status).toBe(404)
      expect(failure.data.missing).toEqual(['ExternalWorkItem:chorus://task/nothing'])
    })
  })
})
