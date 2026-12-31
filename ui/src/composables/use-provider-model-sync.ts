import { aiConsoleApiClient } from '@/api'
import type { MissingLocalModelItem, ModelParameterConstraints } from '@/api/generated'
import { QK_DEFAULT_MODEL_SLOTS } from '@/composables/use-default-model-slots-fetch'
import { QK_MODEL_OPTIONS } from '@/composables/use-model-options-fetch'
import { QK_MODEL_PARAMETERS, QK_MODEL_PARAMETER_SOURCE } from '@/composables/use-model-parameters'
import {
  QK_DISCOVERED_MODELS,
  QK_MODELS,
  type DiscoveredModel,
} from '@/composables/use-models-fetch'
import type { DiscoveredModelProfile } from '@/utils/model'
import {
  buildModelSyncPayload,
  defaultModelSyncSelected,
  formatDefaultSlotLabel,
  formatDetailToastMessage,
  matchesDiscoveredModelKeyword,
  matchesMissingModelKeyword,
  summarizeSyncResponse,
  updateOptionsForDraft,
  type DiscoverySyncTab,
  type MissingModelAction,
  type ModelSyncDraft,
  type ModelSyncUpdateOptions,
} from '@/utils/model-sync'
import { Dialog, Toast } from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, shallowRef, watch, type Ref } from 'vue'

export interface ProviderModelSyncContext {
  providerName: Ref<string>
  newModels: Ref<DiscoveredModel[]>
  changedModels: Ref<DiscoveredModel[]>
  disabledModels: Ref<DiscoveredModel[]>
  upToDateModels: Ref<DiscoveredModel[]>
  missingModels: Ref<MissingLocalModelItem[]>
  keyword: Ref<string>
  profileFor: (model: DiscoveredModel) => DiscoveredModelProfile
  manualConstraintsFor: (model: DiscoveredModel) => ModelParameterConstraints | undefined
  isLoading: Ref<boolean>
  refetchModels: () => Promise<unknown>
  onSyncCompleted: () => void
}

export function useProviderModelSync(ctx: ProviderModelSyncContext) {
  const queryClient = useQueryClient()

  const activeTab = shallowRef<DiscoverySyncTab>('new')
  const hasAutoSelectedTab = shallowRef(false)
  const drafts = ref<Record<string, ModelSyncDraft>>({})
  const missingActions = ref<Record<string, MissingModelAction>>({})
  const isSyncing = shallowRef(false)

  const tabs = computed(() => [
    {
      key: 'new' as const,
      label: '新增',
      count: ctx.newModels.value.filter((m) => matchesDiscoveredModelKeyword(m, ctx.keyword.value))
        .length,
    },
    {
      key: 'changed' as const,
      label: '有更新',
      count: ctx.changedModels.value.filter((m) =>
        matchesDiscoveredModelKeyword(m, ctx.keyword.value),
      ).length,
    },
    {
      key: 'disabled' as const,
      label: '已禁用',
      count: ctx.disabledModels.value.filter((m) =>
        matchesDiscoveredModelKeyword(m, ctx.keyword.value),
      ).length,
    },
    {
      key: 'upToDate' as const,
      label: '无变化',
      count: ctx.upToDateModels.value.filter((m) =>
        matchesDiscoveredModelKeyword(m, ctx.keyword.value),
      ).length,
    },
    {
      key: 'missing' as const,
      label: '远端未返回',
      count: ctx.missingModels.value.filter((item) =>
        matchesMissingModelKeyword(item, ctx.keyword.value),
      ).length,
    },
  ])

  watch(
    [ctx.newModels, ctx.changedModels, ctx.disabledModels, ctx.missingModels, ctx.isLoading],
    ([newItems, changedItems, disabledItems, missingItems, loading]) => {
      if (loading || hasAutoSelectedTab.value) return
      if (
        newItems.length === 0 &&
        changedItems.length === 0 &&
        disabledItems.length === 0 &&
        missingItems.length === 0
      ) {
        return
      }
      hasAutoSelectedTab.value = true
      if (newItems.length > 0) activeTab.value = 'new'
      else if (changedItems.length > 0) activeTab.value = 'changed'
      else if (disabledItems.length > 0) activeTab.value = 'disabled'
      else if (missingItems.length > 0) activeTab.value = 'missing'
      else activeTab.value = 'upToDate'
    },
    { immediate: true },
  )

  function patchDraft(modelId: string, patch: Partial<ModelSyncDraft>) {
    drafts.value = {
      ...drafts.value,
      [modelId]: { ...drafts.value[modelId], ...patch },
    }
  }

  function isSelected(model: DiscoveredModel): boolean {
    return (
      drafts.value[model.modelId]?.selected ??
      defaultModelSyncSelected(model, ctx.profileFor(model).adapterType)
    )
  }

  function setSelected(model: DiscoveredModel, selected: boolean) {
    patchDraft(model.modelId, { selected })
  }

  function toggleSelected(model: DiscoveredModel) {
    setSelected(model, !isSelected(model))
  }

  function setModelsSelected(models: DiscoveredModel[], selected: boolean) {
    const next = { ...drafts.value }
    for (const model of models) {
      next[model.modelId] = { ...next[model.modelId], selected }
    }
    drafts.value = next
  }

  function isAlsoSync(modelId: string): boolean {
    return Boolean(drafts.value[modelId]?.alsoSync)
  }

  function setAlsoSync(modelId: string, checked: boolean) {
    patchDraft(modelId, { alsoSync: checked })
  }

  const selectedNewCount = computed(() => ctx.newModels.value.filter(isSelected).length)
  const selectedUpdateCount = computed(() => ctx.changedModels.value.filter(isSelected).length)
  const selectedEnableCount = computed(() => ctx.disabledModels.value.filter(isSelected).length)
  const plannedDisableItems = computed(() =>
    ctx.missingModels.value.filter(
      (item) => item.name && missingActionFor(item.name) === 'disable',
    ),
  )
  const plannedDeleteItems = computed(() =>
    ctx.missingModels.value.filter((item) => item.name && missingActionFor(item.name) === 'delete'),
  )
  const totalPlannedActions = computed(
    () =>
      selectedNewCount.value +
      selectedUpdateCount.value +
      selectedEnableCount.value +
      plannedDisableItems.value.length +
      plannedDeleteItems.value.length,
  )
  const selectedCreatesNeedAdapter = computed(() =>
    ctx.newModels.value.some((model) => isSelected(model) && !ctx.profileFor(model).adapterType),
  )

  function updateOptionsFor(modelId: string): ModelSyncUpdateOptions {
    return updateOptionsForDraft(drafts.value[modelId])
  }

  function setUpdateOptions(modelId: string, options: ModelSyncUpdateOptions) {
    patchDraft(modelId, { updateOptions: options })
  }

  function missingActionFor(name?: string): MissingModelAction {
    if (!name) return 'ignore'
    return missingActions.value[name] || 'ignore'
  }

  function setMissingAction(name: string | undefined, action: MissingModelAction) {
    if (!name) return
    missingActions.value = { ...missingActions.value, [name]: action }
  }

  function disableNonManualUnreferencedMissing(items: MissingLocalModelItem[]) {
    const next = { ...missingActions.value }
    for (const item of items) {
      if (
        item.name &&
        !item.likelyManual &&
        (!item.referencedDefaultSlots || item.referencedDefaultSlots.length === 0)
      ) {
        next[item.name] = 'disable'
      }
    }
    missingActions.value = next
  }

  function ignoreAllMissing(items: MissingLocalModelItem[]) {
    const next = { ...missingActions.value }
    for (const item of items) {
      if (item.name) next[item.name] = 'ignore'
    }
    missingActions.value = next
  }

  function buildSyncPayload() {
    return buildModelSyncPayload({
      newModels: ctx.newModels.value,
      changedModels: ctx.changedModels.value,
      disabledModels: ctx.disabledModels.value,
      missingModels: ctx.missingModels.value,
      drafts: drafts.value,
      missingActions: missingActions.value,
      profileFor: ctx.profileFor,
      manualConstraintsFor: ctx.manualConstraintsFor,
    })
  }

  function submitSync() {
    if (isSyncing.value || totalPlannedActions.value === 0 || selectedCreatesNeedAdapter.value) {
      return
    }

    const payload = buildSyncPayload()
    const overwriteManualCount = payload.update.filter(
      (item) => item.syncDisplayName || item.overwriteManualCapabilities,
    ).length
    const structureChangeCount = payload.update.filter((item) => item.syncStructure).length
    const riskMissing = [...plannedDisableItems.value, ...plannedDeleteItems.value].filter(
      (item) => (item.referencedDefaultSlots?.length || 0) > 0,
    )

    const needsConfirmation =
      overwriteManualCount > 0 ||
      structureChangeCount > 0 ||
      payload.disableNames.length > 0 ||
      payload.deleteNames.length > 0

    if (!needsConfirmation) {
      void executeSync(payload)
      return
    }

    const lines: string[] = []
    if (payload.create.length > 0) lines.push(`新增 ${payload.create.length} 个模型`)
    if (payload.update.length > 0) lines.push(`更新 ${payload.update.length} 个已有模型`)
    if (payload.enableNames.length > 0)
      lines.push(`启用 ${payload.enableNames.length} 个已禁用模型`)
    if (payload.disableNames.length > 0) {
      lines.push(`禁用 ${payload.disableNames.length} 个远端未返回模型`)
    }
    if (payload.deleteNames.length > 0) {
      lines.push(`永久删除 ${payload.deleteNames.length} 个远端未返回模型`)
    }
    if (overwriteManualCount > 0) {
      lines.push(`注意：其中 ${overwriteManualCount} 个更新将覆盖管理员手动配置或自定义显示名`)
    }
    if (structureChangeCount > 0) {
      lines.push(`注意：其中 ${structureChangeCount} 个更新将变更模型类型或调用接口`)
    }
    if (riskMissing.length > 0) {
      const names = riskMissing
        .map(
          (item) =>
            `${item.displayName || item.modelId}（${(item.referencedDefaultSlots || [])
              .map(formatDefaultSlotLabel)
              .join('、')}）`,
        )
        .join('；')
      lines.push(`高风险提示：以下待禁用/删除的模型正被默认模型引用：${names}`)
    }

    Dialog.warning({
      title: '确认执行模型同步',
      description: lines.join('；'),
      confirmType: payload.deleteNames.length > 0 || riskMissing.length > 0 ? 'danger' : 'primary',
      confirmText: '确认执行',
      onConfirm: async () => {
        await executeSync(payload)
      },
    })
  }

  async function executeSync(payload: ReturnType<typeof buildSyncPayload>) {
    isSyncing.value = true
    try {
      const { data } = await aiConsoleApiClient.provider.syncProviderModels({
        name: ctx.providerName.value,
        providerModelsSyncRequest: payload,
      })
      const result = summarizeSyncResponse(data)
      if (result.hasWarnings) {
        Toast.warning(formatDetailToastMessage(result.summaryText, result.detailLines))
      } else {
        Toast.success(result.summaryText)
      }

      if (result.changedCount > 0) {
        queryClient.invalidateQueries({ queryKey: [QK_MODELS] })
        queryClient.invalidateQueries({ queryKey: [QK_MODEL_OPTIONS] })
        queryClient.invalidateQueries({ queryKey: [QK_DEFAULT_MODEL_SLOTS] })
        queryClient.invalidateQueries({ queryKey: [QK_MODEL_PARAMETERS] })
        queryClient.invalidateQueries({ queryKey: [QK_MODEL_PARAMETER_SOURCE] })
        queryClient.invalidateQueries({ queryKey: [QK_DISCOVERED_MODELS] })
      }

      if (!result.hasFailures) {
        ctx.onSyncCompleted()
      } else {
        await ctx.refetchModels()
      }
    } catch (error) {
      Toast.error('模型同步失败: ' + (error as Error).message)
    } finally {
      isSyncing.value = false
    }
  }

  return {
    activeTab,
    tabs,
    isSelected,
    setSelected,
    toggleSelected,
    setModelsSelected,
    isAlsoSync,
    setAlsoSync,
    updateOptionsFor,
    setUpdateOptions,
    missingActionFor,
    setMissingAction,
    disableNonManualUnreferencedMissing,
    ignoreAllMissing,
    plannedCreateCount: selectedNewCount,
    plannedUpdateCount: selectedUpdateCount,
    plannedEnableCount: selectedEnableCount,
    plannedDisableItems,
    plannedDeleteItems,
    totalPlannedActions,
    selectedCreatesNeedAdapter,
    isSyncing,
    submitSync,
  }
}
