import { cypher } from '../support/neo4j'
import { expect, test } from './fixtures'

/**
 * Answer quality (#32), against the real stack.
 *
 * The harness publishes a run in-process from the evalTest suite, which the stack does not run, so
 * the spec writes one EvalRun the way the harness's store does: a meta node holding the report it
 * wrote. It is stamped now, so it is the latest run, and removed afterwards, so the spec runs again.
 * What is asserted is that the eval view shows the run's overall F1 and its query types, and that the
 * failed question opens to the nodes its answer missed and added.
 */
const aggregate = (f1: number) => ({
  precision: f1,
  recall: f1,
  f1,
  weightedRecall: f1,
  latencyP95Ms: 40,
  questions: 1
})

const report = {
  runAt: '2026-12-01T10:00:00Z',
  gitSha: 'e2e1234',
  ontologyVersion: '1.15.0',
  policyRevision: 'sdlc-authz-1.4.0',
  passed: false,
  overall: { ...aggregate(0.83), questions: 2 },
  byType: { blastRadius: aggregate(1), whoOwns: aggregate(0.67) },
  questions: [
    {
      id: 'q-e2e-blast-radius',
      query: 'blastRadius',
      tags: [],
      subject: { kind: 'agent', roles: [] },
      passed: true,
      ...aggregate(1),
      latencyMs: 30,
      missing: [],
      unexpected: [],
      missingEdges: [],
      unexpectedEdges: [],
      forbiddenHits: [],
      failures: []
    },
    {
      id: 'q-e2e-who-owns',
      query: 'whoOwns',
      tags: [],
      subject: { kind: 'agent', roles: [] },
      passed: false,
      ...aggregate(0.67),
      latencyMs: 40,
      missing: ['Team:payments-team'],
      unexpected: ['Team:web-team'],
      missingEdges: [],
      unexpectedEdges: [],
      forbiddenHits: [],
      failures: [{ reason: 'below threshold', question: 'q-e2e-who-owns', detail: 'recall 0.67' }]
    }
  ],
  failures: [{ reason: 'below threshold', question: 'q-e2e-who-owns' }]
}

test('the eval view shows the latest run and what a failed question missed', async ({ page }) => {
  const key = `e2e-eval-${Date.now()}-${Math.floor(Math.random() * 100000)}`
  await cypher(
    `CREATE (r:EvalRun { key: $key, id: 'EvalRun:' + $key })
     SET r.runAt = datetime(), r.gitSha = $gitSha, r.ontologyVersion = '1.15.0',
         r.policyRevision = 'sdlc-authz-1.4.0', r.passed = false,
         r.overall = $overall, r.byType = $byType, r.report = $report,
         r.prov_sourceSystem = 'sdlc-knowledge-graph', r.prov_ingestedAt = datetime(),
         r.prov_validFrom = datetime(), r.prov_confidence = 1.0, r.prov_inferred = false`,
    {
      key,
      gitSha: report.gitSha,
      overall: JSON.stringify({ f1: 0.83 }),
      byType: JSON.stringify({ blastRadius: { f1: 1 }, whoOwns: { f1: 0.67 } }),
      report: JSON.stringify(report)
    }
  )
  try {
    await page.goto('/admin/eval')
    await expect(page.getByTestId('eval-overall-f1')).toHaveText('0.83')
    await expect(page.getByTestId('eval-run')).toContainText('e2e1234')
    const types = page.getByTestId('eval-type')
    await expect(types).toHaveCount(2)
    await expect(types.filter({ hasText: 'whoOwns' }).getByTestId('eval-type-f1')).toHaveText(
      '0.67'
    )

    await page.getByRole('button', { name: 'q-e2e-who-owns' }).click()
    const detail = page.getByTestId('eval-question-detail')
    await expect(detail).toContainText('missing')
    await expect(detail.getByTestId('eval-missing')).toContainText('Team:payments-team')
    await expect(detail).toContainText('unexpected')
    await expect(detail.getByTestId('eval-unexpected')).toContainText('Team:web-team')
  } finally {
    await cypher('MATCH (r:EvalRun { key: $key }) DETACH DELETE r', { key })
  }
})
