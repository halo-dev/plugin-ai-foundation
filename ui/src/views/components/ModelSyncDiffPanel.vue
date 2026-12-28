<script lang="ts" setup>
import type { ModelSyncFieldChange, ProviderTypeInfo } from '@/api/generated'
import {
  formatSyncFieldLabel,
  formatSyncFieldValue,
  hasBreakingChange,
  hasDisplayNameChange,
  hasManualCapabilityChange,
  type ModelSyncUpdateOptions,
} from '@/utils/model-sync'
import { VTag } from '@halo-dev/components'
import { computed } from 'vue'

const props = defineProps<{
  changes: ModelSyncFieldChange[]
  options: ModelSyncUpdateOptions
  providerType?: ProviderTypeInfo
}>()

const emit = defineEmits<{
  (event: 'update:options', value: ModelSyncUpdateOptions): void
}>()

const showDisplayNameOpt = computed(() => hasDisplayNameChange(props.changes))
const showManualCapOpt = computed(() => hasManualCapabilityChange(props.changes))
const showStructureOpt = computed(() => hasBreakingChange(props.changes))
const hasAnyOption = computed(
  () => showDisplayNameOpt.value || showManualCapOpt.value || showStructureOpt.value,
)

function policyBadge(change: ModelSyncFieldChange): {
  label: string
  color: 'neutral' | 'primary' | 'warning' | 'danger'
} {
  if (change.field === 'displayName') {
    return props.options.syncDisplayName
      ? { label: '将覆盖', color: 'warning' }
      : { label: '保留本地', color: 'neutral' }
  }
  if (change.protectedByManualOverride) {
    return props.options.overwriteManualCapabilities
      ? { label: '强制覆盖', color: 'warning' }
      : { label: '跳过保护', color: 'neutral' }
  }
  if (change.impact === 'breaking') {
    return props.options.syncStructure
      ? { label: '将切换', color: 'danger' }
      : { label: '默认跳过', color: 'neutral' }
  }
  return { label: '将更新', color: 'primary' }
}

function updateOption(key: keyof ModelSyncUpdateOptions, checked: boolean) {
  emit('update:options', {
    ...props.options,
    [key]: checked,
  })
}
</script>

<template>
  <div
    class=":uno: mt-2 border border-gray-200 rounded-md bg-gray-50/70 overflow-hidden"
    @click.stop
  >
    <div class=":uno: overflow-x-auto">
      <table class=":uno: text-xs text-left w-full border-collapse">
        <thead>
          <tr class=":uno: text-gray-500 border-b border-gray-200 bg-white">
            <th class=":uno: font-medium px-3 py-1.5 w-28">变更字段</th>
            <th class=":uno: font-medium px-3 py-1.5">当前本地值</th>
            <th class=":uno: font-medium px-3 py-1.5">发现/目录值</th>
            <th class=":uno: font-medium px-3 py-1.5 w-24">同步策略</th>
          </tr>
        </thead>
        <tbody class=":uno: divide-gray-200 divide-y">
          <tr v-for="change in changes" :key="change.field">
            <td class=":uno: text-gray-800 font-medium px-3 py-2 align-top">
              {{ formatSyncFieldLabel(change.field) }}
            </td>
            <td class=":uno: text-gray-500 px-3 py-2 align-top break-all">
              {{ formatSyncFieldValue(change.field, change.localValue, providerType) }}
            </td>
            <td class=":uno: text-gray-900 px-3 py-2 align-top break-all">
              {{ formatSyncFieldValue(change.field, change.discoveredValue, providerType) }}
            </td>
            <td class=":uno: px-3 py-2 align-top">
              <VTag :color="policyBadge(change).color">{{ policyBadge(change).label }}</VTag>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <div
      v-if="hasAnyOption"
      class=":uno: text-xs text-gray-700 px-3 py-2 border-t border-gray-200 bg-white flex flex-wrap gap-4 items-center"
    >
      <label
        v-if="showDisplayNameOpt"
        class=":uno: inline-flex gap-1.5 cursor-pointer items-center"
      >
        <input
          type="checkbox"
          :checked="options.syncDisplayName"
          @change="updateOption('syncDisplayName', ($event.target as HTMLInputElement).checked)"
        />
        <span>同时覆盖本地显示名</span>
      </label>
      <label v-if="showManualCapOpt" class=":uno: inline-flex gap-1.5 cursor-pointer items-center">
        <input
          type="checkbox"
          :checked="options.overwriteManualCapabilities"
          @change="
            updateOption('overwriteManualCapabilities', ($event.target as HTMLInputElement).checked)
          "
        />
        <span>覆盖管理员手动能力配置</span>
      </label>
      <label v-if="showStructureOpt" class=":uno: inline-flex gap-1.5 cursor-pointer items-center">
        <input
          type="checkbox"
          :checked="options.syncStructure"
          @change="updateOption('syncStructure', ($event.target as HTMLInputElement).checked)"
        />
        <span>允许更新模型类型 / 调用接口（高影响）</span>
      </label>
    </div>
  </div>
</template>
