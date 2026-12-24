<script setup lang="ts">
import type { ModelOption } from '@/api/generated'
import { useModelOptionsFetch } from '@/composables/use-model-options-fetch'
import { AI_FOUNDATION_ROUTE_NAMES } from '@/routes'
import type { RequiredModelCapabilitiesValue } from '@/utils/capabilities'
import { groupModelOptionsByProvider } from '@/utils/model-options'
import { VLoading } from '@halo-dev/components'
import { useFuse } from '@vueuse/integrations/useFuse'
import {
  SelectContent,
  SelectGroup,
  SelectIcon,
  SelectLabel,
  SelectPortal,
  SelectRoot,
  SelectScrollDownButton,
  SelectScrollUpButton,
  SelectTrigger,
  SelectValue,
  SelectViewport,
} from 'reka-ui'
import { computed, nextTick, shallowRef, useId, useTemplateRef, watch } from 'vue'
import { RouterLink } from 'vue-router'
import MingcuteCloseLine from '~icons/mingcute/close-line'
import MingcuteDownLine from '~icons/mingcute/down-line'
import MingcuteGrid2Line from '~icons/mingcute/grid-2-line'
import MingcuteSearchLine from '~icons/mingcute/search-line'
import MingcuteSettings3Line from '~icons/mingcute/settings-3-line'
import RiBrainLine from '~icons/ri/brain-line'
import {
  isModelOptionSelectable,
  normalizeRequiredFeatures,
  selectedModelDisplayName,
} from './ai-model-selector'
import AiModelSelectOption from './AiModelSelectOption.vue'

const props = withDefaults(
  defineProps<{
    name?: string
    label?: string
    help?: string
    modelType?: string
    providerName?: string
    providerType?: string
    enabled?: boolean
    available?: boolean | null
    requiredFeatures?: string | string[]
    requiredCapabilities?: RequiredModelCapabilitiesValue
    modelValue?: string
    placeholder?: string
    searchPlaceholder?: string
    clearable?: boolean
    disabled?: boolean
    fullWidth?: boolean
  }>(),
  {
    name: undefined,
    label: undefined,
    help: undefined,
    modelType: undefined,
    providerName: undefined,
    providerType: undefined,
    enabled: undefined,
    available: true,
    requiredFeatures: undefined,
    requiredCapabilities: undefined,
    modelValue: undefined,
    placeholder: '请选择模型',
    searchPlaceholder: '搜索...',
    clearable: true,
    disabled: false,
    fullWidth: false,
  },
)

const emit = defineEmits<{
  (event: 'update:modelValue', value: string | undefined): void
}>()

const triggerId = useId()
const helpId = `${triggerId}-help`
const searchInputRef = useTemplateRef<HTMLInputElement>('searchInput')
const providerRailRef = useTemplateRef<HTMLElement>('providerRail')
const keyword = shallowRef('')
const isOpen = shallowRef(false)
const providerFilter = shallowRef<string | null>(null)
const selectedModelSnapshot = shallowRef<ModelOption>()

const modelType = computed(() => props.modelType)
const providerName = computed(() => props.providerName)
const providerType = computed(() => props.providerType)
const enabled = computed(() => props.enabled)
const available = computed(() => (props.available === null ? undefined : props.available))
const requiredFeatures = computed(() => normalizeRequiredFeatures(props.requiredFeatures))
const requiredCapabilities = computed(() => props.requiredCapabilities)

const { data: modelOptions, isLoading } = useModelOptionsFetch({
  modelType,
  providerName,
  providerType,
  enabled,
  available,
  requiredCapabilities,
})

const { results: fuseResults } = useFuse(
  keyword,
  computed(() => modelOptions.value ?? []),
  {
    fuseOptions: {
      keys: ['displayName', 'modelId', 'name', 'provider.displayName', 'provider.name'],
      threshold: 0.2,
      shouldSort: true,
    },
    matchAllWhenSearchEmpty: true,
  },
)

const providerGroups = computed(() => {
  return groupModelOptionsByProvider(modelOptions.value)
})
const groups = computed(() => {
  const keywordGroups = groupModelOptionsByProvider(fuseResults.value.map((result) => result.item))
  if (providerFilter.value === null) {
    return keywordGroups
  }
  return keywordGroups.filter((group) => group.key === providerFilter.value)
})
const selectedValue = computed(() => props.modelValue || undefined)
const selectedModel = computed(() => {
  return modelOptions.value?.find((model) => model.name === selectedValue.value)
})
const selectedModelDetails = computed(() => selectedModel.value || selectedModelSnapshot.value)
const selectedDisplayName = computed(() => {
  return selectedModelDisplayName(
    selectedModel.value,
    selectedModelSnapshot.value,
    selectedValue.value || '',
  )
})
const selectableModels = computed(() => {
  return groups.value.flatMap((group) => {
    return group.models.filter((model) => model.name && isModelOptionSelectable(model))
  })
})
const hasModels = computed(() => groups.value.some((group) => group.models.length > 0))
const emptyText = computed(() => {
  if (keyword.value) {
    return '未找到匹配模型'
  }
  if (requiredCapabilities.value) {
    return '没有满足能力要求的模型'
  }
  return '暂无匹配模型'
})

watch(
  [selectedValue, selectedModel],
  ([value, model]) => {
    if (!value) {
      selectedModelSnapshot.value = undefined
      return
    }
    if (model) {
      selectedModelSnapshot.value = model
      return
    }
    if (selectedModelSnapshot.value?.name !== value) {
      selectedModelSnapshot.value = undefined
    }
  },
  { immediate: true },
)

watch(isOpen, (open) => {
  if (!open) {
    keyword.value = ''
    providerFilter.value = null
  }
})

watch(providerGroups, (groups) => {
  if (
    providerFilter.value !== null &&
    !groups.some((group) => group.key === providerFilter.value)
  ) {
    providerFilter.value = null
  }
})

watch(
  () => props.disabled,
  (disabled) => {
    if (disabled) {
      isOpen.value = false
    }
  },
)

function focusSearchInput() {
  nextTick(() => {
    window.requestAnimationFrame(() => {
      if (isOpen.value) {
        searchInputRef.value?.focus({ preventScroll: true })
      }
    })
  })
}

function handleOpenChange(open: boolean) {
  isOpen.value = open
  if (!open) {
    return
  }

  focusSearchInput()
}

function handleValueChange(value: unknown) {
  if (typeof value === 'string') {
    emit('update:modelValue', value || undefined)
  }
}

function rememberSelection(model: ModelOption) {
  if (!model.name || !isModelOptionSelectable(model)) {
    return
  }

  selectedModelSnapshot.value = model
  keyword.value = ''
}

function clearSelection() {
  if (props.disabled) {
    return
  }

  selectedModelSnapshot.value = undefined
  emit('update:modelValue', undefined)
}

function selectProviderFilter(key: string | null) {
  providerFilter.value = key
  focusSearchInput()
}

function providerRailButtons() {
  return Array.from(providerRailRef.value?.querySelectorAll<HTMLButtonElement>('button') ?? [])
}

function focusProviderRailButton(index: number) {
  const buttons = providerRailButtons()
  if (!buttons.length) {
    return
  }
  buttons[(index + buttons.length) % buttons.length]?.focus()
}

function handleProviderRailKeydown(event: KeyboardEvent, index: number) {
  event.stopPropagation()
  switch (event.key) {
    case 'ArrowDown':
      event.preventDefault()
      focusProviderRailButton(index + 1)
      break
    case 'ArrowUp':
      event.preventDefault()
      focusProviderRailButton(index - 1)
      break
    case 'Home':
      event.preventDefault()
      focusProviderRailButton(0)
      break
    case 'End':
      event.preventDefault()
      focusProviderRailButton(providerRailButtons().length - 1)
      break
    case 'Tab':
      event.preventDefault()
      searchInputRef.value?.focus({ preventScroll: true })
      break
    case 'Escape':
      event.preventDefault()
      isOpen.value = false
      break
  }
}

async function focusModelFromSearch(delta: -1 | 1) {
  const models = selectableModels.value
  if (!models.length) {
    return
  }

  const selectedIndex = models.findIndex((model) => model.name === selectedValue.value)
  const nextIndex =
    selectedIndex < 0
      ? delta === 1
        ? 0
        : models.length - 1
      : (selectedIndex + delta + models.length) % models.length

  await nextTick()
  const optionElements = searchInputRef.value
    ?.closest('[role="listbox"]')
    ?.querySelectorAll<HTMLElement>('[data-ai-model-selectable]')
  optionElements?.[nextIndex]?.focus({ preventScroll: true })
}

function selectCurrentSearchResult() {
  const model =
    selectableModels.value.find((item) => item.name === selectedValue.value) ||
    selectableModels.value[0]
  if (!model?.name) {
    return
  }

  rememberSelection(model)
  emit('update:modelValue', model.name)
  isOpen.value = false
}

function handleSearchKeydown(event: KeyboardEvent) {
  switch (event.key) {
    case 'ArrowDown':
      event.preventDefault()
      event.stopPropagation()
      focusModelFromSearch(1)
      break
    case 'ArrowUp':
      event.preventDefault()
      event.stopPropagation()
      focusModelFromSearch(-1)
      break
    case 'Enter':
      event.preventDefault()
      event.stopPropagation()
      selectCurrentSearchResult()
      break
    case 'Escape':
      event.preventDefault()
      event.stopPropagation()
      isOpen.value = false
      break
    case 'Tab':
      if (providerGroups.value.length) {
        event.preventDefault()
        event.stopPropagation()
        focusProviderRailButton(event.shiftKey ? -1 : 0)
      }
      break
    default:
      event.stopPropagation()
  }
}
</script>

<template>
  <div
    class=":uno: text-sm py-4 transition-all first:pt-0 last:pb-0 formkit-disabled:opacity-70 formkit-disabled:cursor-not-allowed formkit-disabled:pointer-events-none"
    :data-disabled="props.disabled || undefined"
  >
    <label
      v-if="props.label"
      :for="triggerId"
      class=":uno: text-sm text-foreground-secondary font-medium mb-1.5 block"
    >
      {{ props.label }}
    </label>

    <SelectRoot
      :model-value="selectedValue"
      :open="isOpen"
      :name="props.name"
      :disabled="props.disabled"
      @update:model-value="handleValueChange"
      @update:open="handleOpenChange"
    >
      <div class=":uno: relative" :class="props.fullWidth ? ':uno: w-full' : ':uno: sm:max-w-lg'">
        <SelectTrigger
          :id="triggerId"
          :aria-describedby="props.help ? helpId : undefined"
          class=":uno: group text-control-md text-foreground pl-control-x-md text-left border border-input rounded-base bg-surface flex h-control-md w-full cursor-pointer transition-all items-center focus:outline-hidden data-[state=open]:border-ring focus:border-ring formkit-invalid:border-danger disabled:bg-surface-subtle disabled:opacity-70 disabled:cursor-not-allowed data-[state=open]:ring-2 focus:ring-2 data-[state=open]:ring-ring/30 focus:ring-ring/30 formkit-invalid:ring-danger/30"
          :class="
            props.clearable && selectedValue && !props.disabled
              ? ':uno: pr-8'
              : ':uno: pr-control-x-md'
          "
        >
          <SelectValue class=":uno: flex flex-1 min-w-0 items-center">
            <img
              v-if="selectedValue && selectedModelDetails?.provider?.iconUrl"
              :src="selectedModelDetails.provider.iconUrl"
              class=":uno: mr-1.5 rounded-sm flex-none size-4 object-contain"
              alt=""
            />
            <RiBrainLine
              v-else-if="selectedValue"
              class=":uno: text-foreground-subtle mr-1.5 flex-none size-4"
              aria-hidden="true"
            />
            <span
              class=":uno: flex-1 min-w-0 truncate"
              :class="selectedValue ? ':uno: text-foreground' : ':uno: text-foreground-muted'"
            >
              {{ selectedValue ? selectedDisplayName : props.placeholder }}
            </span>
          </SelectValue>

          <SelectIcon class=":uno: ml-1 flex-none">
            <MingcuteDownLine
              class=":uno: text-foreground-muted size-4 transition-transform duration-200 group-data-[state=open]:rotate-180"
              aria-hidden="true"
            />
          </SelectIcon>
        </SelectTrigger>

        <button
          v-if="props.clearable && selectedValue && !props.disabled"
          type="button"
          aria-label="清除"
          class=":uno: text-foreground-muted rounded-sm flex size-5 transition-colors items-center right-2 top-1/2 justify-center absolute z-10 hover:text-foreground focus-visible:outline-hidden hover:bg-surface-hover focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-inset -translate-y-1/2"
          @pointerdown.stop.prevent
          @click.stop="clearSelection"
        >
          <MingcuteCloseLine class=":uno: size-3.5" />
        </button>
      </div>

      <SelectPortal>
        <!-- Re-key on provider change so Reka re-registers selected items for its scroll buttons. -->
        <SelectContent
          :key="providerFilter ?? ''"
          position="popper"
          align="start"
          :side-offset="4"
          :collision-padding="8"
          :body-lock="false"
          :disable-outside-pointer-events="false"
          class=":uno: ai-model-selector__content"
          :style="{
            width: 'min(max(var(--reka-select-trigger-width), 30rem), 32rem, calc(100vw - 1rem))',
            maxHeight: 'min(26rem, var(--reka-select-content-available-height))',
          }"
        >
          <div class=":uno: p-1 border-b border-gray-100">
            <div
              class=":uno: px-2 border border-gray-200 rounded-base bg-gray-50 flex gap-1.5 h-8 items-center"
            >
              <MingcuteSearchLine class=":uno: text-gray-500 flex-none size-4" aria-hidden="true" />
              <input
                ref="searchInput"
                v-model="keyword"
                type="text"
                autocomplete="off"
                :placeholder="props.searchPlaceholder"
                :disabled="props.disabled"
                class=":uno: text-base text-gray-800 outline-none border-none flex-1 h-full min-w-0 placeholder:text-sm placeholder:text-gray-500 !p-0 !bg-transparent"
                @keydown="handleSearchKeydown"
              />
              <button
                v-if="keyword"
                type="button"
                class=":uno: text-gray-500 rounded flex flex-none size-5 items-center justify-center hover:text-gray-700 hover:bg-gray-100"
                aria-label="清空"
                @click="keyword = ''"
              >
                <MingcuteCloseLine class=":uno: size-3.5" />
              </button>
            </div>
          </div>

          <VLoading v-if="isLoading" />

          <div
            v-else-if="!providerGroups.length"
            class=":uno: text-[13px] text-gray-500 px-3 py-5 text-center"
          >
            {{ emptyText }}
          </div>

          <div v-else class=":uno: flex flex-1 min-h-0">
            <nav
              ref="providerRail"
              class=":uno: ai-model-selector__rail p-1.5 border-r border-gray-100 flex flex-none flex-col gap-1 w-11 items-center overflow-y-auto"
              aria-label="按供应商筛选"
            >
              <button
                type="button"
                class=":uno: text-gray-500 rounded-lg flex flex-none size-8 cursor-pointer transition-colors items-center justify-center hover:text-gray-900 focus-visible:outline-none hover:bg-gray-100 focus-visible:ring-2 focus-visible:ring-blue-500/40"
                :class="
                  providerFilter === null
                    ? ':uno: bg-gray-100 text-gray-900 shadow-[inset_0_0_0_1px_var(--ui-color-border)]'
                    : ''
                "
                :aria-pressed="providerFilter === null"
                aria-label="全部供应商"
                v-tooltip="'全部供应商'"
                @click="selectProviderFilter(null)"
                @keydown="handleProviderRailKeydown($event, 0)"
              >
                <MingcuteGrid2Line class=":uno: size-4" aria-hidden="true" />
              </button>

              <span class=":uno: my-0.5 bg-gray-200 flex-none h-px w-6" aria-hidden="true" />

              <button
                v-for="(group, index) in providerGroups"
                :key="group.key"
                type="button"
                class=":uno: text-gray-500 rounded-lg flex flex-none size-8 cursor-pointer transition-colors items-center justify-center hover:text-gray-900 focus-visible:outline-none hover:bg-gray-100 focus-visible:ring-2 focus-visible:ring-blue-500/40"
                :class="
                  providerFilter === group.key
                    ? ':uno: bg-gray-100 text-gray-900 shadow-[inset_0_0_0_1px_var(--ui-color-border)]'
                    : ''
                "
                :aria-pressed="providerFilter === group.key"
                :aria-label="group.label"
                v-tooltip="group.label"
                @click="selectProviderFilter(group.key)"
                @keydown="handleProviderRailKeydown($event, index + 1)"
              >
                <img
                  v-if="group.models[0]?.provider?.iconUrl"
                  :src="group.models[0].provider.iconUrl"
                  class=":uno: size-4 object-contain"
                  alt=""
                />
                <RiBrainLine v-else class=":uno: size-4" aria-hidden="true" />
              </button>
            </nav>

            <div class=":uno: flex flex-1 flex-col min-h-0 min-w-0">
              <SelectScrollUpButton
                class=":uno: text-gray-500 border-b border-gray-100 bg-gray-50/80 flex h-5 cursor-default items-center justify-center"
              >
                <MingcuteDownLine class=":uno: size-4 rotate-180" aria-hidden="true" />
              </SelectScrollUpButton>

              <SelectViewport class=":uno: pb-1 min-h-0">
                <div
                  v-if="!hasModels"
                  class=":uno: text-[13px] text-gray-500 px-3 py-5 text-center"
                >
                  {{ emptyText }}
                </div>

                <template v-else>
                  <SelectGroup v-for="group in groups" :key="group.key">
                    <SelectLabel
                      class=":uno: px-3 py-2 border-b border-gray-100 bg-gray-50/95 flex gap-2 select-none items-center top-0 sticky z-10"
                    >
                      <img
                        v-if="group.models[0]?.provider?.iconUrl"
                        :src="group.models[0].provider.iconUrl"
                        class=":uno: rounded-sm flex-none size-4 object-contain"
                        alt=""
                      />
                      <RiBrainLine
                        v-else
                        class=":uno: text-gray-400 flex-none size-4"
                        aria-hidden="true"
                      />
                      <span class=":uno: text-xs text-gray-700 font-medium">
                        {{ group.label }}
                      </span>
                    </SelectLabel>

                    <div class=":uno: py-1.5">
                      <AiModelSelectOption
                        v-for="model in group.models"
                        :key="model.name"
                        :model="model"
                        :selected="model.name === selectedValue"
                        :required-features="requiredFeatures"
                        @select="rememberSelection"
                      />
                    </div>
                  </SelectGroup>
                </template>
              </SelectViewport>

              <SelectScrollDownButton
                class=":uno: text-gray-500 border-t border-gray-100 bg-gray-50/80 flex h-5 cursor-default items-center justify-center"
              >
                <MingcuteDownLine class=":uno: size-4" aria-hidden="true" />
              </SelectScrollDownButton>
            </div>
          </div>

          <div class=":uno: p-1 border-t border-gray-100">
            <RouterLink
              :to="{ name: AI_FOUNDATION_ROUTE_NAMES.MODELS }"
              class=":uno: text-[13px] text-gray-600 px-2 py-1.5 rounded-md flex gap-1.5 select-none transition-colors items-center hover:text-gray-900 hover:bg-gray-100"
              @click="isOpen = false"
            >
              <MingcuteSettings3Line class=":uno: flex-none size-4" aria-hidden="true" />
              管理模型
            </RouterLink>
          </div>
        </SelectContent>
      </SelectPortal>
    </SelectRoot>

    <p v-if="props.help" :id="helpId" class=":uno: text-xs text-foreground-muted mt-2">
      {{ props.help }}
    </p>
  </div>
</template>

<style scoped>
@layer halo-plugins.ai-foundation {
:global(.ai-model-selector__content) {
  z-index: 9999;
  overflow: hidden;
  border: 1px solid var(--ui-color-border);
  border-radius: var(--ui-radius);
  background-color: var(--ui-color-surface-elevated);
  box-shadow: var(--ui-shadow-lg);
}

.ai-model-selector__rail {
  scrollbar-width: none;
}

.ai-model-selector__rail::-webkit-scrollbar {
  display: none;
}
}
</style>
