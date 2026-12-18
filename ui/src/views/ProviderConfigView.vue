<script setup lang="ts">
import ProviderDetail from './ProviderDetail.vue'
import ProviderList from './components/ProviderList.vue'
</script>

<template>
  <div class=":uno: gap-3 grid grid-cols-1 h-full min-h-0 sm:grid-cols-[20rem_minmax(0,1fr)]">
    <div class=":uno: p-px h-72 min-h-0 sm:h-auto">
      <ProviderList />
    </div>

    <div class=":uno: p-px min-h-0 min-w-0 overflow-auto">
      <ProviderDetail />
    </div>
  </div>
</template>
