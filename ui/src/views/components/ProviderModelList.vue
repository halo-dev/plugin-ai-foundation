<script lang="ts" setup>
import type { AiProvider } from '@/api/generated'
import { useDefaultModelSlotsFetch } from '@/composables/use-default-model-slots-fetch'
import { useModelBatchActions } from '@/composables/use-model-batch-actions'
import { useModelsFetch } from '@/composables/use-models-fetch'
import {
  IconAddCircle,
  VButton,
  VCard,
  VDropdown,
  VDropdownItem,
  VEmpty,
  VEntityContainer,
  VListToolbar,
  VLoading,
  VSpace,
} from '@halo-dev/components'
import { useFuse } from '@vueuse/integrations/useFuse'
import { computed, shallowRef } from 'vue'
import ModelCreationModal from './ModelCreationModal.vue'
import ProviderModelListItem from './ProviderModelListItem.vue'
import ProviderModelsDiscoveryModal from './ProviderModelsDiscoveryModal.vue'

const props = defineProps<{
  provider: AiProvider
}>()

const providerName = computed(() => props.provider.metadata.name)

const { data: models, isLoading } = useModelsFetch({
  providerName,
})
const { data: defaultSlots } = useDefaultModelSlotsFetch()

const keyword = shallowRef('')
const allModels = computed(() => models.value || [])

const { results } = useFuse(keyword, allModels, {
  fuseOptions: {
    keys: ['spec.displayName', 'spec.modelId', 'metadata.name'],
    threshold: 0.3,
  },
})

const filteredModels = computed(() => {
  if (!keyword.value) {
    return allModels.value
  }
  return results.value.map((r) => r.item)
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

const modelCount = computed(() => allModels.value.length)
const discoveryModalVisible = shallowRef(false)
const creationModalVisible = shallowRef(false)
</script>
<template>
  <VCard :body-class="['!p-0']">
    <template #header>
      <div class=":uno: px-4 py-3 flex flex-col gap-3 w-full">
        <div class=":uno: flex flex-col gap-3 w-full sm:flex-row sm:items-center">
          <div class=":uno: flex-1 min-w-0">
            <div class=":uno: text-sm text-gray-950 font-semibold">模型列表</div>
            <div class=":uno: text-xs text-gray-500 mt-0.5">
              当前供应商下共 {{ modelCount }} 个模型
              <template v-if="keyword"> · 找到 {{ filteredModels.length }} 个</template>
            </div>
          </div>
          <VSpace>
            <VButton size="sm" @click="discoveryModalVisible = true"> 发现 / 同步模型 </VButton>
            <VDropdown>
              <VButton color="neutral" variant="solid" size="sm">
                <template #icon>
                  <IconAddCircle />
                </template>
                添加模型
              </VButton>
              <template #popper>
                <VDropdownItem @click="discoveryModalVisible = true">
                  从供应商发现 / 同步
                </VDropdownItem>
                <VDropdownItem @click="creationModalVisible = true">手动添加</VDropdownItem>
              </template>
            </VDropdown>
          </VSpace>
        </div>

        <div v-if="modelCount > 0" class=":uno: pt-2 border-t border-gray-100">
          <VListToolbar
            selectable
            :selected-count="selectedCount"
            :item-count="filteredModels.length"
            :refreshable="false"
            @select-all-change="toggleAllVisible"
            @clear-selection="clearSelection"
          >
            <template #batchActions>
              <VSpace>
                <VButton size="sm" :loading="isOperating" @click="handleBatchEnable">
                  批量启用
                </VButton>
                <VButton size="sm" :loading="isOperating" @click="handleBatchDisable">
                  批量禁用
                </VButton>
                <VButton
                  size="sm"
                  color="danger"
                  variant="outline"
                  :loading="isOperating"
                  @click="handleBatchDelete"
                >
                  批量删除
                </VButton>
              </VSpace>
            </template>
            <template #search>
              <SearchInput v-model="keyword" sync placeholder="筛选当前供应商下的模型..." />
            </template>
          </VListToolbar>
        </div>
      </div>
    </template>

    <VLoading v-if="isLoading" />

    <VEmpty
      v-else-if="modelCount === 0"
      title="暂无模型"
      message="你可以从供应商发现并同步或者手动添加模型"
    >
      <template #actions>
        <div class=":uno: flex flex-wrap gap-2 justify-center">
          <VButton color="neutral" variant="solid" @click="discoveryModalVisible = true">
            从供应商发现 / 同步
          </VButton>
          <VButton @click="creationModalVisible = true">手动添加</VButton>
        </div>
      </template>
    </VEmpty>

    <VEmpty v-else-if="filteredModels.length === 0" title="无匹配结果" message="未找到匹配的模型" />

    <VEntityContainer v-else>
      <ProviderModelListItem
        v-for="model in filteredModels"
        :key="model.metadata.name"
        :model="model"
        selectable
        :selected="isSelected(model.metadata.name)"
        @toggle-select="toggleSelection"
      />
    </VEntityContainer>
  </VCard>

  <ProviderModelsDiscoveryModal
    v-if="provider && discoveryModalVisible"
    :provider="provider"
    @close="discoveryModalVisible = false"
  />

  <ModelCreationModal
    v-if="provider && creationModalVisible"
    :provider="provider"
    @close="creationModalVisible = false"
  />
</template>
