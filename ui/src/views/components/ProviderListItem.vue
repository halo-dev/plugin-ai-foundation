<script lang="ts" setup>
import { AiProviderStatusPhaseEnum, type AiProvider } from '@/api/generated'
import { useProviderType } from '@/composables/use-provider-types-fetch'
import { VAvatar, VStatusDot, type StatusDotColor } from '@halo-dev/components'
import { computed, toRefs } from 'vue'

const props = defineProps<{
  provider: AiProvider
  isSelected: boolean
}>()

const { provider } = toRefs(props)

const providerType = useProviderType(provider)

const statusColor = computed<StatusDotColor>(() => {
  if (props.provider.metadata.deletionTimestamp) {
    return 'warning'
  }
  switch (props.provider.status?.phase) {
    case AiProviderStatusPhaseEnum.Ok:
      return 'success'
    case AiProviderStatusPhaseEnum.Error:
      return 'danger'
    default:
      return 'neutral'
  }
})
</script>
<template>
  <button
    type="button"
    class=":uno: p-3 text-left border rounded-base flex gap-3 w-full cursor-pointer transition-colors items-center"
    :class="{
      ':uno: border-blue-200 bg-blue-50 shadow-sm ring-1 ring-blue-100': isSelected,
      ':uno: border-transparent bg-white hover:border-gray-200 hover:bg-gray-50': !isSelected,
    }"
    :aria-pressed="isSelected"
  >
    <VAvatar class=":uno: flex-none" :src="providerType?.iconUrl ?? undefined" circle size="xs" />
    <div class=":uno: flex-1 min-w-0">
      <div class=":uno: flex gap-1.5 min-w-0 items-center">
        <span class=":uno: text-sm text-gray-950 font-semibold min-w-0 truncate">
          {{ provider.spec.displayName }}
        </span>
        <span
          v-if="!provider.spec.enabled"
          class=":uno: text-xs text-gray-500 font-medium px-1.5 py-0.5 rounded-md bg-gray-100 flex-none"
        >
          已禁用
        </span>
      </div>
      <div class=":uno: text-xs text-gray-500 mt-1 flex gap-1.5 min-w-0 items-center">
        <span class=":uno: truncate">{{
          providerType?.displayName || provider.spec.providerType
        }}</span>
        <span class=":uno: text-gray-300">/</span>
        <span class=":uno: truncate">{{ provider.metadata.name }}</span>
      </div>
    </div>
    <div class=":uno: flex-none">
      <VStatusDot :color="statusColor" :animate="!!provider.metadata.deletionTimestamp" />
    </div>
  </button>
</template>
