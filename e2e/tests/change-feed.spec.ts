import { expect, test } from './fixtures'

/**
 * The change feed through the web interface's proxy (#76, docs/ADAPTERS.md): a client that follows
 * the stream hears about a write as it happens, so the proxy must pass each event on as it comes
 * rather than holding the response until it ends. The page reads the same change, and the cursor it
 * hands back is where a client resumes from.
 *
 * The stack is shared, so the test writes a team no other run names and looks only for its event.
 */
const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.floor(Math.random() * 1000)}`

interface StreamedEvent {
  id?: string
  event?: string
  data: string
}

/** Reads server-sent events from [body] until one satisfies [wanted], or the stream ends. */
async function waitForEvent(
  body: ReadableStream<Uint8Array>,
  wanted: (event: StreamedEvent) => boolean
): Promise<StreamedEvent | null> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let buffered = ''
  for (;;) {
    const { value, done } = await reader.read()
    if (done) return null
    buffered += decoder.decode(value, { stream: true })
    let end = buffered.indexOf('\n\n')
    while (end >= 0) {
      const block = buffered.slice(0, end)
      buffered = buffered.slice(end + 2)
      end = buffered.indexOf('\n\n')
      const event: StreamedEvent = { data: '' }
      for (const line of block.split('\n')) {
        if (line.startsWith('id:')) event.id = line.slice(3).trim()
        else if (line.startsWith('event:')) event.event = line.slice(6).trim()
        else if (line.startsWith('data:')) event.data += line.slice(5).trim()
      }
      if (event.data && wanted(event)) {
        await reader.cancel()
        return event
      }
    }
  }
}

test.describe('change feed', () => {
  test('a stream through the proxy hears about a write as it happens', async ({
    request,
    session,
    baseURL
  }) => {
    const name = unique('streamed-team')
    const aborted = new AbortController()
    const stream = await fetch(`${baseURL}/api/v1/changes/stream?types=Team`, {
      headers: {
        Accept: 'text/event-stream',
        Authorization: `Bearer ${String(session?.user.access_token)}`
      },
      signal: aborted.signal
    })
    expect(stream.status).toBe(200)
    expect(stream.headers.get('content-type')).toContain('text/event-stream')

    try {
      const heard = waitForEvent(stream.body!, event => event.data.includes(name))
      const created = await request.post('/api/v1/nodes/Team', { data: { props: { name } } })
      expect(created.status(), await created.text()).toBe(201)

      const timeout = new Promise<null>(resolve => setTimeout(() => resolve(null), 15_000))
      const event = await Promise.race([heard, timeout])

      expect(event, 'the event arrives while the stream is still open').not.toBeNull()
      expect(event?.event).toBe('node.created')
      expect(Number(event?.id)).toBeGreaterThan(0)
      expect(JSON.parse(event!.data)).toMatchObject({ targetType: 'Team', targetKey: name })
    } finally {
      aborted.abort()
    }
  })

  test('a page of changes names the write and the cursor to resume from', async ({ request }) => {
    const head = await request.get('/api/v1/changes?limit=1')
    expect(head.status()).toBe(200)
    const { latestSequence } = await head.json()

    const name = unique('paged-team')
    const created = await request.post('/api/v1/nodes/Team', { data: { props: { name } } })
    expect(created.status(), await created.text()).toBe(201)

    const page = await request.get(`/api/v1/changes?cursor=${latestSequence}&types=Team&limit=1000`)
    expect(page.status()).toBe(200)
    const body = await page.json()
    const mine = body.items.find((item: { targetKey: string }) => item.targetKey === name)
    expect(mine).toMatchObject({ op: 'node.created', targetType: 'Team', subjectKind: 'user' })
    expect(body.nextCursor).toBeGreaterThanOrEqual(mine.sequence)
  })
})
