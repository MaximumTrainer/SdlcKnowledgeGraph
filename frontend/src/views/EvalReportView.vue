<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import axios from 'axios'
import { evalApi, type EvalReport, type EvalRunSummary } from '@/services/evalApi'
import { formatInstant } from '@/lib/time'

/**
 * Answer quality (#32, ADR-0027): how well the graph answered the golden questions on the latest
 * published run - its F1 overall and per query type, with each type's trend over the recent runs -
 * and every question's scores. A question opens to the nodes its answer missed and the ones it
 * should not have returned.
 */
const HISTORY = 20
const SPARK_WIDTH = 80
const SPARK_HEIGHT = 20

const report = ref<EvalReport | null>(null)
const history = ref<EvalRunSummary[]>([])
const loading = ref(true)
const error = ref('')
const none = ref(false)
const opened = ref<Set<string>>(new Set())

const score = (value: number | undefined): string =>
  value === undefined || value === null ? 'n/a' : value.toFixed(2)

const types = computed(() => (report.value ? Object.keys(report.value.byType).sort() : []))

/** A query type's F1 on each recent run, oldest first, drawn as a polyline. */
const sparkline = (type: string): string => {
  const values = [...history.value]
    .reverse()
    .map(run => run.byType[type]?.f1)
    .filter((value): value is number => typeof value === 'number')
  if (values.length < 2) return ''
  const step = SPARK_WIDTH / (values.length - 1)
  return values
    .map(
      (value, index) =>
        `${(index * step).toFixed(1)},${(SPARK_HEIGHT - value * SPARK_HEIGHT).toFixed(1)}`
    )
    .join(' ')
}

const toggle = (id: string) => {
  const next = new Set(opened.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  opened.value = next
}

onMounted(async () => {
  try {
    const [latest, runs] = await Promise.all([
      evalApi.latest(),
      evalApi.runs(HISTORY).catch(() => ({ items: [] }))
    ])
    report.value = latest
    history.value = runs.items
  } catch (cause) {
    if (axios.isAxiosError(cause) && cause.response?.status === 404) none.value = true
    else error.value = 'The answer-quality report could not be loaded.'
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <section class="eval">
    <header>
      <h1>Answer quality</h1>
    </header>
    <p class="intro">
      How well the graph answers the golden questions agents ask it, scored on the latest published
      run of the evaluation harness.
    </p>

    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-else-if="loading" aria-busy="true">Loading…</p>
    <p v-else-if="none" data-test="eval-none">No evaluation run has been published yet.</p>
    <template v-else-if="report">
      <p class="muted" data-test="eval-run">
        Run at <time :datetime="report.runAt">{{ formatInstant(report.runAt) }}</time> on
        <code>{{ report.gitSha }}</code
        >, ontology {{ report.ontologyVersion }}, policy {{ report.policyRevision }}:
        <span :class="['badge', report.passed ? 'good' : 'bad']" data-test="eval-verdict">{{
          report.passed ? 'passed' : 'failed'
        }}</span>
      </p>

      <div class="headline">
        <span class="label">Overall F1</span>
        <span class="value" data-test="eval-overall-f1">{{ score(report.overall.f1) }}</span>
        <span class="muted">
          precision {{ score(report.overall.precision) }}, recall
          {{ score(report.overall.recall) }}, weighted recall
          {{ score(report.overall.weightedRecall) }} over {{ report.overall.questions }} questions
        </span>
      </div>

      <h2>By query type</h2>
      <table data-test="eval-types">
        <thead>
          <tr>
            <th scope="col">Query</th>
            <th scope="col">Questions</th>
            <th scope="col">Precision</th>
            <th scope="col">Recall</th>
            <th scope="col">F1</th>
            <th scope="col">Edge F1</th>
            <th scope="col">p95 ms</th>
            <th scope="col">F1 trend</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="type in types" :key="type" data-test="eval-type">
            <th scope="row">{{ type }}</th>
            <td>{{ report.byType[type].questions }}</td>
            <td>{{ score(report.byType[type].precision) }}</td>
            <td>{{ score(report.byType[type].recall) }}</td>
            <td data-test="eval-type-f1">{{ score(report.byType[type].f1) }}</td>
            <td>{{ score(report.byType[type].edgeF1) }}</td>
            <td>{{ report.byType[type].latencyP95Ms }}</td>
            <td>
              <svg
                v-if="sparkline(type)"
                :width="SPARK_WIDTH"
                :height="SPARK_HEIGHT"
                role="img"
                :aria-label="`${type} F1 over the last ${history.length} runs`"
                data-test="eval-sparkline"
              >
                <polyline
                  :points="sparkline(type)"
                  fill="none"
                  stroke="#2b6cb0"
                  stroke-width="1.5"
                />
              </svg>
              <span v-else class="muted">-</span>
            </td>
          </tr>
        </tbody>
      </table>

      <h2>Questions</h2>
      <table data-test="eval-questions">
        <thead>
          <tr>
            <th scope="col">Question</th>
            <th scope="col">Query</th>
            <th scope="col">Precision</th>
            <th scope="col">Recall</th>
            <th scope="col">F1</th>
            <th scope="col">ms</th>
            <th scope="col">Result</th>
          </tr>
        </thead>
        <tbody>
          <template v-for="question in report.questions" :key="question.id">
            <tr data-test="eval-question">
              <td>
                <button
                  type="button"
                  class="open"
                  :aria-expanded="opened.has(question.id) ? 'true' : 'false'"
                  @click="toggle(question.id)"
                >
                  {{ question.id }}
                </button>
              </td>
              <td>{{ question.query }}</td>
              <td>{{ score(question.precision) }}</td>
              <td>{{ score(question.recall) }}</td>
              <td>{{ score(question.f1) }}</td>
              <td>{{ question.latencyMs }}</td>
              <td>
                <span :class="['badge', question.passed ? 'good' : 'bad']">{{
                  question.passed ? 'passed' : 'failed'
                }}</span>
              </td>
            </tr>
            <tr v-if="opened.has(question.id)" data-test="eval-question-detail" class="detail">
              <td colspan="7">
                <p v-if="question.error" class="error">{{ question.error }}</p>
                <dl>
                  <dt>missing</dt>
                  <dd data-test="eval-missing">
                    <code v-for="id in question.missing" :key="id">{{ id }}</code>
                    <span v-if="question.missing.length === 0" class="muted">none</span>
                  </dd>
                  <dt>unexpected</dt>
                  <dd data-test="eval-unexpected">
                    <code v-for="id in question.unexpected" :key="id">{{ id }}</code>
                    <span v-if="question.unexpected.length === 0" class="muted">none</span>
                  </dd>
                  <template v-if="question.forbiddenHits.length > 0">
                    <dt>forbidden</dt>
                    <dd>
                      <code v-for="id in question.forbiddenHits" :key="id">{{ id }}</code>
                    </dd>
                  </template>
                  <template v-if="question.missingEdges.length > 0">
                    <dt>missing edges</dt>
                    <dd>
                      <code
                        v-for="edge in question.missingEdges"
                        :key="`${edge.type}-${edge.from}-${edge.to}`"
                        >{{ edge.type }}({{ edge.from }} → {{ edge.to }})</code
                      >
                    </dd>
                  </template>
                  <template v-if="question.unexpectedEdges.length > 0">
                    <dt>unexpected edges</dt>
                    <dd>
                      <code
                        v-for="edge in question.unexpectedEdges"
                        :key="`${edge.type}-${edge.from}-${edge.to}`"
                        >{{ edge.type }}({{ edge.from }} → {{ edge.to }})</code
                      >
                    </dd>
                  </template>
                </dl>
                <ul v-if="question.failures.length > 0" class="failures">
                  <li v-for="(failure, index) in question.failures" :key="index">
                    {{ failure.reason
                    }}<template v-if="failure.detail">: {{ failure.detail }}</template>
                  </li>
                </ul>
              </td>
            </tr>
          </template>
        </tbody>
      </table>
    </template>
  </section>
</template>

<style scoped>
.eval {
  background: #fff;
  border-radius: 6px;
  padding: 1.5rem;
}
h1 {
  font-size: 1.25rem;
}
h2 {
  font-size: 1rem;
  margin-top: 1.5rem;
}
.intro,
.muted {
  color: #4a5568;
}
.headline {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 0.75rem;
  margin: 1rem 0;
}
.headline .label {
  color: #718096;
  font-size: 0.75rem;
  text-transform: uppercase;
}
.headline .value {
  font-size: 2rem;
  font-weight: 600;
}
table {
  width: 100%;
  border-collapse: collapse;
}
th,
td {
  text-align: left;
  padding: 0.5rem;
  border-bottom: 1px solid #edf2f7;
  font-size: 0.9rem;
}
thead th {
  color: #718096;
  font-size: 0.75rem;
  text-transform: uppercase;
}
.open {
  background: none;
  border: none;
  padding: 0;
  color: #2b6cb0;
  font: inherit;
  cursor: pointer;
  text-decoration: underline;
}
.detail dl {
  display: grid;
  grid-template-columns: max-content 1fr;
  gap: 0.25rem 1rem;
  margin: 0;
}
.detail dt {
  color: #718096;
  font-size: 0.8rem;
}
.detail dd {
  margin: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
}
.failures {
  margin: 0.5rem 0 0;
  color: #822727;
}
.badge {
  border-radius: 0.25rem;
  padding: 0.05rem 0.4rem;
  font-size: 0.75rem;
  font-weight: 600;
  background: #edf2f7;
}
.badge.good {
  background: #c6f6d5;
  color: #22543d;
}
.badge.bad {
  background: #fed7d7;
  color: #822727;
}
.error {
  color: #c53030;
}
</style>
