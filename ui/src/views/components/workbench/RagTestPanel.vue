<script lang="ts" setup>
import type { ModelOption, TestRagSource } from '@/api/generated'
import type { WorkbenchMessage } from '@/utils/model-test-workbench'
import ChatMessageItem from '@/views/components/workbench/ChatMessageItem.vue'
import { VButton, VTag } from '@halo-dev/components'
import RiAddLine from '~icons/ri/add-line'
import RiDeleteBinLine from '~icons/ri/delete-bin-line'
import RiSendPlaneLine from '~icons/ri/send-plane-line'

defineProps<{
  query: string
  sources: TestRagSource[]
  rerankModelName?: string
  rerankModels: ModelOption[]
  topN?: number
  messages: WorkbenchMessage[]
  error?: string
  isLoading: boolean
  disabled: boolean
}>()

defineEmits<{
  (e: 'update:query', value: string): void
  (e: 'update:sources', value: TestRagSource[]): void
  (e: 'update:rerankModelName', value: string | undefined): void
  (e: 'update:topN', value: number | undefined): void
  (e: 'run'): void
  (e: 'clear'): void
}>()

function patchSource(sources: TestRagSource[], index: number, patch: Partial<TestRagSource>) {
  return sources.map((source, i) => (i === index ? { ...source, ...patch } : source))
}

function removeSource(sources: TestRagSource[], index: number) {
  return sources.filter((_, i) => i !== index)
}

function addSource(sources: TestRagSource[]) {
  const index = sources.length + 1
  return [
    ...sources,
    {
      id: `source-${index}`,
      title: `Source ${index}`,
      content: '',
      visible: true,
      usedForContext: true,
    },
  ]
}
</script>

<template>
  <div class=":uno: px-4 py-5 bg-surface-subtle flex-1 min-h-0 overflow-y-auto">
    <div class=":uno: mx-auto max-w-5xl space-y-4">
      <div class=":uno: gap-3 grid lg:grid-cols-[minmax(0,1fr)_18rem]">
        <div class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4">
          <label class=":uno: text-xs text-slate-600 font-medium">Query</label>
          <textarea
            :value="query"
            rows="4"
            placeholder="输入本次 RAG 测试的问题..."
            class=":uno: text-sm text-slate-900 leading-relaxed mt-2 outline-none w-full resize-none placeholder:text-slate-400 !px-3 !py-2 !border !border-slate-200 !rounded-md !border-solid !bg-white focus:!border-teal-400 focus:!ring-3 focus:!ring-teal-500/10"
            :disabled="disabled || isLoading"
            @input="$emit('update:query', ($event.target as HTMLTextAreaElement).value)"
          />
        </div>

        <div class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm space-y-3 !p-4">
          <label class=":uno: text-xs text-slate-600 font-medium">Rerank</label>
          <select
            :value="rerankModelName || ''"
            class=":uno: text-sm text-slate-800 outline-none h-9 w-full !pl-2 !pr-10 !border !border-slate-200 !rounded-md !border-solid !bg-white focus:!border-teal-400 focus:!ring-3 focus:!ring-teal-500/10"
            :disabled="disabled || isLoading"
            @change="
              $emit(
                'update:rerankModelName',
                ($event.target as HTMLSelectElement).value || undefined,
              )
            "
          >
            <option value="">不使用 Rerank</option>
            <option v-for="model in rerankModels" :key="model.name" :value="model.name">
              {{ model.displayName || model.modelId || model.name }}
            </option>
          </select>
          <label class=":uno: text-xs text-slate-600 font-medium">Top Count</label>
          <input
            :value="topN ?? ''"
            type="number"
            min="1"
            class=":uno: text-sm outline-none h-9 w-full !px-2 !border !border-slate-200 !rounded-md !border-solid !bg-white focus:!border-teal-400 focus:!ring-3 focus:!ring-teal-500/10"
            :disabled="disabled || isLoading"
            @input="
              $emit(
                'update:topN',
                ($event.target as HTMLInputElement).value
                  ? Number(($event.target as HTMLInputElement).value)
                  : undefined,
              )
            "
          />
        </div>
      </div>

      <div class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4">
        <div class=":uno: mb-3 flex gap-3 items-center justify-between">
          <div>
            <div class=":uno: text-sm text-slate-950 font-semibold">Manual Sources</div>
            <div class=":uno: text-xs text-slate-500">{{ sources.length }} 个候选来源</div>
          </div>
          <VButton size="sm" :disabled="disabled || isLoading" @click="$emit('update:sources', addSource(sources))">
            <template #icon><RiAddLine /></template>
            添加
          </VButton>
        </div>

        <div class=":uno: space-y-3">
          <div
            v-for="(source, index) in sources"
            :key="`${source.id || 'source'}-${index}`"
            class=":uno: border border-slate-100 rounded-lg bg-slate-50/70 !p-3"
          >
            <div class=":uno: gap-2 grid md:grid-cols-[9rem_minmax(0,1fr)_minmax(0,1fr)_auto]">
              <input
                :value="source.id"
                placeholder="id"
                class=":uno: text-xs outline-none h-8 !px-2 !border !border-slate-200 !rounded-md !border-solid !bg-white"
                :disabled="disabled || isLoading"
                @input="
                  $emit(
                    'update:sources',
                    patchSource(sources, index, {
                      id: ($event.target as HTMLInputElement).value,
                    }),
                  )
                "
              />
              <input
                :value="source.title"
                placeholder="标题"
                class=":uno: text-xs outline-none h-8 !px-2 !border !border-slate-200 !rounded-md !border-solid !bg-white"
                :disabled="disabled || isLoading"
                @input="
                  $emit(
                    'update:sources',
                    patchSource(sources, index, {
                      title: ($event.target as HTMLInputElement).value,
                    }),
                  )
                "
              />
              <input
                :value="source.url"
                placeholder="URL"
                class=":uno: text-xs outline-none h-8 !px-2 !border !border-slate-200 !rounded-md !border-solid !bg-white"
                :disabled="disabled || isLoading"
                @input="
                  $emit(
                    'update:sources',
                    patchSource(sources, index, {
                      url: ($event.target as HTMLInputElement).value,
                    }),
                  )
                "
              />
              <button
                type="button"
                class=":uno: text-rose-500 border border-rose-200 rounded-md bg-white inline-flex size-8 items-center justify-center hover:bg-rose-50 disabled:opacity-40"
                :disabled="disabled || isLoading || sources.length <= 1"
                @click="$emit('update:sources', removeSource(sources, index))"
              >
                <RiDeleteBinLine class=":uno: size-3.5" />
              </button>
            </div>
            <textarea
              :value="source.content"
              rows="4"
              placeholder="来源内容..."
              class=":uno: text-sm text-slate-800 leading-relaxed mt-2 outline-none w-full resize-y !px-3 !py-2 !border !border-slate-200 !rounded-md !border-solid !bg-white"
              :disabled="disabled || isLoading"
              @input="
                $emit(
                  'update:sources',
                  patchSource(sources, index, {
                    content: ($event.target as HTMLTextAreaElement).value,
                  }),
                )
              "
            />
          </div>
        </div>
      </div>

      <div class=":uno: flex gap-2 items-center justify-end">
        <VButton :disabled="isLoading" @click="$emit('clear')">清空结果</VButton>
        <VButton
          color="primary"
          :loading="isLoading"
          :disabled="disabled || !query.trim() || !sources.some((source) => source.content?.trim())"
          @click="$emit('run')"
        >
          <template #icon><RiSendPlaneLine /></template>
          运行 RAG
        </VButton>
      </div>

      <div
        v-if="error"
        class=":uno: text-sm text-rose-700 border border-rose-200 rounded-lg bg-rose-50 shadow-sm !px-4 !py-3"
      >
        {{ error }}
      </div>

      <div v-if="messages.length" class=":uno: space-y-5">
        <ChatMessageItem
          v-for="(message, index) in messages"
          :key="message.id"
          :message="message"
          :index="index"
        />

        <div
          v-for="message in messages.filter((item) => item.role === 'assistant' && item.ragDiagnostics)"
          :key="`${message.id}-rag-diagnostics`"
          class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4"
        >
          <div class=":uno: mb-3 flex flex-wrap gap-2 items-center">
            <span class=":uno: text-sm text-slate-950 font-semibold">RAG Diagnostics</span>
            <VTag size="sm">{{ message.ragDiagnostics?.sourceCount || 0 }} sources</VTag>
            <VTag v-if="message.ragDiagnostics?.events?.length" size="sm">
              {{ message.ragDiagnostics.events.length }} events
            </VTag>
          </div>

          <div class=":uno: gap-3 grid lg:grid-cols-2">
            <div
              v-for="(source, index) in message.ragDiagnostics?.sources || []"
              :key="`${source.id || index}-${index}`"
              class=":uno: border border-slate-100 rounded-lg bg-slate-50/70 !px-3 !py-2.5"
            >
              <div class=":uno: flex gap-3 items-center justify-between">
                <span class=":uno: text-xs text-slate-700 font-medium truncate">
                  {{ source.title || source.id || `Source ${index + 1}` }}
                </span>
                <span v-if="source.score !== undefined" class=":uno: text-xs text-slate-700">
                  {{ Number(source.score).toFixed(4) }}
                </span>
              </div>
              <a
                v-if="source.url"
                :href="source.url"
                target="_blank"
                rel="noreferrer"
                class=":uno: text-xs text-slate-500 mt-1 block truncate hover:text-teal-700"
              >
                {{ source.url }}
              </a>
              <div
                v-if="source.metadata"
                class=":uno: text-[11px] text-slate-500 font-mono mt-2 rounded-md bg-white whitespace-pre-wrap break-all !px-2 !py-1.5"
              >
                {{ JSON.stringify(source.metadata, null, 2) }}
              </div>
            </div>
          </div>

          <div v-if="message.ragDiagnostics?.events?.length" class=":uno: mt-3 space-y-1.5">
            <div
              v-for="(event, index) in message.ragDiagnostics.events"
              :key="`${event.type}-${index}`"
              class=":uno: text-xs text-slate-600 px-3 py-2 border border-slate-100 rounded-md bg-slate-50 flex flex-wrap gap-2 items-center"
            >
              <span class=":uno: text-slate-900 font-medium">{{ event.type }}</span>
              <span v-if="event.sourceCount !== undefined">{{ event.sourceCount }} sources</span>
              <span v-if="event.contextCharacters !== undefined">
                {{ event.contextCharacters }} chars
              </span>
              <span v-if="event.errorMessage" class=":uno: text-rose-600">
                {{ event.errorMessage }}
              </span>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
