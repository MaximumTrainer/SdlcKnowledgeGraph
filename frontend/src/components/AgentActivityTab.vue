<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { agentApi, outcomeTone, type AgentActivity } from '@/services/agentApi'
import { formatInstant } from '@/lib/time'

/**
 * What agents decided about a node (#78): each decision, newest first - which agent, what it did,
 * when and why - with a badge for each outcome, coloured by whether it went well. A citation the
 * policy withholds from the reader is counted rather than shown.
 */
const props = defineProps<{ nodeId: string }>()

const activity = ref<AgentActivity | null>(null)
const failed = ref(false)

const load = async () => {
  failed.value = false
  try {
    activity.value = await agentApi.activity(props.nodeId)
  } catch {
    activity.value = null
    failed.value = true
  }
}

onMounted(load)
watch(() => props.nodeId, load)
</script>

<template>
  <section
    class="agent-activity"
    data-test="agent-activity"
    aria-labelledby="agent-activity-heading"
  >
    <h2 id="agent-activity-heading">Agent activity</h2>
    <p v-if="failed" class="muted">The agent activity could not be loaded.</p>
    <template v-else-if="activity">
      <p v-if="activity.items.length === 0" class="muted">
        No agent has recorded a decision about this node.
      </p>
      <ol v-else>
        <li
          v-for="item in activity.items"
          :key="item.decision.id"
          data-test="agent-decision"
          class="decision"
        >
          <p class="what">
            <strong>{{ item.run.agentId }}</strong>
            <span class="kind">{{ item.decision.kind }}</span>
            <code>{{ item.decision.action }}</code>
            <time :datetime="item.decision.decidedAt">{{
              formatInstant(item.decision.decidedAt)
            }}</time>
          </p>
          <p class="why">{{ item.decision.rationale }}</p>
          <p class="facts">
            <span>{{ item.citedCount }} cited</span>
            <span v-if="item.run.host"> · on {{ item.run.host }}</span>
            <span
              v-for="outcome in item.outcomes"
              :key="`${outcome.nodeId}-${outcome.outcomeKind}`"
              data-test="outcome-badge"
              :class="['badge', outcomeTone(outcome.outcomeKind)]"
              :title="outcome.nodeId"
              >{{ outcome.outcomeKind }}</span
            >
          </p>
        </li>
      </ol>
      <p v-if="activity.truncatedByPolicy > 0" class="muted" data-test="agent-activity-withheld">
        {{ activity.truncatedByPolicy }}
        {{ activity.truncatedByPolicy === 1 ? 'citation' : 'citations' }} withheld by policy.
      </p>
    </template>
  </section>
</template>

<style scoped>
.agent-activity ol {
  list-style: none;
  padding: 0;
}
.decision {
  border-bottom: 1px solid #edf2f7;
  padding: 0.5rem 0;
}
.what {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  align-items: baseline;
}
.kind {
  color: #4a5568;
  font-size: 0.8rem;
  text-transform: uppercase;
}
.why {
  margin: 0.25rem 0;
}
.facts {
  color: #718096;
  font-size: 0.85rem;
}
.badge {
  margin-left: 0.5rem;
  border-radius: 0.25rem;
  padding: 0.05rem 0.4rem;
  font-size: 0.75rem;
  font-weight: 600;
  background: #edf2f7;
  color: #2d3748;
}
.badge.good {
  background: #c6f6d5;
  color: #22543d;
}
.badge.bad {
  background: #fed7d7;
  color: #822727;
}
.muted {
  color: #718096;
}
</style>
