<script setup lang="ts">
import type { AiModel, AiProvider, CallerPluginInfo } from '@/api/generated'
import { USAGE_RANGE_OPTIONS, type UsageFilterState } from '@/composables/use-usage-filters'
import {
  USAGE_MODEL_TYPE_OPTIONS,
  USAGE_OPERATION_OPTIONS,
  USAGE_QUALITY_OPTIONS,
  USAGE_STATUS_OPTIONS,
} from '@/utils/usage'
import { IconRefreshLine, VButton, VDropdown, VDropdownItem } from '@halo-dev/components'
import { computed, ref, watch } from 'vue'
import MingcuteArrowDownLine from '~icons/mingcute/down-line'
import MingcuteFilterLine from '~icons/mingcute/filter-line'
import MingcuteMore2Line from '~icons/mingcute/more-2-line'
import UsageDateRangePicker from './UsageDateRangePicker.vue'
import UsageSegmented from './UsageSegmented.vue'
import UsageSelect from './UsageSelect.vue'

const AUTO_REFRESH_OPTIONS = [
  { label: '关闭', value: 0 },
  { label: '3 秒', value: 3_000 },
  { label: '5 秒', value: 5_000 },
  { label: '10 秒', value: 10_000 },
  { label: '30 秒', value: 30_000 },
  { label: '1 分钟', value: 60_000 },
] as const

const props = defineProps<{
  state: UsageFilterState
  callers?: CallerPluginInfo[]
  providers?: AiProvider[]
  models?: AiModel[]
  featureInvalid?: boolean
  hasDimensionFilters?: boolean
  fetching?: boolean
  autoRefreshInterval?: number
}>()

const emit = defineEmits<{
  (event: 'change', patch: Partial<UsageFilterState>): void
  (event: 'clear'): void
  (event: 'refresh'): void
  (event: 'reset'): void
  (event: 'auto-refresh-change', interval: number): void
}>()

const autoRefreshLabel = computed(
  () =>
    AUTO_REFRESH_OPTIONS.find((option) => option.value === props.autoRefreshInterval)?.label ||
    '关闭',
)

const callerItems = computed(() => [
  { label: '全部', value: undefined },
  ...(props.callers || [])
    .filter((caller) => caller.pluginName)
    .map((caller) => ({
      label: caller.displayName || (caller.pluginName as string),
      description: caller.displayName ? caller.pluginName : undefined,
      value: caller.pluginName as string,
    })),
])

const providerItems = computed(() => [
  { label: '全部', value: undefined },
  ...(props.providers || []).map((provider) => ({
    label: provider.spec.displayName || provider.metadata.name,
    description: provider.spec.displayName ? provider.metadata.name : undefined,
    value: provider.metadata.name,
  })),
])

const modelItems = computed(() => [
  { label: '全部', value: undefined },
  ...(props.models || []).map((model) => ({
    label: model.spec.displayName || model.metadata.name,
    description: model.spec.displayName ? model.metadata.name : undefined,
    value: model.metadata.name,
  })),
])

const expanded = ref(false)
const advancedActive = computed(() =>
  [
    props.state.modelType,
    props.state.operation,
    props.state.usageQuality,
    props.state.feature,
  ].some(Boolean),
)

watch(
  advancedActive,
  (active) => {
    if (active) expanded.value = true
  },
  { immediate: true },
)

const ALL_OPTION = { label: '全部', value: undefined }

function update(patch: Partial<UsageFilterState>) {
  emit('change', patch)
}
</script>

<template>
  <div class=":uno: flex flex-col gap-4">
    <div class=":uno: flex flex-wrap gap-3 items-center">
      <div class=":uno: mr-auto min-w-0">
        <h2 class=":uno: text-sm text-gray-950 font-semibold">用量统计</h2>
      </div>
      <UsageSegmented
        :model-value="state.range"
        aria-label="时间范围"
        :options="[...USAGE_RANGE_OPTIONS]"
        @update:model-value="update({ range: $event || '30d' })"
      />
      <div class=":uno: inline-flex shrink-0 gap-0.5 items-center">
        <VButton
          v-tooltip="'刷新'"
          aria-label="刷新"
          size="sm"
          variant="ghost"
          shape="circle"
          @click="emit('refresh')"
        >
          <IconRefreshLine :class="{ ':uno: animate-ai-foundation-spin': fetching }" />
        </VButton>
        <VDropdown placement="bottom-end" :distance="6">
          <VButton size="sm" variant="ghost" aria-label="自动刷新周期">
            {{ autoRefreshLabel }}
            <template #icon><MingcuteArrowDownLine /></template>
          </VButton>
          <template #popper>
            <div class=":uno: text-xs text-gray-400 px-3 pb-1 pt-2">刷新周期</div>
            <VDropdownItem
              v-for="option in AUTO_REFRESH_OPTIONS"
              :key="option.value"
              v-close-popper
              :selected="option.value === autoRefreshInterval"
              @click="emit('auto-refresh-change', option.value)"
            >
              {{ option.label }}
            </VDropdownItem>
          </template>
        </VDropdown>
        <VDropdown placement="bottom-end" :distance="6">
          <VButton aria-label="更多操作" shape="circle" variant="ghost" size="sm">
            <MingcuteMore2Line />
          </VButton>
          <template #popper>
            <VDropdownItem v-close-popper type="danger" @click="emit('reset')">
              重置统计
            </VDropdownItem>
          </template>
        </VDropdown>
      </div>
    </div>

    <div class=":uno: flex flex-wrap gap-2 items-center" v-if="state.range === 'custom'">
      <UsageDateRangePicker
        :from-date="state.fromDate"
        :to-date="state.toDate"
        @update="update($event)"
      />
    </div>

    <div class=":uno: pt-3 border-t border-gray-100 flex flex-wrap gap-2 items-center">
      <UsageSelect
        :model-value="state.callerPlugin"
        label="调用插件"
        :items="callerItems"
        searchable
        @update:model-value="update({ callerPlugin: $event || undefined })"
      />
      <UsageSelect
        :model-value="state.providerName"
        label="供应商"
        allow-custom
        :items="providerItems"
        searchable
        @update:model-value="update({ providerName: $event || undefined })"
      />
      <UsageSelect
        :model-value="state.modelName"
        label="模型"
        allow-custom
        :items="modelItems"
        searchable
        @update:model-value="update({ modelName: $event || undefined })"
      />
      <UsageSelect
        :model-value="state.status"
        label="状态"
        :items="[ALL_OPTION, ...USAGE_STATUS_OPTIONS]"
        @update:model-value="update({ status: $event || undefined })"
      />
      <VButton size="sm" :aria-expanded="expanded" @click="expanded = !expanded"
        ><template #icon><MingcuteFilterLine /></template>更多筛选</VButton
      >
      <VButton
        v-if="hasDimensionFilters"
        size="sm"
        variant="ghost"
        aria-label="清除筛选"
        @click="emit('clear')"
        >清除筛选</VButton
      >
    </div>
    <div
      v-show="expanded"
      class=":uno: pt-3 border-t border-gray-100 flex flex-wrap gap-4 items-center"
    >
      <UsageSelect
        :model-value="state.modelType"
        label="模型类型"
        :items="[ALL_OPTION, ...USAGE_MODEL_TYPE_OPTIONS]"
        @update:model-value="update({ modelType: $event || undefined })"
      />
      <UsageSelect
        :model-value="state.operation"
        label="操作"
        :items="[ALL_OPTION, ...USAGE_OPERATION_OPTIONS]"
        @update:model-value="update({ operation: $event || undefined })"
      />
      <UsageSelect
        :model-value="state.usageQuality"
        label="用量质量"
        :items="[ALL_OPTION, ...USAGE_QUALITY_OPTIONS]"
        @update:model-value="update({ usageQuality: $event || undefined })"
      />
      <div
        class=":uno: usage-feature-control"
        :data-invalid="featureInvalid || undefined"
      >
        <input
          type="text"
          aria-label="功能标识"
          placeholder="功能标识"
          class=":uno: usage-feature-input"
          :aria-invalid="featureInvalid || undefined"
          :value="state.feature"
          @input="update({ feature: ($event.target as HTMLInputElement).value || undefined })"
        />
      </div>
    </div>
    <div v-if="featureInvalid" class=":uno: text-xs text-red-600">
      仅支持小写字母、数字和 . _ -，长度 1-64；当前输入不会生效。
    </div>
  </div>
</template>

<style scoped>
@layer halo-plugins.ai-foundation {
.usage-feature-control {
  display: flex;
  align-items: center;
  width: 180px;
  height: var(--ui-control-height-sm);
  min-width: 0;
  border: 1px solid var(--ui-color-input);
  border-radius: var(--ui-radius);
  background: var(--ui-color-surface);
  color: var(--ui-color-foreground-secondary);
}
.usage-feature-control:focus-within {
  border-color: var(--ui-color-border-strong);
  box-shadow: 0 0 0 1px var(--ui-color-ring);
}
.usage-feature-control[data-invalid='true'] {
  border-color: var(--ui-color-danger);
}
.usage-feature-input {
  width: 100%;
  height: 100%;
  min-width: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  padding: 0 var(--ui-control-padding-x-md);
  font-family: inherit;
  font-size: var(--ui-control-font-size-md);
  color: inherit;
  outline: none;
}
.usage-feature-input::placeholder {
  color: var(--ui-color-foreground-subtle);
}
}
</style>
