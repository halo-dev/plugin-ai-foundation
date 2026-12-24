<script setup lang="ts">
import {
  VButton,
  VDateRangePickerDropdown,
  type DateRangeValue,
} from '@halo-dev/components'
import { computed } from 'vue'
import MingcuteCalendarLine from '~icons/mingcute/calendar-line'

const props = defineProps<{
  fromDate?: string
  toDate?: string
}>()

const emit = defineEmits<{
  (event: 'update', value: { fromDate?: string; toDate?: string }): void
}>()

const modelValue = computed<DateRangeValue>(() =>
  props.fromDate && props.toDate
    ? { start: props.fromDate, end: props.toDate }
    : {},
)

const maxValue = new Date(Date.now() - new Date().getTimezoneOffset() * 60_000)
  .toISOString()
  .slice(0, 10)

const label = computed(() =>
  props.fromDate && props.toDate ? `${props.fromDate} 至 ${props.toDate}` : '选择起止日期',
)

function update(value?: DateRangeValue) {
  if (!value?.start || !value.end) return
  emit('update', { fromDate: value.start, toDate: value.end })
}
</script>

<template>
  <VDateRangePickerDropdown
    :model-value="modelValue"
    locale="zh-CN"
    :week-starts-on="1"
    :max-value="maxValue"
    fixed-weeks
    @update:model-value="update"
  >
    <template #trigger>
      <VButton size="sm" aria-label="自定义起止日期">
        <template #icon><MingcuteCalendarLine /></template>
        <span :class="fromDate && toDate ? undefined : ':uno: text-foreground-subtle'">
          {{ label }}
        </span>
      </VButton>
    </template>
  </VDateRangePickerDropdown>
</template>
