<script setup lang="ts">
import { VFilterDropdown, type FilterDropdownOption } from '@halo-dev/components'
import { computed, ref } from 'vue'

interface UsageSelectItem {
  label: string
  value?: string
  description?: string
}

const props = defineProps<{
  label: string
  modelValue?: string
  items: UsageSelectItem[]
  searchable?: boolean
  allowCustom?: boolean
}>()

const emit = defineEmits<{ (event: 'update:modelValue', value: string | undefined): void }>()

const keyword = ref('')
const selected = computed(() => props.items.find((item) => item.value === props.modelValue))
const ariaLabel = computed(
  () => `${props.label}：${selected.value?.label || props.modelValue || '全部'}`,
)
const options = computed<FilterDropdownOption[]>(() =>
  props.items
    .filter((item): item is UsageSelectItem & { value: string } => !!item.value)
    .map((item) => ({
      label: item.label,
      value: item.value,
      description: item.description,
      keywords: [item.value],
    })),
)
const remoteSearch = computed(() => Boolean(props.allowCustom && props.searchable))
const filteredOptions = computed<FilterDropdownOption[]>(() => {
  const value = keyword.value.trim()
  if (!remoteSearch.value || !value) return options.value

  const query = value.toLocaleLowerCase()
  const visible = options.value.filter((option) =>
    `${option.label} ${option.description || ''} ${String(option.value)}`
      .toLocaleLowerCase()
      .includes(query),
  )
  if (options.value.some((option) => option.value === value)) return visible

  return [
    ...visible,
    {
      label: `历史标识：${value}`,
      value,
      description: '按已删除资源的完整标识查询',
      keywords: [value],
    },
  ]
})

function resetKeyword() {
  keyword.value = ''
}

function onTriggerKeydown(event: KeyboardEvent) {
  if (event.key === 'ArrowDown' || event.key === 'Enter' || event.key === ' ') {
    resetKeyword()
  }
}

function handleUpdate(value: string | number | boolean | undefined) {
  keyword.value = ''
  emit('update:modelValue', value === undefined ? undefined : String(value))
}
</script>

<template>
  <span
    class=":uno: contents"
    @pointerdown.capture="resetKeyword"
    @keydown.capture="onTriggerKeydown"
  >
    <VFilterDropdown
      :aria-label="ariaLabel"
      :label="label"
      :model-value="modelValue"
      :options="filteredOptions"
      :searchable="searchable || allowCustom"
      :remote-search="remoteSearch"
      :search-delay="0"
      :search-placeholder="`搜索${label}名称或标识`"
      show-clear-option
      clear-label="全部"
      empty-text="没有匹配的选项"
      variant="outline"
      @search="keyword = $event"
      @update:model-value="handleUpdate"
    />
  </span>
</template>
