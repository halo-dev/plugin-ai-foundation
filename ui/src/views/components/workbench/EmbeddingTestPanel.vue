<script lang="ts" setup>
import type { TestEmbeddingResponse } from '@/api/generated'
import { VTag } from '@halo-dev/components'

defineProps<{
  inputs: string
  dimensions?: number
  maxBatchSize?: number
  maxParallelCalls?: number
  maxRetries?: number
  headersText?: string
  headersError?: string
  result?: TestEmbeddingResponse
  error?: string
  isLoading: boolean
  disabled: boolean
}>()
</script>

<template>
  <div
    class=":uno: px-4 py-5 bg-surface-subtle flex-1 min-h-0 overflow-y-auto"
  >
    <div
      class=":uno: mx-auto max-w-5xl space-y-3"
      :class="{ ':uno: flex min-h-full flex-col justify-center': !result }"
    >
      <div
        v-if="error"
        class=":uno: text-sm text-rose-700 border border-rose-200 rounded-lg bg-rose-50 shadow-sm !px-4 !py-3"
      >
        <div class=":uno: font-medium flex gap-2 items-center">
          <svg
            class=":uno: size-4"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
          >
            <circle cx="12" cy="12" r="10" />
            <line x1="12" y1="8" x2="12" y2="12" />
            <line x1="12" y1="16" x2="12.01" y2="16" />
          </svg>
          {{ error }}
        </div>
      </div>

      <div
        v-if="!result && !error"
        class=":uno: text-center border border-slate-200 rounded-lg border-dashed bg-white shadow-sm !px-6 !py-12"
      >
        <div
          class=":uno: mx-auto mb-3 border border-slate-200 rounded-lg bg-slate-50 flex size-12 items-center justify-center"
        >
          <svg
            class=":uno: text-slate-500 size-5"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.5"
          >
            <path
              d="M9 3v2m6-2v2M9 19v2m6-2v2M5 9H3m2 6H3m18-6h-2m2 6h-2M7 19h10a2 2 0 002-2V7a2 2 0 00-2-2H7a2 2 0 00-2 2v10a2 2 0 002 2zM9 9h6v6H9V9z"
            />
          </svg>
        </div>
        <div class=":uno: text-sm text-slate-900 font-semibold">暂无嵌入测试结果</div>
        <div class=":uno: text-xs text-slate-500 mt-1">输入多行文本后点击发送</div>
      </div>

      <div v-if="result" class=":uno: border border-slate-200 rounded-lg bg-white shadow-sm !p-4">
        <div class=":uno: flex flex-wrap gap-2 items-center">
          <span class=":uno: text-sm text-slate-950 font-semibold">结果</span>
          <VTag size="sm">{{ result.embeddingsCount }} 个向量</VTag>
          <VTag v-if="result.usage?.tokens !== undefined" size="sm">
            {{ result.usage.tokens }} tokens
          </VTag>
          <VTag v-if="result.response?.model" size="sm">
            {{ result.response.model }}
          </VTag>
        </div>

        <div
          v-if="result.firstPairSimilarity !== undefined"
          class=":uno: text-sm mt-3 border border-slate-100 rounded-lg bg-slate-50 !px-4 !py-3"
        >
          <div class=":uno: flex items-center justify-between">
            <span class=":uno: text-slate-600">前两个输入的 cosine similarity</span>
            <span class=":uno: text-base text-slate-700 font-bold">
              {{ result.firstPairSimilarity.toFixed(4) }}
            </span>
          </div>
          <div class=":uno: mt-2 rounded-full bg-slate-200 h-1.5 w-full overflow-hidden">
            <div
              class=":uno: rounded-full bg-teal-600 h-full transition-all"
              :style="{ width: `${Math.max(0, Math.min(result.firstPairSimilarity * 100, 100))}%` }"
            />
          </div>
        </div>

        <div class=":uno: mt-3 space-y-2">
          <div
            v-for="item in result.embeddings"
            :key="item.index"
            class=":uno: border border-slate-100 rounded-lg bg-slate-50/70 transition-colors !px-3 !py-2.5 hover:bg-slate-50"
          >
            <div class=":uno: flex items-center justify-between">
              <span class=":uno: text-xs text-slate-500 font-medium"
                >#{{ (item.index ?? 0) + 1 }}</span
              >
              <span
                class=":uno: text-xs text-slate-600 border border-slate-200 rounded-md bg-white !px-1.5 !py-0.5"
                >{{ item.dimensions }} 维</span
              >
            </div>
            <div
              class=":uno: text-xs text-code-foreground font-mono mt-1.5 border border-border rounded-md bg-code break-all !px-3 !py-2"
            >
              [{{ (item.preview || []).map((value) => Number(value).toFixed(4)).join(', ') }}]
            </div>
          </div>
        </div>

        <div
          v-if="result.warnings?.length"
          class=":uno: mt-3 border border-slate-200 rounded-lg bg-slate-50 !px-3 !py-2"
        >
          <div class=":uno: text-xs text-slate-700 font-medium flex gap-1.5 items-center">
            <svg
              class=":uno: size-3.5"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
            >
              <path
                d="M12 9v2m0 4h.01m-6.938 4h13.856c1.54 0 2.502-1.667 1.732-3L13.732 4c-.77-1.333-2.694-1.333-3.464 0L3.34 16c-.77 1.333.192 3 1.732 3z"
              />
            </svg>
            Warnings
          </div>
          <ul class=":uno: text-xs text-slate-600 mt-1 space-y-0.5">
            <li v-for="warning in result.warnings" :key="`${warning.code}-${warning.message}`">
              <span class=":uno: text-slate-500">{{ warning.code }}</span>
              <span v-if="warning.message">: {{ warning.message }}</span>
            </li>
          </ul>
        </div>

        <details class=":uno: text-xs text-slate-600 mt-3">
          <summary class=":uno: font-medium cursor-pointer select-none">诊断信息</summary>
          <pre
            class=":uno: text-xs text-code-foreground mt-2 rounded-md bg-code overflow-auto !p-3"
            >{{
              JSON.stringify(
                {
                  response: result.response,
                  providerMetadata: result.providerMetadata,
                  usage: result.usage,
                },
                null,
                2,
              )
            }}</pre
          >
        </details>
      </div>
    </div>
  </div>
</template>
