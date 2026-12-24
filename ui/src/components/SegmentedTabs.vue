<script setup lang="ts">
import { VSegmentedControl } from '@halo-dev/components'
import { computed, type Component } from 'vue'

export interface Tab {
  label: string
  value: string
  icon?: Component
}

const props = withDefaults(
  defineProps<{
    tabs: readonly Tab[]
    modelValue?: string
    disabled?: boolean
    compact?: boolean
    ariaLabel?: string
  }>(),
  {
    modelValue: undefined,
    disabled: false,
    compact: false,
    ariaLabel: undefined,
  },
)

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()

const activeValue = computed({
  get: () => props.modelValue ?? props.tabs[0]?.value ?? '',
  set: (val) => emit('update:modelValue', String(val)),
})

const options = computed(() =>
  props.tabs.map((tab) => ({
    value: tab.value,
    label: tab.label,
    icon: tab.icon,
  })),
)
</script>

<template>
  <VSegmentedControl
    v-model="activeValue"
    :options="options"
    :disabled="props.disabled"
    :size="props.compact ? 'sm' : 'md'"
    :block="props.compact"
    :aria-label="props.ariaLabel"
    class=":uno: min-w-0"
  />
</template>
