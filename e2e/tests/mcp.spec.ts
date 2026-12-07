import type { APIRequestContext, APIResponse } from '@playwright/test'
import { accessTokenOf, signIn } from '../support/session'
import { expect, test } from './fixtures'

/**
 * The MCP server and the agent query API through the web interface's proxy (#31, #97,
 * docs/AGENTS.md), as an MCP client meets them: JSON-RPC over streamable HTTP at /mcp, answered as
 * the caller, and persisted queries at /graphql/agent. `request` carries dan's token.
 */
const ACCEPT = 'application/json, text/event-stream'
const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.floor(Math.random() * 1000)}`

const rpc = (
  request: APIRequestContext,
  method: string,
  params: Record<string, unknown>,
  headers: Record<string, string> = {}
): Promise<APIResponse> =>
  request.post('/mcp', {
    headers: { Accept: ACCEPT, 'MCP-Protocol-Version': '2025-06-18', ...headers },
    data: { jsonrpc: '2.0', id: 1, method, params }
  })

const callTool = async (
  request: APIRequestContext,
  name: string,
  args: Record<string, unknown>,
  headers: Record<string, string> = {}
) => {
  const response = await rpc(request, 'tools/call', { name, arguments: args }, headers)
  expect(response.status()).toBe(200)
  return (await response.json()).result
}

test('an MCP client lists the tools the ontology generates', async ({ request }) => {
  const response = await rpc(request, 'tools/list', {})

  expect(response.status()).toBe(200)
  const names = (await response.json()).result.tools.map((tool: { name: string }) => tool.name)
  expect(names).toEqual(expect.arrayContaining(['describe_ontology', 'get_node', 'upsert_Team']))
  expect(names).not.toContain('upsert_SyncRun')
})

test('a tool call writes and reads as the caller, with citations', async ({ request }) => {
  const name = unique('mcp-team')

  const written = await callTool(request, 'upsert_Team', { props: { name } })
  expect(written.isError ?? false).toBe(false)

  const read = await callTool(request, 'get_node', { type: 'Team', key: name })
  expect(read.isError ?? false).toBe(false)
  expect(read.structuredContent.result.id).toBe(`Team:${name}`)
  expect(read.structuredContent.citations[0]).toMatchObject({
    id: `Team:${name}`,
    source: 'manual'
  })
})

test('context_pack answers a cited Markdown pack and its manifest (#79)', async ({ request }) => {
  const name = unique('mcp-pack-team')
  const written = await callTool(request, 'upsert_Team', { props: { name } })
  expect(written.isError ?? false).toBe(false)

  const pack = await callTool(request, 'context_pack', {
    anchors: [`Team:${name}`],
    budget: { maxTokens: 500 }
  })

  expect(pack.isError ?? false).toBe(false)
  expect(pack.content).toHaveLength(2)
  expect(pack.content[0].text).toMatch(
    /^# Context pack \(1 anchor, depth 2, asOf current, \d+\/500 tokens\)\n/
  )
  expect(pack.content[0].text).toContain(`## [n1] Team ${name}  (anchor)`)
  const manifest = JSON.parse(pack.content[1].text)
  expect(manifest.citations.n1).toEqual({ id: `Team:${name}` })
  expect(manifest.packHash).toMatch(/^[0-9a-f]{64}$/)
  expect(pack.structuredContent.citations.map((cited: { id: string }) => cited.id)).toContain(
    `Team:${name}`
  )
})

test('a viewer is refused a write tool in the policy own words', async ({ browser }) => {
  const page = await (await browser.newContext()).newPage()
  await signIn(page, 'viewer', '/nodes/Team')
  const token = await accessTokenOf(page)

  const refused = await callTool(
    page.request,
    'upsert_Team',
    { props: { name: unique('mcp-viewer') } },
    { Authorization: `Bearer ${token}` }
  )

  expect(refused.isError).toBe(true)
  expect(refused.content[0].text).toMatch(/^forbidden: /)
  expect(refused.content[0].text).toContain('the role viewer may not create Team')
})

test('a person is sent from the agent query API to /graphql', async ({ request }) => {
  const response = await request.post('/graphql/agent', {
    data: { id: 'findNode', variables: { id: 'Team:nobody' } }
  })

  expect(response.status()).toBe(403)
  expect(await response.json()).toMatchObject({ error: 'policy denied', policy: 'agents.api' })
})
