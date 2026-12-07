import { apiClient as client } from './api'

/** Where a proposal stands (#74): waiting for a person, decided, or replaced by a later proposal. */
export type ProposalStatus = 'pending' | 'accepted' | 'rejected' | 'superseded'

/** The fact a proposal asserts: a node's type and properties, or a relationship's and its ends. */
export interface ProposalPayload {
  type: string
  props: Record<string, unknown>
  fromId?: string
  toId?: string
  op?: 'create' | 'update'
}

/** A node or relationship an agent, or the link engine, proposed for a person to decide (#74). */
export interface Proposal {
  id: string
  status: ProposalStatus
  kind: 'node' | 'edge'
  payload: ProposalPayload
  targetKey: string
  proposedBy: string
  proposedByKind: string
  confidence: number
  rationale?: string | null
  evidence: string[]
  createdAt: string
  decidedAt?: string | null
  decidedBy?: string | null
  reason?: string | null
  supersedes?: string | null
  provenance: { sourceSystem: string; sourceId: string; inferred: boolean; confidence: number }
  validation?: { warnings: string[] }
  /** On an acceptance: the fact written. */
  created?: { id: string; edge?: { type: string; fromId: string; toId: string } }
}

export interface ProposalPage {
  items: Proposal[]
  nextCursor?: string | null
}

/** Every filter is optional; empty ones are left out rather than sent blank. */
export interface ProposalQuery {
  status?: string
  type?: string
  proposedBy?: string
  cursor?: string
  limit?: number
}

/** The review queue (#74): the proposals, and a person's decision on one. */
export const proposalApi = {
  list: (query: ProposalQuery = {}): Promise<ProposalPage> =>
    client
      .get('/proposals', {
        params: Object.fromEntries(
          Object.entries(query).filter(([, value]) => value !== undefined && value !== '')
        )
      })
      .then(r => r.data),
  accept: (id: string): Promise<Proposal> =>
    client.post(`/proposals/${encodeURIComponent(id)}/accept`).then(r => r.data),
  reject: (id: string, reason: string): Promise<Proposal> =>
    client.post(`/proposals/${encodeURIComponent(id)}/reject`, { reason }).then(r => r.data)
}
