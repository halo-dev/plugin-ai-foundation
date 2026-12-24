<script lang="ts" setup>
import { EXAMPLE_PROMPTS, type ExamplePrompt } from '@/utils/model-test-workbench'
import RiCodeBoxLine from '~icons/ri/code-box-line'
import RiLightbulbLine from '~icons/ri/lightbulb-line'
import RiPulseLine from '~icons/ri/pulse-line'
import RiQuillPenLine from '~icons/ri/quill-pen-line'
import RiTableLine from '~icons/ri/table-line'
import RiToolsLine from '~icons/ri/tools-line'
import RiTranslate2 from '~icons/ri/translate-2'
import RiWindowLine from '~icons/ri/window-line'

const emit = defineEmits<{
  (e: 'select', prompt: ExamplePrompt): void
}>()

const iconMap: Record<string, typeof RiQuillPenLine> = {
  'ri-quill-pen-line': RiQuillPenLine,
  'ri-code-box-line': RiCodeBoxLine,
  'ri-lightbulb-line': RiLightbulbLine,
  'ri-table-line': RiTableLine,
  'ri-translate-2': RiTranslate2,
  'ri-tools-line': RiToolsLine,
  'ri-window-line': RiWindowLine,
  'ri-pulse-line': RiPulseLine,
}
</script>

<template>
  <div class=":uno: px-4 py-8 flex flex-col min-h-full items-center justify-center">
    <div class=":uno: mx-auto text-center max-w-2xl w-full">
      <div
        class=":uno: text-slate-600 mx-auto mb-4 border border-slate-200 rounded-lg bg-slate-50 flex size-12 items-center justify-center"
      >
        <svg
          class=":uno: size-5"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="1.5"
        >
          <path
            d="M8 12h.01M12 12h.01M16 12h.01M21 12c0 4.418-4.03 8-9 8a9.863 9.863 0 01-4.255-.949L3 20l1.395-3.72C3.512 15.042 3 13.574 3 12c0-4.418 4.03-8 9-8s9 3.582 9 8z"
          />
        </svg>
      </div>
      <h3 class=":uno: text-lg text-slate-950 tracking-tight font-semibold">开始一次模型实验</h3>
      <p class=":uno: text-sm text-slate-500 mt-1">
        选择一个模板快速填入输入框，或直接写下你的测试请求
      </p>
    </div>

    <div class=":uno: example-prompts-grid mx-auto mt-6 gap-2.5 grid max-w-3xl w-full">
      <button
        v-for="prompt in EXAMPLE_PROMPTS"
        :key="prompt.id"
        type="button"
        class=":uno: group text-left border border-slate-200 rounded-lg bg-white flex gap-3 min-h-25 shadow-sm transition-all items-start !p-3 hover:border-primary/30 hover:shadow-md hover:-translate-y-0.5"
        @click="emit('select', prompt)"
      >
        <span
          class=":uno: text-slate-500 mt-0.5 rounded-md bg-slate-100 flex flex-none h-8 w-8 items-center justify-center"
        >
          <component :is="iconMap[prompt.icon]" class=":uno: size-4" />
        </span>
        <div class=":uno: flex-1 min-w-0">
          <div
            class=":uno: text-sm text-slate-800 leading-snug font-semibold group-hover:text-slate-950"
          >
            {{ prompt.title }}
          </div>
          <div class=":uno: text-xs text-slate-500 leading-relaxed mt-1 line-clamp-3">
            {{ prompt.content.slice(0, 50) }}...
          </div>
        </div>
      </button>
    </div>
  </div>
</template>

<style scoped>
@layer halo-plugins.ai-foundation {
.example-prompts-grid {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 12rem), 1fr));
}
}
</style>
