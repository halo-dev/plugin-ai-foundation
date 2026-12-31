<script setup lang="ts">
import type { ModelCatalogStatus } from '@/api/generated'
import { IconRefreshLine, VButton, VStatusDot } from '@halo-dev/components'
import { computed } from 'vue'

const props = defineProps<{
  status?: ModelCatalogStatus
  refreshing: boolean
  disabled?: boolean
  compact?: boolean
}>()
defineEmits<{ refresh: [] }>()

const isSyncing = computed(() => props.refreshing || props.status?.refreshing === true)

const dotColor = computed<'neutral' | 'success' | 'warning'>(() => {
  if (!props.status?.available) return 'neutral'
  return props.status.stale || props.status.error ? 'warning' : 'success'
})

const syncedAt = computed(() => {
  if (!props.status?.fetchedAt) return ''
  return new Date(props.status.fetchedAt).toLocaleString('zh-CN', {
    year: 'numeric',
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  })
})

const statusText = computed(() => {
  if (isSyncing.value) return '正在同步能力目录…'
  if (!props.status?.available) return '暂无目录缓存，使用供应商信息和默认规则'
  if (props.status.stale) {
    return syncedAt.value ? `目录使用旧缓存 · 更新于 ${syncedAt.value}` : '目录使用旧缓存'
  }
  return syncedAt.value ? `目录已同步 · ${syncedAt.value}` : '目录已同步'
})

const compactText = computed(() => {
  if (isSyncing.value) return '同步目录中'
  if (!props.status?.available) return '无目录缓存'
  if (props.status.stale) return '目录缓存较旧'
  return '目录已同步'
})
</script>

<template>
  <div v-if="compact" class=":uno: flex flex-none gap-1.5 items-center" :title="statusText">
    <div aria-live="polite" class=":uno: text-xs text-gray-500 flex gap-1.5 items-center">
      <VStatusDot :color="dotColor" :animate="isSyncing" />
      <span class=":uno: hidden whitespace-nowrap sm:inline">{{ compactText }}</span>
    </div>
    <VButton
      v-tooltip="'刷新 models.dev 能力目录（不会修改已保存的模型）'"
      aria-label="刷新能力目录"
      size="sm"
      variant="ghost"
      shape="circle"
      :disabled="disabled || isSyncing"
      @click="$emit('refresh')"
    >
      <IconRefreshLine :class="{ ':uno: animate-ai-foundation-spin': isSyncing }" />
    </VButton>
  </div>
  <div
    v-else
    class=":uno: px-4 py-2 border-b border-gray-100 bg-white flex gap-3 items-center justify-between"
  >
    <div aria-live="polite" class=":uno: text-xs text-gray-500 flex gap-2 min-w-0 items-center">
      <VStatusDot :color="dotColor" :animate="isSyncing" />
      <a
        href="https://models.dev"
        target="_blank"
        rel="noopener noreferrer"
        class=":uno: flex-none hover:underline"
        >models.dev</a
      >
      <span class=":uno: truncate">{{ statusText }}</span>
      <span v-if="status?.error && !isSyncing" role="status" class=":uno: text-orange-600 truncate">
        {{ status.error }}
      </span>
    </div>
    <VButton
      v-tooltip="'刷新 models.dev 能力目录（每 24 小时自动同步，不会修改已保存的模型）'"
      aria-label="刷新能力目录"
      size="sm"
      variant="ghost"
      shape="circle"
      :disabled="disabled || isSyncing"
      @click="$emit('refresh')"
    >
      <IconRefreshLine :class="{ ':uno: animate-ai-foundation-spin': isSyncing }" />
    </VButton>
  </div>
</template>
