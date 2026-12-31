<script lang="ts" setup>
import type { ModelSyncFieldChange, ProviderTypeInfo } from '@/api/generated'
import {
  featureChangeTokens,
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

function policyBadge(change: ModelSyncFieldChange): {
  label: string
  color: 'neutral' | 'primary' | 'warning' | 'danger'
  applied: boolean
} {
  if (change.field === 'displayName') {
    return props.options.syncDisplayName
      ? { label: '将覆盖', color: 'warning', applied: true }
      : { label: '保留本地', color: 'neutral', applied: false }
  }
  if (change.protectedByManualOverride) {
    return props.options.overwriteManualCapabilities
      ? { label: '强制覆盖', color: 'warning', applied: true }
      : { label: '保留手动', color: 'neutral', applied: false }
  }
  if (change.impact === 'breaking') {
    return props.options.syncStructure
      ? { label: '将切换', color: 'danger', applied: true }
      : { label: '跳过变更', color: 'neutral', applied: false }
  }
  return { label: '将更新', color: 'primary', applied: true }
}

function updateOption(key: keyof ModelSyncUpdateOptions, checked: boolean) {
  emit('update:options', {
    ...props.options,
    [key]: checked,
  })
}
</script>

<template>
  <div class=":uno: border border-gray-200 rounded-md bg-white overflow-hidden" @click.stop>
    <div
      class=":uno: px-3 py-2 border-b border-gray-100 bg-gray-50/60 flex flex-wrap gap-2 items-center justify-between"
    >
      <span class=":uno: text-xs text-gray-500">字段差异 · 手动配置默认保留</span>
      <div
        v-if="showDisplayNameOpt || showManualCapOpt || showStructureOpt"
        class=":uno: text-xs text-gray-700 flex flex-wrap gap-4 items-center"
      >
        <label
          v-if="showDisplayNameOpt"
          class=":uno: inline-flex gap-1.5 cursor-pointer items-center"
          title="使用远端发现的名称覆盖本地自定义显示名"
        >
          <input
            type="checkbox"
            :checked="options.syncDisplayName"
            @change="updateOption('syncDisplayName', ($event.target as HTMLInputElement).checked)"
          />
          <span>覆盖显示名</span>
        </label>
        <label
          v-if="showManualCapOpt"
          class=":uno: inline-flex gap-1.5 cursor-pointer items-center"
          title="将管理员手动维护的能力字段一并改为发现/目录值"
        >
          <input
            type="checkbox"
            :checked="options.overwriteManualCapabilities"
            @change="
              updateOption(
                'overwriteManualCapabilities',
                ($event.target as HTMLInputElement).checked,
              )
            "
          />
          <span>覆盖手动能力</span>
        </label>
        <label
          v-if="showStructureOpt"
          class=":uno: inline-flex gap-1.5 cursor-pointer items-center"
          title="高影响：更新模型类型或调用接口"
        >
          <input
            type="checkbox"
            :checked="options.syncStructure"
            @change="updateOption('syncStructure', ($event.target as HTMLInputElement).checked)"
          />
          <span :class="options.syncStructure ? ':uno: font-medium text-orange-600' : ''">
            允许结构变更
          </span>
        </label>
      </div>
    </div>
    <div class=":uno: overflow-x-auto">
      <table class=":uno: text-xs text-left w-full border-collapse table-fixed">
        <colgroup>
          <col class=":uno: w-20 sm:w-28" />
          <col />
          <col />
          <col class=":uno: w-20 sm:w-24" />
        </colgroup>
        <thead>
          <tr class=":uno: text-gray-500 border-b border-gray-100 bg-gray-50/40">
            <th class=":uno: font-medium px-3 py-2">变更字段</th>
            <th class=":uno: font-medium px-3 py-2">当前本地值</th>
            <th class=":uno: font-medium px-3 py-2">发现 / 目录值</th>
            <th class=":uno: font-medium px-3 py-2">同步结果</th>
          </tr>
        </thead>
        <tbody class=":uno: divide-gray-100 divide-y">
          <tr v-for="change in changes" :key="change.field">
            <td class=":uno: text-gray-800 font-medium px-3 py-2 align-middle">
              {{ formatSyncFieldLabel(change.field) }}
            </td>
            <td class=":uno: px-3 py-2 align-middle break-words">
              <span
                :class="
                  policyBadge(change).applied && change.field !== 'features'
                    ? ':uno: line-through text-gray-400'
                    : ':uno: text-gray-600'
                "
              >
                {{ formatSyncFieldValue(change.field, change.localValue, providerType) }}
              </span>
            </td>
            <td class=":uno: text-gray-900 px-3 py-2 align-middle break-words">
              <template v-if="change.field === 'features'">
                <template
                  v-for="token in featureChangeTokens(change.localValue, change.discoveredValue)"
                  :key="token.label"
                >
                  <span
                    v-if="token.added"
                    class=":uno: text-[11px] text-blue-700 mx-0.5 px-1.5 py-0.5 rounded bg-blue-50 inline-block whitespace-nowrap"
                  >
                    +{{ token.label }}
                  </span>
                  <span v-else class=":uno: text-gray-700 mr-1">{{ token.label }}</span>
                </template>
                <span
                  v-if="!featureChangeTokens(change.localValue, change.discoveredValue).length"
                  class=":uno: text-gray-500"
                >
                  无
                </span>
              </template>
              <span v-else>{{
                formatSyncFieldValue(change.field, change.discoveredValue, providerType)
              }}</span>
            </td>
            <td class=":uno: px-3 py-2 align-middle">
              <VTag
                size="sm"
                :variant="policyBadge(change).applied ? 'soft' : 'outline'"
                :color="policyBadge(change).color"
              >
                {{ policyBadge(change).label }}
              </VTag>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>
