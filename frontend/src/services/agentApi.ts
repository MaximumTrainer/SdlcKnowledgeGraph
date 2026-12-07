import { apiClient as client } from './api'

/** Where a run stands (#78): going on, finished well or badly, or left open past the timeout. */
export type RunStatus = 'running' | 'succeeded' | 'failed' | 'abandoned'
export const RUN_STATUSES: RunStatus[] = ['running', 'succeeded', 'failed', 'abandoned']

/** One invocation of an agent or a service (#78, ADR-0026). */
export interface AgentRun {
  id: string
  agentId: string
  agentKind: string
  goal: string
  host: string
  externalRef?: string | null
  status: RunStatus
  startedAt: string
  finishedAt?: string | null
  queryCount: number
  decisionCount: number
}

/** A fact a decision relied on, as the graph stated it when the decision was recorded. */
export interface DecisionCitation {
  nodeId: string
  query?: string | null
  confidenceSeen?: number | null
  observedAtSeen?: string | null
}

/** A node that named a decision, and what it says came of it: `deployment.failed`, `pr.merged`, ... */
export interface DecisionOutcome {
  nodeId: string
  outcomeKind: string
  observedAt: string
}

/** One thing an agent did, or deliberately did not do, inside a run. */
export interface AgentDecision {
  id: string
  runId: string
  agentId: string
  kind: string
  action: string
  target: string
  rationale: string
  decidedAt: string
  decisionRef: string
  trailer: string
  cites: DecisionCitation[]
  outcomes: DecisionOutcome[]
}

export interface ActivityItem {
  decision: AgentDecision
  run: Pick<AgentRun, 'id' | 'agentId' | 'host'> & Partial<AgentRun>
  citedCount: number
  outcomes: DecisionOutcome[]
}

/** The decisions touching a node, newest first; `truncatedByPolicy` counts the citations withheld. */
export interface AgentActivity {
  items: ActivityItem[]
  truncated: boolean
  truncatedByPolicy: number
}

export interface RunPage {
  items: AgentRun[]
  nextCursor?: string | null
}

export interface RunDetail extends AgentRun {
  decisions: AgentDecision[]
}

/** Every filter is optional; empty ones are left out rather than sent blank. */
export interface RunQuery {
  agentId?: string
  status?: string
  since?: string
  cursor?: string
  limit?: number
}

/** Whether an outcome went well, badly, or is neither yet: it colours the badge. */
export const outcomeTone = (kind: string): 'good' | 'bad' | 'neutral' => {
  if (['deployment.failed', 'pr.closed', 'incident.opened', 'proposal.rejected'].includes(kind)) {
    return 'bad'
  }
  if (['deployment.succeeded', 'pr.merged', 'proposal.accepted'].includes(kind)) return 'good'
  return 'neutral'
}

/** The agent decision ledger's reads (#78): what agents decided about a node, and their runs. */
export const agentApi = {
  activity: (nodeId: string, depth?: number): Promise<AgentActivity> =>
    client
      .get('/graph/agent-activity', {
        params: depth === undefined ? { nodeId } : { nodeId, depth }
      })
      .then(r => r.data),
  runs: (query: RunQuery = {}): Promise<RunPage> =>
    client
      .get('/agent-runs', {
        params: Object.fromEntries(
          Object.entries(query).filter(([, value]) => value !== undefined && value !== '')
        )
      })
      .then(r => r.data),
  run: (id: string): Promise<RunDetail> =>
    client.get(`/agent-runs/${encodeURIComponent(id)}`).then(r => r.data)
}
