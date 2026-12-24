<script setup lang="ts">
import type { Tab } from '@/components/SegmentedTabs.vue'
import SegmentedTabs from '@/components/SegmentedTabs.vue'
import { AI_FOUNDATION_ROUTE_NAMES } from '@/routes'
import { VPageHeader, VPageShell } from '@halo-dev/components'
import { computed } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import MingcuteAiLine from '~icons/mingcute/ai-line'

const tabs: Tab[] = [
  {
    label: '模型配置',
    value: AI_FOUNDATION_ROUTE_NAMES.PROVIDERS,
  },
  {
    label: '模型列表',
    value: AI_FOUNDATION_ROUTE_NAMES.MODELS,
  },
  {
    label: '默认模型',
    value: AI_FOUNDATION_ROUTE_NAMES.DEFAULTS,
  },
  {
    label: '调用插件',
    value: AI_FOUNDATION_ROUTE_NAMES.CALLERS,
  },
  {
    label: '用量统计',
    value: AI_FOUNDATION_ROUTE_NAMES.USAGE,
  },
  {
    label: '测试',
    value: AI_FOUNDATION_ROUTE_NAMES.TEST,
  },
]

const route = useRoute()
const router = useRouter()

const fullHeightRouteNames = new Set<string>([
  AI_FOUNDATION_ROUTE_NAMES.PROVIDERS,
  AI_FOUNDATION_ROUTE_NAMES.TEST,
])

const fillPage = computed(() => fullHeightRouteNames.has(String(route.name)))

const activeRouteName = computed({
  get: () => {
    const matchedTab = tabs.find((item) => {
      return route.matched.some((record) => record.name === item.value)
    })
    return matchedTab?.value || AI_FOUNDATION_ROUTE_NAMES.PROVIDERS
  },
  set: (value) => {
    if (value !== activeRouteName.value) {
      void router.push({ name: value })
    }
  },
})
</script>

<template>
  <VPageShell :fill="fillPage">
    <template #header>
      <VPageHeader title="AI Foundation">
        <template #icon>
          <MingcuteAiLine />
        </template>
      </VPageHeader>
    </template>

    <div class=":uno: flex flex-col gap-3" :class="{ ':uno: h-full min-h-0': fillPage }">
      <div class=":uno: flex-none overflow-x-auto">
        <SegmentedTabs v-model="activeRouteName" :tabs="tabs" aria-label="AI Foundation 页面导航" />
      </div>

      <div :class="fillPage ? ':uno: min-h-0 flex-1 overflow-y-auto' : ''">
        <RouterView />
      </div>
    </div>
  </VPageShell>
</template>
