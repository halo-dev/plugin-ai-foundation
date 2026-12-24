<script setup lang="ts">
import type { ModelOption } from '@/api/generated'
import { capabilityUnavailableDetailsLabel } from '@/utils/capabilities'
import { SelectItem, SelectItemIndicator, SelectItemText } from 'reka-ui'
import { computed } from 'vue'
import MingcuteCheckLine from '~icons/mingcute/check-line'
import {
  isModelOptionSelectable,
  missingRequiredFeatureLabels,
  modelDetailLabels,
  modelOptionDisplayName,
  modelOptionUnavailableReasonLabel,
  shouldShowModelDetails,
  shouldShowModelId,
} from './ai-model-selector'

const props = defineProps<{
  model: ModelOption
  selected: boolean
  requiredFeatures?: string[]
}>()

const emit = defineEmits<{
  select: [model: ModelOption]
}>()

const missingFeatureLabels = computed(() => {
  if (!isModelOptionSelectable(props.model)) {
    return []
  }
  return missingRequiredFeatureLabels(props.model, props.requiredFeatures)
})
</script>

<template>
  <SelectItem
    :value="props.model.name!"
    :text-value="modelOptionDisplayName(props.model)"
    :disabled="!props.model.name || !isModelOptionSelectable(props.model)"
    :data-ai-model-selectable="
      props.model.name && isModelOptionSelectable(props.model) ? '' : undefined
    "
    class=":uno: text-[13px] text-gray-800 leading-5 mx-1.5 py-2 pl-3 pr-2 outline-none rounded-md flex gap-1.5 cursor-pointer select-none transition-colors items-center relative focus:bg-gray-100 hover:bg-gray-100"
    :class="[
      props.selected ? ':uno: bg-blue-50 font-medium text-blue-700' : '',
      !props.model.name || !isModelOptionSelectable(props.model)
        ? ':uno: cursor-not-allowed opacity-50'
        : '',
    ]"
    @select="emit('select', props.model)"
  >
    <SelectItemText as-child>
      <span class=":uno: flex-1 min-w-0">
        <span class=":uno: flex gap-1.5 items-center">
          <span class=":uno: leading-5 min-w-0 truncate">
            {{ modelOptionDisplayName(props.model) }}
          </span>
          <span
            v-if="shouldShowModelId(props.model)"
            class=":uno: text-[11px] leading-4 opacity-50 flex-none"
          >
            {{ props.model.modelId }}
          </span>
        </span>
        <span
          v-if="shouldShowModelDetails(props.model)"
          class=":uno: text-[11px] text-gray-500 leading-4 mt-1 flex flex-wrap items-center"
        >
          <template v-for="(detail, index) in modelDetailLabels(props.model)" :key="detail">
            <span v-if="index" class=":uno: text-gray-300 mx-1" aria-hidden="true">·</span>
            <span>{{ detail }}</span>
          </template>
          <span v-if="!isModelOptionSelectable(props.model)" class=":uno: text-red-600 ml-2">
            {{
              capabilityUnavailableDetailsLabel(props.model) ||
              modelOptionUnavailableReasonLabel(props.model.unavailableReason ?? undefined)
            }}
          </span>
        </span>
        <span
          v-if="missingFeatureLabels.length"
          class=":uno: text-[11px] text-orange-600 leading-4 mt-1 block"
        >
          当前模型不支持{{ missingFeatureLabels.join('、') }}，可能无法正常使用
        </span>
      </span>
    </SelectItemText>

    <SelectItemIndicator class=":uno: text-blue-600 flex-none">
      <MingcuteCheckLine class=":uno: size-3.5" aria-hidden="true" />
    </SelectItemIndicator>
  </SelectItem>
</template>
