<script setup lang="ts">
import { aiConsoleApiClient } from '@/api'
import { AiProviderStatusPhaseEnum } from '@/api/generated'
import { useProviderQueryState } from '@/composables/use-provider-state'
import { useProviderType } from '@/composables/use-provider-types-fetch'
import { QK_PROVIDER, QK_PROVIDERS, reloadProviderQueries } from '@/composables/use-providers-fetch'
import {
  Dialog,
  Toast,
  VButton,
  VCard,
  VEmpty,
  VLoading,
  VStatusDot,
  type StatusDotColor,
} from '@halo-dev/components'
import { utils } from '@halo-dev/ui-shared'
import { useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import { computed, shallowRef } from 'vue'
import MingcuteDelete2Line from '~icons/mingcute/delete-2-line'
import MingcuteEdit3Line from '~icons/mingcute/edit-3-line'
import MingcuteRadar2Line from '~icons/mingcute/radar-2-line'
import ProviderEditingModal from './components/ProviderEditingModal.vue'
import ProviderEnableSwitch from './components/ProviderEnableSwitch.vue'
import ProviderModelList from './components/ProviderModelList.vue'

const queryClient = useQueryClient()

const { selectedProvider } = useProviderQueryState()

const { data: provider, isLoading } = useQuery({
  queryKey: [QK_PROVIDER, selectedProvider],
  queryFn: async () => {
    if (!selectedProvider.value) {
      return null
    }

    const { data } = await aiConsoleApiClient.provider.getProvider({
      name: selectedProvider.value,
    })
    return data
  },
})

const providerType = useProviderType(provider)

const editingModalVisible = shallowRef(false)

function handleDelete() {
  Dialog.warning({
    title: '删除供应商',
    description: '确定要删除该供应商吗？',
    confirmType: 'danger',
    onConfirm: async () => {
      if (!provider.value) {
        Toast.error('供应商不存在')
        return
      }

      await aiConsoleApiClient.provider.deleteProvider({
        name: provider.value?.metadata.name,
      })

      Toast.success('供应商删除成功')
      queryClient.invalidateQueries({ queryKey: [QK_PROVIDERS] })
    },
  })
}

const STATUS_DOT_MAP: Record<AiProviderStatusPhaseEnum, { label: string; color: StatusDotColor }> =
  {
    [AiProviderStatusPhaseEnum.Unknown]: {
      label: '未知',
      color: 'neutral',
    },
    [AiProviderStatusPhaseEnum.Ok]: {
      label: '正常',
      color: 'success',
    },
    [AiProviderStatusPhaseEnum.Error]: {
      label: '异常',
      color: 'danger',
    },
  }

const statusDot = computed(() => {
  return STATUS_DOT_MAP[provider.value?.status?.phase || AiProviderStatusPhaseEnum.Unknown]
})

const lastCheckedAtText = computed(() => {
  return provider.value?.status?.lastCheckedAt
    ? utils.date.format(provider.value.status.lastCheckedAt, 'YYYY-MM-DD HH:mm:ss')
    : '从未检查'
})

const baseUrlText = computed(() => {
  return (
    provider.value?.spec.baseUrl ||
    providerType.value?.defaultBaseUrl ||
    (providerType.value?.requiresBaseUrl ? '未配置' : '使用内置默认地址')
  )
})

const proxyText = computed(() => {
  const proxyHost = provider.value?.spec.proxyHost
  const proxyPort = provider.value?.spec.proxyPort
  if (!proxyHost) {
    return '未配置'
  }
  return proxyPort ? `${proxyHost}:${proxyPort}` : proxyHost
})

const credentialStatusText = computed(() => {
  return provider.value?.spec.apiKeySecretName ? '已配置' : '未配置'
})

const testConnectivityMutation = useMutation({
  mutationFn: async () => {
    if (!selectedProvider.value) {
      return
    }

    return await aiConsoleApiClient.provider.testProviderConnectivity({
      name: selectedProvider.value,
    })
  },
  onSuccess: () => {
    reloadProviderQueries(queryClient, selectedProvider)
  },
  onError: (error) => {
    Toast.error('连通性检查失败: ' + (error as Error).message)
  },
})
</script>

<template>
  <VLoading v-if="isLoading" />
  <VEmpty v-else-if="!provider" title="未选择供应商" message="请从左侧选择一个供应商" />
  <div v-else class=":uno: space-y-4">
    <VCard :body-class="['!p-0']">
      <template #header>
        <div class=":uno: px-4 py-3 flex flex-col gap-3 w-full xl:flex-row xl:items-center">
          <div class=":uno: flex-1 min-w-0">
            <div class=":uno: flex flex-wrap gap-2 min-w-0 items-center">
              <img :src="providerType?.iconUrl ?? undefined" class=":uno: flex-none size-5" />
              <h2 class=":uno: text-base text-gray-950 font-semibold min-w-0 truncate">
                {{ provider.spec.displayName }}
              </h2>
            </div>
            <div class=":uno: text-xs text-gray-500 truncate">
              {{ providerType?.displayName || provider.spec.providerType }} /
              {{ provider.metadata.name }}
            </div>
          </div>
          <div class=":uno: flex flex-wrap gap-2 items-center xl:justify-end">
            <ProviderEnableSwitch :provider="provider" />
            <VButton
              size="sm"
              :loading="testConnectivityMutation.isPending.value"
              @click="testConnectivityMutation.mutate()"
            >
              <template #icon>
                <MingcuteRadar2Line />
              </template>
              检查连通性
            </VButton>
            <VButton size="sm" @click="editingModalVisible = true">
              <template #icon>
                <MingcuteEdit3Line />
              </template>
              编辑
            </VButton>
            <VButton color="danger" variant="ghost" size="sm" @click="handleDelete">
              <template #icon>
                <MingcuteDelete2Line />
              </template>
              删除
            </VButton>
          </div>
        </div>
      </template>

      <div class=":uno: divide-gray-100 divide-y">
        <div class=":uno: px-4 py-4 gap-4 grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4">
          <div class=":uno: min-w-0 space-y-1">
            <div class=":uno: text-xs text-gray-500 font-medium">状态</div>
            <div>
              <VStatusDot
                v-if="testConnectivityMutation.isPending.value"
                color="warning"
                text="检查中..."
                animate
              />
              <VStatusDot v-else :color="statusDot.color" :text="statusDot.label" />
            </div>
          </div>
          <div class=":uno: min-w-0 space-y-1">
            <div class=":uno: text-xs text-gray-500 font-medium">上次检查</div>
            <div class=":uno: text-sm text-gray-950 font-semibold truncate">
              {{ lastCheckedAtText }}
            </div>
          </div>
          <div class=":uno: min-w-0 space-y-1">
            <div class=":uno: text-xs text-gray-500 font-medium">凭据状态</div>
            <div class=":uno: text-sm text-gray-950 font-semibold break-all">
              {{ credentialStatusText }}
            </div>
          </div>
          <div class=":uno: min-w-0 space-y-1">
            <div class=":uno: text-xs text-gray-500 font-medium">代理</div>
            <div class=":uno: text-sm text-gray-950 font-semibold break-all">
              {{ proxyText }}
            </div>
          </div>
        </div>

        <div class=":uno: px-4 py-4 gap-4 grid grid-cols-1 lg:grid-cols-[12rem_1fr]">
          <div class=":uno: text-xs text-gray-500 font-medium">Base URL</div>
          <div class=":uno: text-xs text-gray-700 font-mono min-w-0 break-all">
            {{ baseUrlText }}
          </div>
        </div>

        <div
          v-if="provider.status?.message"
          class=":uno: px-4 py-4 gap-4 grid grid-cols-1 lg:grid-cols-[12rem_1fr]"
        >
          <div class=":uno: text-xs text-gray-500 font-medium">状态信息</div>
          <div class=":uno: min-w-0">
            <VStatusDot :color="statusDot.color" :text="provider.status.message" />
          </div>
        </div>
      </div>
    </VCard>

    <ProviderModelList v-if="provider" :provider="provider" />
  </div>

  <ProviderEditingModal
    v-if="provider && editingModalVisible"
    :provider="provider"
    @close="editingModalVisible = false"
  />
</template>
