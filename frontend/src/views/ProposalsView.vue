<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { proposalApi, type Proposal } from '@/services/proposalApi'
import { EDGE_TYPES, NODE_TYPES } from '@/generated/ontology'
import { useCanWrite } from '@/auth/canWrite'
import { refusalReason } from '@/auth/scopes'
import { formatInstant } from '@/lib/time'
import { nodeRoute } from '@/lib/nodeRoute'
import ConfidenceBar from '@/components/ConfidenceBar.vue'

/**
 * The review queue (#74, ADR-0025): every fact an agent proposed, and the link engine's candidates
 * (#28) among them as CANDIDATE_LINK proposals, waiting for a person.
 *
 * Each proposal says what it asserts, who proposed it, how sure they were, why and on what evidence,
 * so a curator can accept it - the fact is written as their own word - or reject it with a reason,
 * which the proposer is told if it proposes the same again. Deciding changes the graph, so it is
 * offered only to a user holding graph:write; anyone may read the queue.
 */
const PAGE_SIZE = 50
const CANDIDATE_LINK = 'CANDIDATE_LINK'
const TYPES = [CANDIDATE_LINK, ...EDGE_TYPES, ...NODE_TYPES]

const route = useRoute()
const router = useRouter()
const canWrite = useCanWrite()

const queryType = () => (typeof route.query.type === 'string' ? route.query.type : '')

const type = ref(queryType())
const items = ref<Proposal[]>([])
const nextCursor = ref<string | null>(null)
const loaded = ref(false)
const loading = ref(false)
const error = ref('')
const deciding = ref<string | null>(null)
const rejecting = ref<string | null>(null)
const reason = ref('')

type Refusal = { response?: { status?: number; data?: { error?: string; detail?: string } } }

/** Each load is numbered, and only the latest may write, so a slow answer to an old filter is dropped. */
let latestLoad = 0

const describe = (caught: unknown, fallback: string) => {
  const response = (caught as Refusal).response
  return (
    refusalReason(response?.data) ?? response?.data?.detail ?? response?.data?.error ?? fallback
  )
}

/** The first page, or with [cursor] the page after it, appended. */
const load = async (cursor?: string) => {
  const thisLoad = ++latestLoad
  loading.value = true
  try {
    const page = await proposalApi.list({
      status: 'pending',
      type: type.value || undefined,
      cursor,
      limit: PAGE_SIZE
    })
    if (thisLoad !== latestLoad) return
    items.value = cursor ? [...items.value, ...page.items] : page.items
    nextCursor.value = page.nextCursor ?? null
  } catch (caught) {
    if (thisLoad !== latestLoad) return
    error.value = describe(caught, 'The proposals could not be loaded.')
  } finally {
    if (thisLoad === latestLoad) {
      loading.value = false
      loaded.value = true
    }
  }
}

// The type is part of the address, so a link can lead to the link engine's candidates.
watch(type, value => {
  error.value = ''
  void router.replace({ query: { ...route.query, type: value || undefined } })
  void load()
})

const accept = async (proposal: Proposal) => {
  error.value = ''
  deciding.value = proposal.id
  try {
    await proposalApi.accept(proposal.id)
    await load()
  } catch (caught) {
    error.value = describe(caught, 'The proposal could not be accepted.')
  } finally {
    deciding.value = null
  }
}

const startRejecting = (proposal: Proposal) => {
  rejecting.value = proposal.id
  reason.value = ''
}

const reject = async (proposal: Proposal) => {
  error.value = ''
  deciding.value = proposal.id
  try {
    await proposalApi.reject(proposal.id, reason.value.trim())
    rejecting.value = null
    await load()
  } catch (caught) {
    error.value = describe(caught, 'The proposal could not be rejected.')
  } finally {
    deciding.value = null
  }
}

/** A node id's type and key, for a link to its page. */
const end = (id: string) => {
  const at = id.indexOf(':')
  return { type: id.slice(0, at), key: id.slice(at + 1) }
}

const isLink = (evidence: string) => /^https?:\/\//.test(evidence)

onMounted(() => void load())
</script>

<template>
  <section class="proposals">
    <header>
      <h1>Proposals</h1>
    </header>
    <p class="intro">
      Facts agents and the link engine propose, oldest first, each waiting for a person to accept it
      - the fact is then written as your word - or to reject it with a reason.
    </p>

    <form class="filters" aria-label="Filter proposals" @submit.prevent>
      <div class="filter">
        <label for="filter-type">Type</label>
        <select id="filter-type" v-model="type">
          <option value="">Any type</option>
          <option v-for="name in TYPES" :key="name" :value="name">{{ name }}</option>
        </select>
      </div>
    </form>

    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-if="loading && !loaded" aria-busy="true">Loading…</p>
    <p v-else-if="loaded && items.length === 0" data-test="no-proposals">
      Nothing is waiting for review.
    </p>

    <ul v-if="items.length" class="list" :aria-busy="loading ? 'true' : 'false'">
      <li v-for="proposal in items" :key="proposal.id" data-test="proposal">
        <div class="row">
          <span class="type" data-test="proposal-type">{{ proposal.payload.type }}</span>
          <div class="ends">
            <template v-if="proposal.payload.fromId && proposal.payload.toId">
              <router-link
                :to="nodeRoute(end(proposal.payload.fromId).type, end(proposal.payload.fromId).key)"
              >
                {{ proposal.payload.fromId }}
              </router-link>
              <span class="arrow" aria-hidden="true">→</span>
              <router-link
                :to="nodeRoute(end(proposal.payload.toId).type, end(proposal.payload.toId).key)"
              >
                {{ proposal.payload.toId }}
              </router-link>
            </template>
            <span v-else>{{ proposal.targetKey }}</span>
          </div>
          <ConfidenceBar :value="proposal.confidence" />
          <span class="proposer" data-test="proposer">
            {{ proposal.proposedBy }} ({{ proposal.proposedByKind }})
          </span>
          <div v-if="canWrite && proposal.status === 'pending'" class="actions">
            <button
              type="button"
              data-test="accept"
              class="accept"
              :disabled="deciding === proposal.id"
              @click="accept(proposal)"
            >
              Accept
            </button>
            <button
              type="button"
              data-test="reject"
              class="reject"
              :disabled="deciding === proposal.id"
              @click="startRejecting(proposal)"
            >
              Reject
            </button>
          </div>
        </div>
        <p v-if="proposal.rationale" class="rationale" data-test="rationale">
          {{ proposal.rationale }}
        </p>
        <ul v-if="proposal.evidence.length" class="evidence" data-test="evidence">
          <li v-for="item in proposal.evidence" :key="item">
            <a v-if="isLink(item)" :href="item" target="_blank" rel="noopener noreferrer">{{
              item
            }}</a>
            <span v-else>{{ item }}</span>
          </li>
        </ul>
        <p v-if="proposal.validation?.warnings?.length" class="warnings">
          {{ proposal.validation.warnings.join('; ') }}
        </p>
        <p class="made">
          Proposed
          <time :datetime="proposal.createdAt">{{ formatInstant(proposal.createdAt) }}</time>
          <span v-if="proposal.payload.op === 'update'">
            as a change to a fact the graph holds</span
          >
        </p>
        <form
          v-if="rejecting === proposal.id"
          class="rejection"
          aria-label="Reject the proposal"
          @submit.prevent="reject(proposal)"
        >
          <label :for="`reason-${proposal.id}`">Why is it wrong?</label>
          <textarea
            :id="`reason-${proposal.id}`"
            v-model="reason"
            data-test="reject-reason"
            rows="2"
            maxlength="1000"
          ></textarea>
          <div class="actions">
            <button
              type="submit"
              data-test="confirm-reject"
              class="reject"
              :disabled="!reason.trim() || deciding === proposal.id"
            >
              Reject
            </button>
            <button type="button" @click="rejecting = null">Cancel</button>
          </div>
        </form>
      </li>
    </ul>

    <button
      v-if="nextCursor"
      type="button"
      data-test="load-more"
      :disabled="loading"
      @click="load(nextCursor)"
    >
      Load more
    </button>
  </section>
</template>

<style scoped>
.proposals {
  background: #fff;
  border-radius: 6px;
  padding: 1.5rem;
}
header {
  margin-bottom: 0.5rem;
}
h1 {
  font-size: 1.25rem;
}
.intro {
  color: #4a5568;
  margin-bottom: 1rem;
}
.filters {
  display: flex;
  gap: 1rem;
  margin-bottom: 1rem;
  font-size: 0.85rem;
}
.filter {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}
.filters label {
  color: #718096;
}
.filters select {
  padding: 0.3rem;
  border: 1px solid #cbd5e0;
  border-radius: 4px;
}
.list {
  list-style: none;
  padding: 0;
  margin: 0;
}
.list > li {
  border-bottom: 1px solid #edf2f7;
  padding: 0.6rem 0;
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
}
.row {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto auto auto;
  gap: 0.75rem;
  align-items: center;
  font-size: 0.9rem;
}
.type {
  font-size: 0.75rem;
  background: #ebf8ff;
  color: #2b6cb0;
  border-radius: 999px;
  padding: 0.1rem 0.5rem;
}
.ends {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.4rem;
  min-width: 0;
  word-break: break-all;
}
.arrow {
  color: #a0aec0;
}
.proposer {
  font-size: 0.8rem;
  color: #4a5568;
}
.rationale {
  font-size: 0.85rem;
}
.evidence {
  font-size: 0.8rem;
  background: #f7fafc;
  border-radius: 4px;
  padding: 0.4rem 0.75rem 0.4rem 1.5rem;
  margin: 0;
  word-break: break-all;
}
.warnings {
  font-size: 0.8rem;
  color: #c05621;
}
.made {
  font-size: 0.75rem;
  color: #718096;
}
.rejection {
  display: flex;
  flex-direction: column;
  gap: 0.3rem;
  font-size: 0.85rem;
}
.rejection textarea {
  border: 1px solid #cbd5e0;
  border-radius: 4px;
  padding: 0.3rem;
}
.actions {
  display: flex;
  gap: 0.4rem;
}
button {
  padding: 0.3rem 0.7rem;
  border: 1px solid #cbd5e0;
  border-radius: 4px;
  background: #fff;
  cursor: pointer;
  font-size: 0.85rem;
}
button:disabled {
  opacity: 0.5;
  cursor: default;
}
button.accept {
  border-color: #38a169;
  color: #276749;
}
button.reject {
  border-color: #e53e3e;
  color: #9b2c2c;
}
.error {
  color: #c53030;
  margin-bottom: 0.75rem;
}
</style>
