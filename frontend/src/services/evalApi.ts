import { apiClient as client } from './api'

/** A query type's, or the whole run's, macro-averaged scores (#32, ADR-0027). Edge metrics are absent where unscored. */
export interface EvalAggregate {
  precision: number
  recall: number
  f1: number
  weightedRecall: number
  edgePrecision?: number
  edgeRecall?: number
  edgeF1?: number
  latencyP95Ms: number
  questions: number
}

/** A relationship as it is stored: its type and its two ends, each a node id. */
export interface EvalEdge {
  type: string
  from: string
  to: string
}

/** Why a question, a query type or the run failed. */
export interface EvalFailure {
  reason: string
  question?: string
  type?: string
  detail?: string
}

/** How one golden question scored, and what its answer missed or added. */
export interface EvalQuestion {
  id: string
  query: string
  tags: string[]
  passed: boolean
  precision: number
  recall: number
  f1: number
  weightedRecall: number
  edgeF1?: number
  latencyMs: number
  missing: string[]
  unexpected: string[]
  missingEdges: EvalEdge[]
  unexpectedEdges: EvalEdge[]
  forbiddenHits: string[]
  error?: string
  failures: EvalFailure[]
}

/** The latest published report, as the harness wrote it. */
export interface EvalReport {
  id: string
  runAt: string
  gitSha: string
  ontologyVersion: string
  policyRevision: string
  passed: boolean
  overall: EvalAggregate
  byType: Record<string, EvalAggregate>
  questions: EvalQuestion[]
  failures: EvalFailure[]
}

/** One published run, without its questions: enough for a trend. */
export interface EvalRunSummary {
  id: string
  runAt: string
  gitSha: string
  ontologyVersion: string
  policyRevision: string
  passed: boolean
  overall: Record<string, number>
  byType: Record<string, Record<string, number>>
}

/** The answer-quality harness's published runs (#32): the latest report and the history. */
export const evalApi = {
  latest: (): Promise<EvalReport> => client.get('/eval/latest').then(r => r.data),
  runs: (limit = 20): Promise<{ items: EvalRunSummary[] }> =>
    client.get('/eval/runs', { params: { limit } }).then(r => r.data)
}
