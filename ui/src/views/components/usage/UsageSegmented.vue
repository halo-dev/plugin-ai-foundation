<script setup lang="ts">
import { VSegmentedControl } from '@halo-dev/components'

interface UsageSegmentedOption {
  label: string
  value: string
}

defineProps<{
  modelValue?: string
  options: UsageSegmentedOption[]
  ariaLabel?: string
}>()

const emit = defineEmits<{ (event: 'update:modelValue', value: string): void }>()
</script>

<template>
  <VSegmentedControl
    :model-value="modelValue ?? ''"
    :options="options"
    size="xs"
    :aria-label="ariaLabel"
    @update:model-value="emit('update:modelValue', String($event))"
  />
</template>
