<script setup lang="ts">
import { useProviderQueryState } from '@/composables/use-provider-state'
import { useProvidersFetch } from '@/composables/use-providers-fetch'
import { IconAddCircle, VButton, VCard, VEmpty, VLoading } from '@halo-dev/components'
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
    if (!value) {
      return
    }
    if (!value.length) {
      selectedProvider.value = undefined
      return
    }
    if (!selectedProvider.value || !value.find((p) => p.metadata.name === selectedProvider.value)) {
      selectedProvider.value = value[0].metadata.name
    }
  },
  { immediate: true },
)
</script>

<template>
  <VCard
    flush
    class=":uno: h-full min-h-0 sm:h-auto"
    :body-class="['flex', 'flex-1', 'min-h-0', 'flex-col']"
  >
    <template #header>
      <div class=":uno: px-4 py-3 flex gap-3 w-full items-center justify-between">
        <div>
          <div class=":uno: text-sm text-gray-950 font-semibold">供应商</div>
          <div class=":uno: text-xs text-gray-500 mt-0.5">已接入 {{ providerCount }} 个</div>
        </div>
        <VButton variant="ghost" size="sm" label="接入供应商" @click="creationModalVisible = true">
          <template #icon>
            <IconAddCircle class=":uno: size-4" />
          </template>
        </VButton>
      </div>
    </template>

    <div class=":uno: bg-surface-subtle flex flex-1 flex-col min-h-0">
      <VLoading v-if="isLoading" />

      <div
        v-else-if="providerCount === 0"
        class=":uno: p-4 flex flex-1 items-center justify-center"
      >
        <VEmpty title="暂无供应商" message="接入供应商后即可添加模型" />
      </div>

      <div v-else class=":uno: p-2 flex flex-1 flex-col gap-2 min-h-0 overflow-auto">
        <ProviderListItem
          :is-selected="selectedProvider === provider.metadata.name"
          v-for="provider in providers"
          :key="provider.metadata.name"
          :provider="provider"
          @click="selectedProvider = provider.metadata.name"
        />
      </div>
    </div>
  </VCard>

  <ProviderCreationModal v-if="creationModalVisible" @close="creationModalVisible = false" />
</template>
