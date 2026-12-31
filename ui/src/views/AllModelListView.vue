<script lang="ts" setup>
import { useDefaultModelSlotsFetch } from '@/composables/use-default-model-slots-fetch'
import { useModelBatchActions } from '@/composables/use-model-batch-actions'
import { useModelsFetch } from '@/composables/use-models-fetch'
import { AI_FOUNDATION_ROUTE_NAMES } from '@/routes'
import { MODEL_FEATURE_OPTIONS, MODEL_TYPE_OPTIONS } from '@/types'
import {
  IconCheck,
  IconDeleteBin,
  IconForbidLine,
  VButton,
  VCard,
  VEmpty,
  VEntityContainer,
  VFilterDropdown,
  VListToolbar,
  VLoading,
  VSpace,
} from '@halo-dev/components'
import { useFuse } from '@vueuse/integrations/useFuse'
import { useRouteQuery } from '@vueuse/router'
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import AllModelListItem from './components/AllModelListItem.vue'

const { data, isLoading, isFetching, refetch } = useModelsFetch({})
const { data: defaultSlots } = useDefaultModelSlotsFetch()
const router = useRouter()

const keyword = useRouteQuery<string>('keyword', '')
const modelTypeFilter = useRouteQuery<string | undefined>('modelType')
const featureFilter = useRouteQuery<string | undefined>('feature')

const allModels = computed(() => data.value || [])

const { results } = useFuse(keyword, allModels, {
  fuseOptions: {
    keys: ['spec.displayName', 'spec.modelId', 'spec.providerName'],
    threshold: 0.3,
  },
})

const keywordModels = computed(() => {
  if (!keyword.value) {
    return allModels.value
  }
  return results.value.map((r) => r.item)
})

const filteredModels = computed(() => {
  return keywordModels.value.filter((model) => {
    if (modelTypeFilter.value && model.spec.modelType !== modelTypeFilter.value) {
      return false
    }
    if (
      featureFilter.value &&
      !(model.spec.features || []).some((item) => item === featureFilter.value)
    ) {
      return false
    }
    return true
  })
})

const {
  selectedCount,
  isOperating,
  isSelected,
  toggleSelection,
  toggleAllVisible,
  clearSelection,
  handleBatchEnable,
  handleBatchDisable,
  handleBatchDelete,
} = useModelBatchActions(filteredModels, defaultSlots)

const hasFilters = computed(() => !!(modelTypeFilter.value || featureFilter.value))

const resultText = computed(() => {
  return keyword.value || hasFilters.value
    ? `找到 ${filteredModels.value.length} 个模型`
    : `共 ${allModels.value.length} 个模型`
})

function handleClearFilters() {
  modelTypeFilter.value = undefined
  featureFilter.value = undefined
}

function openProviderConfig() {
  void router.push({
    name: AI_FOUNDATION_ROUTE_NAMES.PROVIDERS,
  })
}
</script>
<template>
  <div>
    <VCard :body-class="['!p-0']">
      <template #header>
        <div class=":uno: px-4 py-3 w-full block">
          <div class=":uno: mb-3 flex flex-col gap-1 min-w-0">
            <div class=":uno: text-sm text-gray-950 font-semibold">模型列表</div>
            <div class=":uno: text-xs text-gray-500">{{ resultText }}</div>
          </div>
          <VListToolbar
            selectable
            :selected-count="selectedCount"
            :item-count="filteredModels.length"
            :refreshing="isFetching"
            batch-actions-placement="action-bar"
            @select-all-change="toggleAllVisible"
            @clear-selection="clearSelection"
            @clear-filters="handleClearFilters"
            @refresh="refetch()"
          >
            <template #batchActions>
              <VButton
                color="primary"
                variant="soft"
                :loading="isOperating"
                @click="handleBatchEnable"
              >
                <template #icon>
                  <IconCheck />
                </template>
                启用
              </VButton>
              <VButton variant="ghost" :loading="isOperating" @click="handleBatchDisable">
                <template #icon>
                  <IconForbidLine />
                </template>
                禁用
              </VButton>
              <VButton
                color="danger"
                variant="ghost"
                :loading="isOperating"
                @click="handleBatchDelete"
              >
                <template #icon>
                  <IconDeleteBin />
                </template>
                删除
              </VButton>
            </template>
            <template #search>
              <SearchInput sync v-model="keyword" />
            </template>
            <template #filters>
              <VFilterDropdown
                v-model="modelTypeFilter"
                label="类型"
                :options="[...MODEL_TYPE_OPTIONS]"
                show-clear-option
                clear-label="全部"
              />
              <VFilterDropdown
                v-model="featureFilter"
                label="特性"
                :options="[...MODEL_FEATURE_OPTIONS]"
                show-clear-option
                clear-label="全部"
              />
            </template>
          </VListToolbar>
        </div>
      </template>

      <VLoading v-if="isLoading" />

      <Transition v-else-if="!filteredModels.length" appear name="fade">
        <VEmpty message="暂无匹配结果" title="你可以尝试刷新，或者在配置选项卡中配置供应商">
          <template #actions>
            <VSpace>
              <VButton :loading="isFetching" @click="refetch()"> 刷新 </VButton>
              <VButton color="neutral" variant="solid" @click="openProviderConfig">
                配置模型
              </VButton>
            </VSpace>
          </template>
        </VEmpty>
      </Transition>

      <Transition v-else appear name="fade">
        <VEntityContainer>
          <AllModelListItem
            v-for="model in filteredModels"
            :key="model.metadata.name"
            :model="model"
            selectable
            :selected="isSelected(model.metadata.name)"
            @toggle-select="toggleSelection"
          />
        </VEntityContainer>
      </Transition>

      <template #footer>
        <div class=":uno: px-1 flex min-h-9 items-center">
          <span class=":uno: text-sm text-gray-500">{{ resultText }}</span>
        </div>
      </template>
    </VCard>
  </div>
</template>
