<script setup lang="ts">
import { useProviderQueryState } from '@/composables/use-provider-state'
import { useProvidersFetch } from '@/composables/use-providers-fetch'
import { IconAddCircle, VEmpty, VLoading } from '@halo-dev/components'
import { computed, shallowRef, watch } from 'vue'
import ProviderCreationModal from './ProviderCreationModal.vue'
import ProviderListItem from './ProviderListItem.vue'

const { data: providers, isLoading } = useProvidersFetch()

const { selectedProvider } = useProviderQueryState()

const creationModalVisible = shallowRef(false)
const providerCount = computed(() => providers.value?.length || 0)

watch(
  () => providers.value,
  (value) => {
    if (
      value?.length &&
      (!selectedProvider.value || !value.find((p) => p.metadata.name === selectedProvider.value))
    ) {
      selectedProvider.value = value[0].metadata.name
    }
  },
  { immediate: true },
)
</script>

<template>
  <div
    class=":uno: border border-gray-200 rounded-base bg-white flex flex-col h-full shadow-sm overflow-hidden"
  >
    <div class=":uno: px-4 py-3 border-b border-gray-100 flex-none">
      <div class=":uno: flex gap-3 items-center justify-between">
        <div>
          <div class=":uno: text-sm text-gray-950 font-semibold">供应商</div>
          <div class=":uno: text-xs text-gray-500 mt-0.5">已接入 {{ providerCount }} 个</div>
        </div>
        <button
          type="button"
          class=":uno: text-gray-500 rounded-md inline-flex h-8 w-8 items-center justify-center hover:text-gray-900 hover:bg-gray-100"
          v-tooltip="`接入供应商`"
          @click="creationModalVisible = true"
        >
          <IconAddCircle class=":uno: size-4" />
        </button>
      </div>
    </div>

    <div class=":uno: bg-gray-50/60 flex-1 shrink min-h-0">
      <VLoading v-if="isLoading" />

      <div
        v-else-if="providerCount === 0"
        class=":uno: p-4 flex h-full items-center justify-center"
      >
        <VEmpty title="暂无供应商" message="接入供应商后即可添加模型" />
      </div>

      <div v-else class=":uno: p-2 flex flex-col gap-2 h-full overflow-auto">
        <ProviderListItem
          :is-selected="selectedProvider === provider.metadata.name"
          v-for="provider in providers"
          :key="provider.metadata.name"
          :provider="provider"
          @click="selectedProvider = provider.metadata.name"
        />
      </div>
    </div>
  </div>

  <ProviderCreationModal v-if="creationModalVisible" @close="creationModalVisible = false" />
</template>
