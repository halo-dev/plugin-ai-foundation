<script lang="ts" setup>
import { filePartsFromFiles, type FilePart } from '@halo-dev/ai-foundation-sdk'
import { VButton } from '@halo-dev/components'
import { computed, nextTick, ref, watch } from 'vue'
import RiAttachment2 from '~icons/ri/attachment-2'
import RiCloseLine from '~icons/ri/close-line'
import RiSendPlaneLine from '~icons/ri/send-plane-line'
import RiStopCircleLine from '~icons/ri/stop-circle-line'

const props = defineProps<{
  modelValue: string
  isStreaming: boolean
  disabled: boolean
  files?: FilePart[]
  placeholder?: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'update:files', value: FilePart[]): void
  (e: 'send'): void
  (e: 'stop'): void
}>()

const textareaRef = ref<HTMLTextAreaElement | null>(null)
const fileInputRef = ref<HTMLInputElement | null>(null)
const fileError = ref('')
const isReadingFiles = ref(false)
const selectedFiles = computed(() => props.files || [])
const canSend = computed(() => !!props.modelValue.trim() || selectedFiles.value.length > 0)

function onInput(e: Event) {
  emit('update:modelValue', (e.target as HTMLTextAreaElement).value)
  autoResize()
}

function autoResize() {
  nextTick(() => {
    const el = textareaRef.value
    if (!el) return
    el.style.height = 'auto'
    el.style.height = `${Math.min(el.scrollHeight, 200)}px`
  })
}

watch(
  () => props.modelValue,
  () => {
    autoResize()
  },
)

function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
    e.preventDefault()
    if (!props.isStreaming && canSend.value && !props.disabled) {
      emit('send')
    }
  }
}

function openFilePicker() {
  if (props.disabled || props.isStreaming || isReadingFiles.value) {
    return
  }
  fileInputRef.value?.click()
}

async function handleFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const files = input.files
  if (!files?.length) {
    return
  }
  fileError.value = ''
  isReadingFiles.value = true
  try {
    const parts = await filePartsFromFiles(files)
    emit('update:files', [...selectedFiles.value, ...parts])
  } catch (error) {
    fileError.value = error instanceof Error ? error.message : '文件读取失败'
  } finally {
    isReadingFiles.value = false
    input.value = ''
  }
}

function removeFile(index: number) {
  emit(
    'update:files',
    selectedFiles.value.filter((_, itemIndex) => itemIndex !== index),
  )
}

function focus() {
  textareaRef.value?.focus()
}

defineExpose({ focus })
</script>

<template>
  <div class=":uno: px-4 py-3 border-t border-slate-200 bg-white">
    <div class=":uno: mx-auto max-w-5xl">
      <div
        class=":uno: border border-slate-200 rounded-lg bg-slate-50 flex-1 shadow-inner transition-colors relative focus-within:border-teal-400 focus-within:bg-white focus-within:ring-3 focus-within:ring-teal-500/10"
      >
        <input
          ref="fileInputRef"
          type="file"
          multiple
          class=":uno: hidden"
          :disabled="disabled || isStreaming"
          @change="handleFileChange"
        />
        <div
          v-if="selectedFiles.length"
          class=":uno: px-3 py-2 border-b border-slate-200 flex flex-wrap gap-1.5"
        >
          <span
            v-for="(file, index) in selectedFiles"
            :key="file.fileId || file.id"
            class=":uno: text-xs text-slate-700 rounded-md bg-white inline-flex gap-1.5 max-w-full ring-1 ring-slate-200 items-center !px-2 !py-1"
          >
            <span class=":uno: max-w-48 truncate">{{ file.title || file.fileId || file.id }}</span>
            <button
              type="button"
              class=":uno: text-slate-400 inline-flex hover:text-rose-500"
              @click="removeFile(index)"
            >
              <RiCloseLine class=":uno: size-3" />
            </button>
          </span>
        </div>
        <textarea
          ref="textareaRef"
          :value="modelValue"
          rows="1"
          :placeholder="placeholder || '输入消息... (Cmd/Ctrl + Enter 发送)'"
          class=":uno: text-sm text-slate-900 leading-relaxed outline-none w-full resize-none placeholder:text-slate-400 !py-3 !pl-12 !pr-20 !border-none !bg-transparent"
          :disabled="disabled || isStreaming"
          @input="onInput"
          @keydown="handleKeydown"
        />
        <VButton
          color="neutral"
          class=":uno: h-8 w-8 bottom-2 left-2 absolute !p-0 !rounded-md"
          :loading="isReadingFiles"
          :disabled="disabled || isStreaming"
          @click="openFilePicker"
        >
          <RiAttachment2 class=":uno: size-4" />
        </VButton>
        <div class=":uno: flex gap-3 items-end bottom-2 right-2 absolute">
          <div v-if="modelValue.length" class=":uno: text-[11px] text-slate-400 pointer-events-none">
            {{ modelValue.length }}
          </div>
          <VButton
            v-if="isStreaming"
            color="neutral"
            variant="solid"
            size="sm"
            @click="emit('stop')"
          >
            <template #icon>
              <RiStopCircleLine />
            </template>
            停止
          </VButton>
          <VButton
            v-else
            color="primary"
            :disabled="!canSend || disabled"
            @click="emit('send')"
            size="sm"
          >
            <template #icon>
              <RiSendPlaneLine />
            </template>
            发送
          </VButton>
        </div>
      </div>
      <div v-if="fileError" class=":uno: text-xs text-rose-600 mt-1">{{ fileError }}</div>
    </div>
  </div>
</template>
