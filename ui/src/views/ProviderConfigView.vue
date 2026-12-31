<script setup lang="ts">
import { useProviderQueryState } from '@/composables/use-provider-state'
import { watch } from 'vue'
import ProviderDetail from './ProviderDetail.vue'
import ProviderList from './components/ProviderList.vue'

const { selectedProvider } = useProviderQueryState()

watch(selectedProvider, () => {
  window.scrollTo({ top: 0 })
})
</script>

<template>
  <div class=":uno: gap-3 grid grid-cols-1 items-start sm:grid-cols-[20rem_minmax(0,1fr)]">
    <div
      class=":uno: flex flex-col h-72 min-h-0 sm:h-auto sm:max-h-[calc(100dvh-2rem)] sm:top-4 sm:sticky"
    >
      <ProviderList />
    </div>

    <div class=":uno: min-w-0">
      <ProviderDetail />
    </div>
  </div>
</template>
