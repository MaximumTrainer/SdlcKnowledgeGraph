<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import {
  RUN_STATUSES,
  agentApi,
  outcomeTone,
  type AgentRun,
  type RunDetail,
  type RunPage
} from '@/services/agentApi'
import { formatInstant } from '@/lib/time'

/**
 * The agents overview (#78, ADR-0026): every run an agent or a service recorded, newest first, with
 * its status and how many queries and decisions it made, narrowed by agent or status. A run opens to
 * its decisions - what, on which node, why, the trailer that links an outcome back - and what came of
 * each.
 */
const PAGE_SIZE = 50

const filters = reactive({ agentId: '', status: '' })
const result = ref<RunPage | null>(null)
const loading = ref(true)
const error = ref('')
const opened = ref<RunDetail | null>(null)
const openError = ref('')

const load = async () => {
  loading.value = true
  error.value = ''
  try {
    result.value = await agentApi.runs({
      agentId: filters.agentId.trim() || undefined,
      status: filters.status || undefined,
      limit: PAGE_SIZE
    })
  } catch {
    result.value = null
    error.value = 'The agent runs could not be loaded.'
  } finally {
    loading.value = false
  }
}

const open = async (run: AgentRun) => {
  openError.value = ''
  try {
    opened.value = await agentApi.run(run.id)
  } catch {
    opened.value = null
    openError.value = 'The run could not be loaded.'
  }
}

onMounted(load)
</script>

<template>
  <section class="agents">
    <header>
      <h1>Agents</h1>
    </header>
    <p class="intro">
      Every run an agent or a service recorded, newest first. Open a run for its decisions and what
      came of each.
    </p>

    <form class="filters" aria-label="Filter agent runs" @submit.prevent="load">
      <div class="filter">
        <label for="filter-agent">Agent</label>
        <input id="filter-agent" v-model="filters.agentId" data-test="filter-agent" type="text" />
      </div>
      <div class="filter">
        <label for="filter-status">Status</label>
        <select id="filter-status" v-model="filters.status" data-test="filter-status">
          <option value="">Any status</option>
          <option v-for="status in RUN_STATUSES" :key="status" :value="status">{{ status }}</option>
        </select>
      </div>
      <button type="submit" data-test="filter-apply">Apply</button>
    </form>

    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-else-if="loading && !result" aria-busy="true">Loading…</p>
    <p v-else-if="result && result.items.length === 0">No agent has recorded a run yet.</p>
    <table v-else-if="result" :aria-busy="loading ? 'true' : 'false'">
      <thead>
        <tr>
          <th scope="col">Agent</th>
          <th scope="col">Goal</th>
          <th scope="col">Status</th>
          <th scope="col">Started</th>
          <th scope="col">Queries</th>
          <th scope="col">Decisions</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="run in result.items" :key="run.id" data-test="agent-run">
          <td>
            <button
              type="button"
              class="open"
              :aria-label="`Open the ${run.agentId} run started ${formatInstant(run.startedAt)}`"
              @click="open(run)"
            >
              {{ run.agentId }}
            </button>
          </td>
          <td>{{ run.goal }}</td>
          <td>{{ run.status }}</td>
          <td>
            <time :datetime="run.startedAt">{{ formatInstant(run.startedAt) }}</time>
          </td>
          <td data-test="run-queries">{{ run.queryCount }}</td>
          <td data-test="run-decisions">{{ run.decisionCount }}</td>
        </tr>
      </tbody>
    </table>

    <p v-if="openError" role="alert" class="error">{{ openError }}</p>
    <section v-if="opened" class="run" aria-labelledby="run-heading" data-test="run-detail">
      <h2 id="run-heading">{{ opened.agentId }}: {{ opened.goal }}</h2>
      <p class="muted">
        {{ opened.status }} on {{ opened.host }}, started {{ formatInstant(opened.startedAt) }}
      </p>
      <p v-if="opened.decisions.length === 0" class="muted">No decision was recorded in it.</p>
      <ol>
        <li
          v-for="decision in opened.decisions"
          :key="decision.id"
          data-test="run-decision"
          class="decision"
        >
          <p>
            <span class="kind">{{ decision.kind }}</span>
            <code>{{ decision.action }}</code> on <code>{{ decision.target }}</code>
          </p>
          <p>{{ decision.rationale }}</p>
          <p class="muted">
            {{ decision.cites.length }} cited · <code>{{ decision.trailer }}</code>
            <span
              v-for="outcome in decision.outcomes"
              :key="`${outcome.nodeId}-${outcome.outcomeKind}`"
              data-test="outcome-badge"
              :class="['badge', outcomeTone(outcome.outcomeKind)]"
              :title="outcome.nodeId"
              >{{ outcome.outcomeKind }}</span
            >
          </p>
        </li>
      </ol>
    </section>
  </section>
</template>

<style scoped>
.agents {
  background: #fff;
  border-radius: 6px;
  padding: 1.5rem;
}
h1 {
  font-size: 1.25rem;
}
.intro,
.muted {
  color: #4a5568;
}
.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 0.75rem 1rem;
  margin: 1rem 0;
  font-size: 0.85rem;
}
.filter {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}
.filters input,
.filters select {
  padding: 0.3rem;
  border: 1px solid #cbd5e0;
  border-radius: 4px;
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
th {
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
.run {
  margin-top: 1.5rem;
}
.run ol {
  list-style: none;
  padding: 0;
}
.decision {
  border-bottom: 1px solid #edf2f7;
  padding: 0.5rem 0;
}
.kind {
  color: #4a5568;
  font-size: 0.8rem;
  text-transform: uppercase;
  margin-right: 0.5rem;
}
.badge {
  margin-left: 0.5rem;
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
