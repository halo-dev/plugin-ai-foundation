<script lang="ts" setup>
import type { TestRerankResponse } from '@/api/generated'
import { VButton, VTag } from '@halo-dev/components'
import RiSendPlaneLine from '~icons/ri/send-plane-line'
import RiStackLine from '~icons/ri/stack-line'

defineProps<{
  query: string
  documents: string
  topN?: number
  result?: TestRerankResponse
  error?: string
  isLoading: boolean
  disabled: boolean
}>()

defineEmits<{
  (e: 'update:query', value: string): void
  (e: 'update:documents', value: string): void
  (e: 'update:topN', value: number | undefined): void
  (e: 'run'): void
}>()

</script>

<template>
  <div
    class=":uno: px-4 py-5 bg-surface-subtle flex-1 min-h-0 overflow-y-auto"
  >
    <div class=":uno: mx-auto max-w-5xl space-y-3">
      <div class=":uno: gap-3 grid lg:grid-cols-[minmax(0,0.9fr)_minmax(0,1.1fr)]">
        <div class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4">
          <label class=":uno: text-xs text-slate-600 font-medium">Query</label>
          <textarea
            :value="query"
            rows="5"
            placeholder="输入用于排序候选文档的问题..."
            class=":uno: text-sm text-slate-900 leading-relaxed mt-2 outline-none w-full resize-none placeholder:text-slate-400 !px-3 !py-2 !border !border-slate-200 !rounded-md !border-solid !bg-white focus:!border-teal-400 focus:!ring-3 focus:!ring-teal-500/10"
            :disabled="disabled || isLoading"
            @input="$emit('update:query', ($event.target as HTMLTextAreaElement).value)"
          />
        </div>

        <div class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4">
          <label class=":uno: text-xs text-slate-600 font-medium">Documents</label>
          <textarea
            :value="documents"
            rows="5"
            placeholder="每行一个候选文档..."
            class=":uno: text-sm text-slate-900 leading-relaxed mt-2 outline-none w-full resize-none placeholder:text-slate-400 !px-3 !py-2 !border !border-slate-200 !rounded-md !border-solid !bg-white focus:!border-teal-400 focus:!ring-3 focus:!ring-teal-500/10"
            :disabled="disabled || isLoading"
            @input="$emit('update:documents', ($event.target as HTMLTextAreaElement).value)"
          />
        </div>
      </div>

      <div class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4">
        <label class=":uno: text-xs text-slate-600 font-medium">返回结果数（Top N）</label>
        <input
          type="number"
          min="1"
          step="1"
          :value="topN"
          placeholder="返回全部结果"
          class=":uno: text-sm text-slate-700 mt-2 outline-none w-full !px-3 !py-2 !border !border-slate-200 !rounded-md !border-solid !bg-white focus:!border-teal-400 focus:!ring-3 focus:!ring-teal-500/10"
          :disabled="disabled || isLoading"
          @input="$emit('update:topN', ($event.target as HTMLInputElement).value === '' ? undefined : Number(($event.target as HTMLInputElement).value))"
        />
      </div>

      <div class=":uno: flex justify-end">
        <VButton
          color="primary"
          :loading="isLoading"
          :disabled="disabled || !query.trim() || !documents.trim()"
          @click="$emit('run')"
        >
          <template #icon><RiSendPlaneLine /></template>
          Rerank
        </VButton>
      </div>

      <div
        v-if="error"
        class=":uno: text-sm text-rose-700 border border-rose-200 rounded-lg bg-rose-50 shadow-sm !px-4 !py-3"
      >
        {{ error }}
      </div>

      <div
        v-if="!result && !error"
        class=":uno: text-center border border-slate-200 rounded-lg border-dashed bg-white shadow-sm !px-6 !py-12"
      >
        <div
          class=":uno: mx-auto mb-3 border border-slate-200 rounded-lg bg-slate-50 flex size-12 items-center justify-center"
        >
          <RiStackLine class=":uno: text-slate-500 size-5" />
        </div>
        <div class=":uno: text-sm text-slate-900 font-semibold">暂无 Rerank 测试结果</div>
        <div class=":uno: text-xs text-slate-500 mt-1">填写 Query 和 Documents 后点击 Rerank</div>
      </div>

      <div v-if="result" class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4">
        <div class=":uno: flex flex-wrap gap-2 items-center">
          <span class=":uno: text-sm text-slate-950 font-semibold">排序结果</span>
          <VTag size="sm">{{ result.resultsCount }} 个结果</VTag>
          <VTag v-if="result.usage?.totalTokens !== undefined" size="sm">
            {{ result.usage.totalTokens }} tokens
          </VTag>
          <VTag v-if="result.response?.model" size="sm">{{ result.response.model }}</VTag>
        </div>

        <div class=":uno: mt-3 space-y-2">
          <div
            v-for="item in result.results || []"
            :key="`${item.index}-${item.documentId || ''}`"
            class=":uno: border border-slate-100 rounded-lg bg-slate-50/70 !px-3 !py-2.5"
          >
            <div class=":uno: flex gap-3 items-center justify-between">
              <span class=":uno: text-xs text-slate-500">#{{ (item.index ?? 0) + 1 }}</span>
              <span class=":uno: text-xs text-slate-700">
                {{ item.score !== undefined ? Number(item.score).toFixed(4) : 'no score' }}
              </span>
            </div>
            <div class=":uno: text-sm text-slate-800 leading-relaxed mt-1.5 whitespace-pre-wrap">
              {{ item.text }}
            </div>
          </div>
        </div>

        <div
          v-if="result.warnings?.length"
          class=":uno: mt-3 border border-slate-200 rounded-lg bg-slate-50 !px-3 !py-2"
        >
          <div class=":uno: text-xs text-slate-700 font-medium">Warnings</div>
          <ul class=":uno: text-xs text-slate-600 mt-1 space-y-0.5">
            <li v-for="warning in result.warnings" :key="`${warning.code}-${warning.message}`">
              <span class=":uno: text-slate-500">{{ warning.code }}</span>
              <span v-if="warning.message">: {{ warning.message }}</span>
            </li>
          </ul>
        </div>
      </div>
    </div>
  </div>
</template>
