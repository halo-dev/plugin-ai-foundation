import { aiConsoleApiClient } from '@/api'
import type { AiModel, DefaultModelSlots } from '@/api/generated'
import { ModelBatchActionRequestActionEnum } from '@/api/generated'
import { QK_DEFAULT_MODEL_SLOTS } from '@/composables/use-default-model-slots-fetch'
import { QK_MODEL_OPTIONS } from '@/composables/use-model-options-fetch'
import { QK_MODEL_PARAMETERS, QK_MODEL_PARAMETER_SOURCE } from '@/composables/use-model-parameters'
import { QK_DISCOVERED_MODELS, QK_MODELS } from '@/composables/use-models-fetch'
import {
  formatDefaultSlotLabel,
  formatDetailToastMessage,
  referencedDefaultSlotsForModel,
  summarizeBatchResponse,
} from '@/utils/model-sync'
import { Dialog, Toast } from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, shallowRef, watch, type Ref } from 'vue'

export function useModelBatchActions(
  visibleModels: Ref<AiModel[]>,
  defaultSlots?: Ref<DefaultModelSlots | undefined>,
) {
  const queryClient = useQueryClient()
  const selectedNames = ref<Set<string>>(new Set())
  const isOperating = shallowRef(false)

  watch(
    visibleModels,
    (items) => {
      const available = new Set(items.map((item) => item.metadata.name).filter(Boolean))
      const next = new Set([...selectedNames.value].filter((name) => available.has(name)))
      if (next.size !== selectedNames.value.size) {
        selectedNames.value = next
      }
    },
    { immediate: true },
  )

  const selectedCount = computed(() => selectedNames.value.size)

  const allVisibleSelected = computed(
    () =>
      visibleModels.value.length > 0 &&
      visibleModels.value.every((item) => selectedNames.value.has(item.metadata.name)),
  )

  const someVisibleSelected = computed(() => selectedCount.value > 0 && !allVisibleSelected.value)

  function isSelected(name: string) {
    return selectedNames.value.has(name)
  }

  function toggleSelection(name: string) {
    const next = new Set(selectedNames.value)
    if (next.has(name)) {
      next.delete(name)
    } else {
      next.add(name)
    }
    selectedNames.value = next
  }

  function toggleAllVisible(checked?: boolean) {
    const shouldSelect = typeof checked === 'boolean' ? checked : !allVisibleSelected.value
    const next = new Set(selectedNames.value)
    if (!shouldSelect) {
      visibleModels.value.forEach((item) => next.delete(item.metadata.name))
    } else {
      visibleModels.value.forEach((item) => {
        if (item.metadata.name) {
          next.add(item.metadata.name)
        }
      })
    }
    selectedNames.value = next
  }

  function clearSelection() {
    selectedNames.value = new Set()
  }

  function invalidateModelQueries() {
    queryClient.invalidateQueries({ queryKey: [QK_MODELS] })
    queryClient.invalidateQueries({ queryKey: [QK_MODEL_OPTIONS] })
    queryClient.invalidateQueries({ queryKey: [QK_DEFAULT_MODEL_SLOTS] })
    queryClient.invalidateQueries({ queryKey: [QK_MODEL_PARAMETERS] })
    queryClient.invalidateQueries({ queryKey: [QK_MODEL_PARAMETER_SOURCE] })
    queryClient.invalidateQueries({ queryKey: [QK_DISCOVERED_MODELS] })
  }

  async function runBatch(action: ModelBatchActionRequestActionEnum) {
    const names = [...selectedNames.value]
    if (names.length === 0 || isOperating.value) return

    isOperating.value = true
    try {
      const { data } = await aiConsoleApiClient.model.batchOperateModels({
        modelBatchActionRequest: {
          action,
          names,
        },
      })
      const summary = summarizeBatchResponse(action, data)
      if (summary.hasFailures) {
        Toast.warning(formatDetailToastMessage(summary.summaryText, summary.detailLines))
      } else {
        Toast.success(summary.summaryText)
      }
      if (summary.succeeded > 0) {
        invalidateModelQueries()
      }
      const failedNames = new Set((data.failed || []).map((item) => item.name).filter(Boolean))
      selectedNames.value = new Set(
        [...selectedNames.value].filter((name) => failedNames.has(name)),
      )
    } catch (error) {
      Toast.error('批量操作失败: ' + (error as Error).message)
    } finally {
      isOperating.value = false
    }
  }

  function handleBatchEnable() {
    void runBatch(ModelBatchActionRequestActionEnum.Enable)
  }

  function handleBatchDisable() {
    const names = [...selectedNames.value]
    if (names.length === 0 || isOperating.value) return
    const referenced = referencedModelWarnings(names)
    if (referenced.length > 0) {
      Dialog.warning({
        title: '批量禁用模型',
        description: `确定要禁用已选的 ${names.length} 个模型吗？其中以下模型正被默认模型引用：${referenced.join('；')}。`,
        confirmText: '确认禁用',
        onConfirm: async () => {
          await runBatch(ModelBatchActionRequestActionEnum.Disable)
        },
      })
      return
    }
    void runBatch(ModelBatchActionRequestActionEnum.Disable)
  }

  function handleBatchDelete() {
    const names = [...selectedNames.value]
    if (names.length === 0 || isOperating.value) return
    const referenced = referencedModelWarnings(names)
    const refWarning =
      referenced.length > 0 ? `注意：其中以下模型正被默认模型引用：${referenced.join('；')}。` : ''
    Dialog.warning({
      title: '批量删除模型',
      description: `确定要删除已选的 ${names.length} 个模型吗？删除后调用方将无法继续使用这些模型。${refWarning}`,
      confirmType: 'danger',
      confirmText: '确认删除',
      onConfirm: async () => {
        await runBatch(ModelBatchActionRequestActionEnum.Delete)
      },
    })
  }

  function referencedModelWarnings(names: string[]) {
    if (!defaultSlots?.value) return []
    const modelsByName = new Map(visibleModels.value.map((item) => [item.metadata.name, item]))
    const warnings: string[] = []
    for (const name of names) {
      const slots = referencedDefaultSlotsForModel(name, defaultSlots.value)
      if (slots.length > 0) {
        const displayName = modelsByName.get(name)?.spec.displayName || name
        warnings.push(`${displayName}（${slots.map(formatDefaultSlotLabel).join('、')}）`)
      }
    }
    return warnings
  }

  return {
    selectedNames,
    selectedCount,
    allVisibleSelected,
    someVisibleSelected,
    isOperating,
    isSelected,
    toggleSelection,
    toggleAllVisible,
    clearSelection,
    handleBatchEnable,
    handleBatchDisable,
    handleBatchDelete,
  }
}
