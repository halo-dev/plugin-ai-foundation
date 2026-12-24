<script lang="ts" setup>
import { renderMarkdown } from '@/utils/markdown'
import type {
  WorkbenchFileReference,
  WorkbenchMessage,
  WorkbenchSourceReference,
} from '@/utils/model-test-workbench'
import { copyToClipboard } from '@/utils/model-test-workbench'
import { VTag } from '@halo-dev/components'
import { computed, ref } from 'vue'
import RiCheckLine from '~icons/ri/check-line'
import RiCpuLine from '~icons/ri/cpu-line'
import RiFileCopyLine from '~icons/ri/file-copy-line'
import RiFileLine from '~icons/ri/file-line'
import RiImageLine from '~icons/ri/image-line'
import RiRestartLine from '~icons/ri/restart-line'
import RiUserLine from '~icons/ri/user-line'
import ToolInputStreamDiagnostics from './ToolInputStreamDiagnostics.vue'

const props = defineProps<{
  message: WorkbenchMessage
  index: number
  submittingEventIds?: string[]
}>()

const emit = defineEmits<{
  (e: 'regenerate', messageIndex: number): void
  (e: 'toolApproval', options: { messageId: string; eventId: string; approved: boolean }): void
  (
    e: 'externalToolResult',
    options: {
      messageId: string
      eventId: string
      resultText: string
    },
  ): void
  (
    e: 'externalToolError',
    options: {
      messageId: string
      eventId: string
      errorText: string
    },
  ): void
}>()

const copied = ref(false)
const externalResultInputs = ref<Record<string, string>>({})
const externalErrorInputs = ref<Record<string, string>>({})
const sourceReferences = computed(() => props.message.sourceReferences || [])
const urlSourceReferences = computed(() => sourceReferences.value.filter((source) => source.url))
const documentSourceReferences = computed(() =>
  sourceReferences.value.filter((source) => !source.url),
)
const fileReferences = computed(() => props.message.files || [])

async function handleCopy() {
  const ok = await copyToClipboard(props.message.content)
  if (ok) {
    copied.value = true
    setTimeout(() => (copied.value = false), 2000)
  }
}

function handleRegenerate() {
  emit('regenerate', props.index)
}

function handleToolApproval(eventId: string, approved: boolean) {
  emit('toolApproval', {
    messageId: props.message.id,
    eventId,
    approved,
  })
}

function externalResultInput(eventId: string) {
  if (!(eventId in externalResultInputs.value)) {
    externalResultInputs.value[eventId] = '{"ok":true}'
  }
  return externalResultInputs.value[eventId]
}

function handleExternalResultInput(eventId: string, value: string) {
  externalResultInputs.value[eventId] = value
}

function externalErrorInput(eventId: string) {
  if (!(eventId in externalErrorInputs.value)) {
    externalErrorInputs.value[eventId] = 'External tool failed'
  }
  return externalErrorInputs.value[eventId]
}

function handleExternalErrorInput(eventId: string, value: string) {
  externalErrorInputs.value[eventId] = value
}

function handleExternalToolResult(eventId: string) {
  emit('externalToolResult', {
    messageId: props.message.id,
    eventId,
    resultText: externalResultInput(eventId),
  })
}

function handleExternalToolError(eventId: string) {
  emit('externalToolError', {
    messageId: props.message.id,
    eventId,
    errorText: externalErrorInput(eventId),
  })
}

function isEventSubmitting(eventId: string) {
  return props.submittingEventIds?.includes(`${props.message.id}:${eventId}`) ?? false
}

function sourceSubtitle(source: WorkbenchSourceReference) {
  if (source.type === 'source-url') {
    return source.url || 'URL'
  }
  return [source.filename, source.mediaType].filter(Boolean).join(' · ') || 'Document'
}

function fileTitle(file: WorkbenchFileReference) {
  return file.title || file.fileId || file.id || 'File'
}

function fileSubtitle(file: WorkbenchFileReference) {
  return file.mediaType || (file.url ? 'URL' : 'File')
}

function filePreviewUrl(file: WorkbenchFileReference) {
  if (!file.mediaType?.startsWith('image/')) {
    return undefined
  }
  if (file.url) {
    return file.url
  }
  if (typeof file.data === 'string' && file.data) {
    return `data:${file.mediaType};base64,${file.data}`
  }
  return undefined
}
</script>

<template>
  <div
    class=":uno: group flex gap-3"
    :class="{
      ':uno: flex-row-reverse': message.role === 'user',
    }"
  >
    <div
      class=":uno: border rounded-lg flex flex-none h-8 w-8 shadow-sm items-center justify-center"
      :class="{
        ':uno: border-slate-200 bg-slate-100 text-slate-600': message.role === 'user',
        ':uno: border-primary/20 bg-surface text-primary-strong': message.role === 'assistant',
      }"
    >
      <RiUserLine v-if="message.role === 'user'" class=":uno: size-3.5" />
      <RiCpuLine v-else class=":uno: size-3.5" />
    </div>

    <div
      class=":uno: flex flex-col min-w-0"
      :class="{
        ':uno: max-w-[85%] items-end': message.role === 'user',
        ':uno: max-w-[88%] flex-1': message.role === 'assistant',
      }"
    >
      <div v-if="message.role === 'assistant'" class=":uno: mb-1 flex gap-2 items-center">
        <span class=":uno: text-xs text-slate-600 font-medium">
          {{ message.modelDisplayName || 'Assistant' }}
        </span>
        <VTag v-if="message.state === 'streaming'" size="sm">
          <span class=":uno: inline-flex gap-1.5 items-center">
            <span class=":uno: rounded-full bg-teal-500 h-1.5 w-1.5" />
            生成中
          </span>
        </VTag>
        <VTag v-else-if="message.state === 'stopped'" size="sm" color="neutral"> 已停止 </VTag>
        <VTag v-else-if="message.state === 'error'" size="sm" color="danger">错误</VTag>
      </div>

      <div
        class=":uno: text-sm leading-relaxed shadow-sm relative overflow-hidden"
        :class="{
          ':uno: rounded-lg rounded-tr-sm border border-primary/20 bg-primary-soft px-3.5 py-2 text-slate-800':
            message.role === 'user',
          ':uno: rounded-lg rounded-tl-sm border border-slate-200 bg-white px-4 py-3 text-slate-800':
            message.role === 'assistant' && message.state !== 'error',
          ':uno: rounded-lg rounded-tl-sm border border-rose-200 bg-rose-50 px-4 py-3 text-rose-700':
            message.role === 'assistant' && message.state === 'error',
        }"
      >
        <details
          v-if="message.role === 'assistant' && message.reasoningContent"
          class=":uno: group/reasoning mb-2.5 pb-2 border-b border-slate-100"
          :open="message.reasoningState === 'streaming'"
        >
          <summary
            class=":uno: text-xs text-slate-500 font-medium list-none flex gap-1.5 cursor-pointer select-none items-center [&::-webkit-details-marker]:hidden"
          >
            <span
              class=":uno: h-3 w-3 transition-transform duration-200 group-open/reasoning:rotate-90"
              :class="{
                ':uno: text-teal-600': message.reasoningState === 'streaming',
              }"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M9 5l7 7-7 7" />
              </svg>
            </span>
            <span
              class=":uno: rounded-full h-1.5 w-1.5 transition-colors"
              :class="
                message.reasoningState === 'streaming' ? ':uno: bg-teal-500' : ':uno: bg-slate-300'
              "
            />
            推理过程
          </summary>
          <div
            class=":uno: ai-markdown text-xs text-slate-500 mt-1.5 break-words"
            v-html="renderMarkdown(message.reasoningContent)"
          />
        </details>

        <div v-if="message.role === 'assistant' && message.toolInputStreamDiagnostics?.length">
          <ToolInputStreamDiagnostics :diagnostics="message.toolInputStreamDiagnostics" />
        </div>

        <div
          v-if="message.role === 'assistant' && message.toolEvents?.length"
          class=":uno: mb-2.5 pb-2 border-b border-slate-100 space-y-1.5"
        >
          <div
            v-for="event in message.toolEvents"
            :key="event.id"
            class=":uno: text-xs px-3 py-2 border rounded-md"
            :class="{
              ':uno: border-slate-200 bg-slate-50 text-slate-700':
                event.type === 'tool-call' ||
                event.type === 'tool-result' ||
                event.type === 'tool-approval-request',
              ':uno: border-rose-200 bg-rose-50 text-rose-700': event.type === 'tool-error',
            }"
          >
            <div class=":uno: font-medium flex gap-1.5 items-center">
              <span
                class=":uno: rounded-full h-1.5 w-1.5"
                :class="{
                  ':uno: bg-slate-400':
                    event.type === 'tool-call' ||
                    event.type === 'tool-result' ||
                    event.type === 'tool-approval-request',
                  ':uno: bg-rose-500': event.type === 'tool-error',
                }"
              />
              {{
                event.type === 'tool-call'
                  ? '工具调用'
                  : event.type === 'tool-result'
                    ? '工具结果'
                    : event.type === 'tool-error'
                      ? '工具错误'
                      : event.approvalStatus === 'approved'
                        ? '已批准'
                        : event.approvalStatus === 'denied'
                          ? '已拒绝'
                          : '等待审批'
              }}
              <span v-if="event.toolName" class=":uno: opacity-70">
                {{ event.toolName }}
              </span>
            </div>
            <div v-if="event.summary" class=":uno: mt-1 opacity-80 break-all">
              {{ event.summary }}
            </div>
            <div
              v-if="
                event.type === 'tool-approval-request' &&
                event.approvalStatus === 'pending' &&
                event.continuationSupported !== false
              "
              class=":uno: mt-2 flex gap-1.5 items-center"
            >
              <button
                type="button"
                class=":uno: text-[11px] text-success-foreground font-medium rounded-md bg-emerald-600 shadow-sm !px-2 !py-1 hover:bg-emerald-700"
                @click="handleToolApproval(event.id, true)"
              >
                批准执行
              </button>
              <button
                type="button"
                class=":uno: text-[11px] text-rose-600 font-medium border border-rose-200 rounded-md bg-white shadow-sm !px-2 !py-1 hover:bg-rose-50"
                @click="handleToolApproval(event.id, false)"
              >
                拒绝
              </button>
            </div>
            <div
              v-if="
                event.type === 'tool-call' &&
                event.externalStatus === 'pending' &&
                event.continuationSupported !== false
              "
              class=":uno: mt-2 space-y-2"
            >
              <textarea
                :value="externalResultInput(event.id)"
                :disabled="isEventSubmitting(event.id)"
                rows="2"
                class=":uno: text-[11px] text-slate-700 font-mono outline-none border border-slate-200 rounded-md bg-white w-full resize-y !px-2 !py-1.5 focus:border-teal-400 disabled:opacity-60 focus:ring-2 focus:ring-teal-500/10"
                @input="
                  handleExternalResultInput(event.id, ($event.target as HTMLTextAreaElement).value)
                "
              />
              <div class=":uno: flex flex-wrap gap-1.5 items-center">
                <button
                  type="button"
                  :disabled="isEventSubmitting(event.id)"
                  class=":uno: text-[11px] text-success-foreground font-medium rounded-md bg-emerald-600 shadow-sm !px-2 !py-1 hover:bg-emerald-700 disabled:opacity-50 disabled:cursor-not-allowed"
                  @click="handleExternalToolResult(event.id)"
                >
                  提交结果并继续
                </button>
                <input
                  :value="externalErrorInput(event.id)"
                  :disabled="isEventSubmitting(event.id)"
                  class=":uno: text-[11px] text-rose-700 outline-none flex-none h-7 w-44 !px-2 !py-1 !border !border-rose-200 !rounded-md !border-solid !bg-white disabled:opacity-60 sm:w-56 focus:!border-rose-300 focus:!ring-2 focus:!ring-rose-500/10"
                  @input="
                    handleExternalErrorInput(event.id, ($event.target as HTMLInputElement).value)
                  "
                />
                <button
                  type="button"
                  :disabled="isEventSubmitting(event.id)"
                  class=":uno: text-[11px] text-rose-600 font-medium border border-rose-200 rounded-md bg-white shadow-sm !px-2 !py-1 hover:bg-rose-50 disabled:opacity-50 disabled:cursor-not-allowed"
                  @click="handleExternalToolError(event.id)"
                >
                  提交错误
                </button>
              </div>
            </div>
          </div>
        </div>

        <div
          v-if="message.role === 'assistant' && message.warnings?.length"
          class=":uno: mb-2.5 px-3 py-2 border border-slate-200 rounded-md bg-slate-50"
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
            <li v-for="warning in message.warnings" :key="`${warning.code}-${warning.message}`">
              <span class=":uno: text-slate-500">{{ warning.code }}</span>
              <span v-if="warning.message">: {{ warning.message }}</span>
            </li>
          </ul>
        </div>

        <div v-if="message.role === 'user' && message.content" class=":uno: whitespace-pre-wrap">
          {{ message.content }}
        </div>
        <div
          v-else-if="message.role === 'assistant'"
          class=":uno: ai-markdown break-words"
          :class="{ ':uno: text-slate-400': !message.content && message.state === 'streaming' }"
          v-html="
            renderMarkdown(message.content || (message.state === 'streaming' ? '思考中...' : ''))
          "
        />

        <div
          v-if="fileReferences.length"
          class=":uno: gap-2 grid"
          :class="message.content ? ':uno: mt-3' : ''"
        >
          <div
            v-for="file in fileReferences"
            :key="file.fileId || file.id || fileTitle(file)"
            class=":uno: text-left border border-slate-200 rounded-md bg-white overflow-hidden"
          >
            <img
              v-if="filePreviewUrl(file)"
              :src="filePreviewUrl(file)"
              :alt="fileTitle(file)"
              class=":uno: bg-slate-950/5 max-h-64 w-full object-contain"
            />
            <div class=":uno: px-3 py-2 flex gap-2 items-center">
              <span
                class=":uno: text-slate-600 rounded-md flex flex-none size-7 items-center justify-center"
              >
                <RiImageLine v-if="file.mediaType?.startsWith('image/')" class=":uno: size-3.5" />
                <RiFileLine v-else class=":uno: size-3.5" />
              </span>
              <div class=":uno: min-w-0">
                <div class=":uno: text-xs font-medium truncate">{{ fileTitle(file) }}</div>
                <div class=":uno: text-[11px] text-slate-500 truncate">
                  {{ fileSubtitle(file) }}
                </div>
              </div>
            </div>
          </div>
        </div>

        <div
          v-if="message.role === 'assistant' && sourceReferences.length"
          class=":uno: mt-3 pt-2 border-t border-slate-100"
        >
          <div class=":uno: text-[11px] text-slate-500 font-medium mb-1.5">Sources</div>
          <div class=":uno: flex flex-wrap gap-1.5">
            <a
              v-for="source in urlSourceReferences"
              :key="`${source.type}-${source.id || source.url}`"
              :href="source.url"
              target="_blank"
              rel="noreferrer"
              class=":uno: text-xs text-slate-700 px-2 py-1 border border-slate-200 rounded-md bg-slate-50 no-underline max-w-full hover:text-teal-700 hover:border-teal-200 hover:bg-teal-50"
            >
              <span class=":uno: font-medium block truncate">
                {{ source.title || source.id || source.url }}
              </span>
              <span class=":uno: text-[11px] text-slate-500 block truncate">
                {{ sourceSubtitle(source) }}
              </span>
            </a>
            <div
              v-for="source in documentSourceReferences"
              :key="`${source.type}-${source.id || source.title}`"
              class=":uno: text-xs text-slate-700 px-2 py-1 border border-slate-200 rounded-md bg-slate-50 max-w-full"
            >
              <span class=":uno: font-medium block truncate">
                {{ source.title || source.id || 'Source' }}
              </span>
              <span class=":uno: text-[11px] text-slate-500 block truncate">
                {{ sourceSubtitle(source) }}
              </span>
            </div>
          </div>
        </div>

        <span
          v-if="message.role === 'assistant' && message.state === 'streaming'"
          class=":uno: ml-0.5 align-middle bg-teal-500 h-4 w-0.5 inline-block"
        />
      </div>

      <div
        v-if="message.role === 'assistant' && message.state !== 'streaming'"
        class=":uno: mt-1 opacity-0 flex gap-0.5 transition-opacity duration-150 items-center focus-within:opacity-100 group-hover:opacity-100"
      >
        <button
          type="button"
          class=":uno: text-xs text-slate-500 rounded-md inline-flex gap-1 items-center hover:text-slate-800 !px-2 !py-1 hover:bg-white"
          @click="handleCopy"
        >
          <RiCheckLine v-if="copied" class=":uno: text-green-600 h-3 w-3" />
          <RiFileCopyLine v-else class=":uno: h-3 w-3" />
          {{ copied ? '已复制' : '复制' }}
        </button>
        <button
          v-if="index > 0"
          type="button"
          class=":uno: text-xs text-slate-500 rounded-md inline-flex gap-1 items-center hover:text-slate-800 !px-2 !py-1 hover:bg-white"
          @click="handleRegenerate"
        >
          <RiRestartLine class=":uno: h-3 w-3" />
          重新生成
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
@layer halo-plugins.ai-foundation {
.ai-markdown :deep(*) {
  max-width: 100%;
}

.ai-markdown :deep(p) {
  margin: 0.375rem 0;
}

.ai-markdown :deep(p:first-child) {
  margin-top: 0;
}

.ai-markdown :deep(p:last-child) {
  margin-bottom: 0;
}

.ai-markdown :deep(ul),
.ai-markdown :deep(ol) {
  margin: 0.5rem 0;
  padding-left: 1.25rem;
}

.ai-markdown :deep(li) {
  margin: 0.125rem 0;
}

.ai-markdown :deep(li > p) {
  margin: 0;
}

.ai-markdown :deep(pre) {
  margin: 0.5rem 0;
  overflow-x: auto;
  border-radius: 0.5rem;
  background: var(--ui-color-code-background);
  padding: 0.875rem;
  color: var(--ui-color-code-foreground);
}

.ai-markdown :deep(pre code) {
  background: transparent;
  padding: 0;
  font-size: 0.8125rem;
  color: var(--ui-color-code-foreground);
}

.ai-markdown :deep(code) {
  border-radius: 0.25rem;
  background: var(--ui-color-surface-muted);
  padding: 0.125rem 0.375rem;
  font-size: 0.875em;
  color: var(--ui-color-foreground-secondary);
}

.ai-markdown :deep(blockquote) {
  margin: 0.5rem 0;
  border-left: 2px solid var(--ui-color-border-strong);
  padding-left: 0.875rem;
  color: var(--ui-color-foreground-secondary);
}

.ai-markdown :deep(a) {
  color: var(--ui-color-link);
  text-decoration: underline;
  text-underline-offset: 2px;
}

.ai-markdown :deep(a:hover) {
  color: var(--ui-color-link-hover);
}

.ai-markdown :deep(table) {
  margin: 0.5rem 0;
  border-collapse: collapse;
  width: 100%;
  font-size: 0.8125rem;
}

.ai-markdown :deep(th),
.ai-markdown :deep(td) {
  border: 1px solid var(--ui-color-border);
  padding: 0.5rem 0.75rem;
  text-align: left;
}

.ai-markdown :deep(th) {
  background: var(--ui-color-surface-subtle);
  font-weight: 600;
}

.ai-markdown :deep(hr) {
  margin: 0.75rem 0;
  border: none;
  border-top: 1px solid var(--ui-color-border);
}

.ai-markdown :deep(h1),
.ai-markdown :deep(h2),
.ai-markdown :deep(h3),
.ai-markdown :deep(h4) {
  margin: 0.75rem 0 0.375rem;
  font-weight: 600;
  color: var(--ui-color-foreground);
}

.ai-markdown :deep(h1) {
  font-size: 1.125rem;
}

.ai-markdown :deep(h2) {
  font-size: 1rem;
}

.ai-markdown :deep(h3) {
  font-size: 0.9375rem;
}

.ai-markdown :deep(h4) {
  font-size: 0.875rem;
}
}
</style>
