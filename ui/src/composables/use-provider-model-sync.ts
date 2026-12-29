import { aiConsoleApiClient } from '@/api'
import type {
  AiModel,
  AiModelSpecAdapterTypeEnum,
  AiModelSpecFeaturesEnum,
  MissingLocalModelItem,
  ModelParameterConstraints,
  ModelSyncCreateItem,
  ModelSyncUpdateItem,
  ProviderTypeInfo,
} from '@/api/generated'
import { QK_DEFAULT_MODEL_SLOTS } from '@/composables/use-default-model-slots-fetch'
import { QK_MODEL_OPTIONS } from '@/composables/use-model-options-fetch'
import { QK_MODEL_PARAMETERS, QK_MODEL_PARAMETER_SOURCE } from '@/composables/use-model-parameters'
import {
  QK_DISCOVERED_MODELS,
  QK_MODELS,
  type DiscoveredModel,
} from '@/composables/use-models-fetch'
import {
  adapterOptionsForProviderType,
  discoveredModelProfileForProviderType,
  modelFeatureOptionsForProviderType,
  type DiscoveredModelProfiles,
} from '@/utils/model'
import { parameterFeatures, withFeatureSupport } from '@/utils/model-feature-support'
import {
  classifyDiscoveryModel,
  defaultModelSyncUpdateOptions,
  formatDefaultSlotLabel,
  summarizeSyncResponse,
  type DiscoverySyncTab,
  type MissingModelAction,
  type ModelSyncUpdateOptions,
} from '@/utils/model-sync'
import { Dialog, Toast } from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, shallowRef, watch, type Ref } from 'vue'

export interface ProviderModelSyncContext {
  providerName: Ref<string>
  selectedProviderType: Ref<ProviderTypeInfo | undefined>
  allModels: Ref<DiscoveredModel[]>
  missingModels: Ref<MissingLocalModelItem[]>
  isLoading: Ref<boolean>
  refetchModels: () => Promise<unknown>
  onSyncCompleted: () => void
}

export function useProviderModelSync(ctx: ProviderModelSyncContext) {
  const queryClient = useQueryClient()

  const activeTab = shallowRef<DiscoverySyncTab>('new')
  const hasAutoSelectedTab = shallowRef(false)
  const editedModelIds = ref(new Set<string>())
  const featureChoices = ref<Record<string, Partial<Record<AiModelSpecFeaturesEnum, boolean>>>>({})
  const profileOverrides = ref<DiscoveredModelProfiles>({})

  // Conservative defaults: nothing pre-selected on open
  const selectedCreateIds = ref<Set<string>>(new Set())
  const selectedUpdateIds = ref<Set<string>>(new Set())
  const selectedEnableIds = ref<Set<string>>(new Set())
  const alsoSyncDisabledIds = ref<Set<string>>(new Set())
  const expandedDiffIds = ref<Set<string>>(new Set())
  const updateOptionsByModelId = ref<Record<string, ModelSyncUpdateOptions>>({})
  const missingActions = ref<Record<string, MissingModelAction>>({})
  const isSyncing = shallowRef(false)

  const newModels = computed(() =>
    ctx.allModels.value.filter((model) => classifyDiscoveryModel(model) === 'new'),
  )
  const changedModels = computed(() =>
    ctx.allModels.value.filter((model) => classifyDiscoveryModel(model) === 'changed'),
  )
  const disabledModels = computed(() =>
    ctx.allModels.value.filter((model) => classifyDiscoveryModel(model) === 'disabled'),
  )
  const upToDateModels = computed(() =>
    ctx.allModels.value.filter((model) => classifyDiscoveryModel(model) === 'upToDate'),
  )

  const tabs = computed(() => [
    { key: 'new' as const, label: '新增', count: newModels.value.length },
    { key: 'changed' as const, label: '可更新', count: changedModels.value.length },
    { key: 'disabled' as const, label: '本地已禁用', count: disabledModels.value.length },
    { key: 'upToDate' as const, label: '已是最新', count: upToDateModels.value.length },
    { key: 'missing' as const, label: '远端已消失', count: ctx.missingModels.value.length },
  ])

  const selectedCreatesNeedAdapter = computed(() =>
    newModels.value.some(
      (model) => selectedCreateIds.value.has(model.modelId) && !profileFor(model).adapterType,
    ),
  )

  const plannedCreateCount = computed(() => selectedCreateIds.value.size)
  const plannedUpdateCount = computed(() => selectedUpdateIds.value.size)
  const plannedEnableCount = computed(() => selectedEnableIds.value.size)
  const plannedDisableItems = computed(() =>
    ctx.missingModels.value.filter(
      (item) => item.name && missingActions.value[item.name] === 'disable',
    ),
  )
  const plannedDeleteItems = computed(() =>
    ctx.missingModels.value.filter(
      (item) => item.name && missingActions.value[item.name] === 'delete',
    ),
  )
  const totalPlannedActions = computed(
    () =>
      plannedCreateCount.value +
      plannedUpdateCount.value +
      plannedEnableCount.value +
      plannedDisableItems.value.length +
      plannedDeleteItems.value.length,
  )

  watch(
    [ctx.allModels, ctx.missingModels, ctx.isLoading],
    ([items, missing, loading]) => {
      if (loading || hasAutoSelectedTab.value) return
      if (items.length === 0 && missing.length === 0) return
      hasAutoSelectedTab.value = true
      if (newModels.value.length > 0) {
        activeTab.value = 'new'
      } else if (changedModels.value.length > 0) {
        activeTab.value = 'changed'
      } else if (disabledModels.value.length > 0) {
        activeTab.value = 'disabled'
      } else if (ctx.missingModels.value.length > 0) {
        activeTab.value = 'missing'
      } else {
        activeTab.value = 'upToDate'
      }
    },
    { immediate: true },
  )

  function featuresEqual(
    a: NonNullable<AiModel['spec']['features']>,
    b: NonNullable<AiModel['spec']['features']>,
  ) {
    return a.length === b.length && a.every((item, index) => item === b[index])
  }

  function profileFor(model: DiscoveredModel) {
    return (
      profileOverrides.value[model.modelId] ||
      discoveredModelProfileForProviderType(ctx.selectedProviderType.value, model)
    )
  }

  function featureOptionsFor(model: DiscoveredModel) {
    return modelFeatureOptionsForProviderType(
      ctx.selectedProviderType.value,
      profileFor(model).adapterType,
    )
  }

  function adapterOptionsFor(model: DiscoveredModel) {
    return adapterOptionsForProviderType(
      ctx.selectedProviderType.value,
      profileFor(model).modelType,
    )
  }

  function featuresWithChoices(modelId: string, recommended: AiModelSpecFeaturesEnum[] = []) {
    const features = new Set(recommended)
    const choices = featureChoices.value[modelId] || {}
    for (const feature of Object.keys(choices) as AiModelSpecFeaturesEnum[]) {
      if (choices[feature]) features.add(feature)
      else features.delete(feature)
    }
    return [...features]
  }

  function setModelType(model: DiscoveredModel, modelType: AiModel['spec']['modelType']) {
    editedModelIds.value.add(model.modelId)
    const current = profileFor(model)
    const next = discoveredModelProfileForProviderType(ctx.selectedProviderType.value, model, {
      ...current,
      modelType,
      features: featuresWithChoices(model.modelId, current.features),
    })
    profileOverrides.value = {
      ...profileOverrides.value,
      [model.modelId]: next,
    }
  }

  function setAdapterType(model: DiscoveredModel, adapterType: AiModelSpecAdapterTypeEnum) {
    editedModelIds.value.add(model.modelId)
    const current = profileFor(model)
    profileOverrides.value = {
      ...profileOverrides.value,
      [model.modelId]: discoveredModelProfileForProviderType(
        ctx.selectedProviderType.value,
        model,
        {
          ...current,
          adapterType,
          features: featuresWithChoices(model.modelId, current.features),
        },
      ),
    }
  }

  function isFeatureEnabled(model: DiscoveredModel, feature: AiModelSpecFeaturesEnum) {
    return profileFor(model).features.includes(feature)
  }

  function toggleFeature(model: DiscoveredModel, feature: AiModelSpecFeaturesEnum) {
    if (!featureOptionsFor(model).some((item) => item.value === feature)) {
      return
    }
    const profile = profileFor(model)
    const enabled = !profile.features.includes(feature)
    featureChoices.value[model.modelId] = {
      ...featureChoices.value[model.modelId],
      [feature]: enabled,
    }
    const features = enabled
      ? [...profile.features, feature]
      : profile.features.filter((item) => item !== feature)
    profileOverrides.value = {
      ...profileOverrides.value,
      [model.modelId]: {
        ...profile,
        features,
      },
    }
  }

  function manualFeatureConstraints(model: DiscoveredModel) {
    if (profileFor(model).modelType !== 'language') return undefined
    let constraints: ModelParameterConstraints | undefined
    const supportedFeatures = featureOptionsFor(model).map((option) => option.value)
    for (const feature of parameterFeatures) {
      const enabled = featureChoices.value[model.modelId]?.[feature]
      if (enabled !== undefined && supportedFeatures.includes(feature)) {
        constraints = withFeatureSupport(constraints, feature, enabled)
      }
    }
    return constraints
  }

  function toggleInSet(target: Ref<Set<string>>, key: string) {
    const next = new Set(target.value)
    if (next.has(key)) next.delete(key)
    else next.add(key)
    target.value = next
  }

  function toggleCreate(modelId: string) {
    toggleInSet(selectedCreateIds, modelId)
  }

  function toggleUpdate(modelId: string) {
    toggleInSet(selectedUpdateIds, modelId)
  }

  function toggleEnable(modelId: string) {
    toggleInSet(selectedEnableIds, modelId)
  }

  function toggleAlsoSyncDisabled(modelId: string) {
    toggleInSet(alsoSyncDisabledIds, modelId)
  }

  function toggleDiff(modelId: string) {
    toggleInSet(expandedDiffIds, modelId)
  }

  function toggleBatchInSet(
    target: Ref<Set<string>>,
    items: DiscoveredModel[],
    allSelected: boolean,
  ) {
    const next = new Set(target.value)
    if (allSelected) {
      items.forEach((model) => next.delete(model.modelId))
    } else {
      items.forEach((model) => next.add(model.modelId))
    }
    target.value = next
  }

  function toggleAllCreates(items: DiscoveredModel[], allSelected: boolean) {
    toggleBatchInSet(selectedCreateIds, items, allSelected)
  }

  function toggleAllUpdates(items: DiscoveredModel[], allSelected: boolean) {
    toggleBatchInSet(selectedUpdateIds, items, allSelected)
  }

  function toggleAllEnables(items: DiscoveredModel[], allSelected: boolean) {
    toggleBatchInSet(selectedEnableIds, items, allSelected)
  }

  function updateOptionsFor(modelId: string): ModelSyncUpdateOptions {
    return updateOptionsByModelId.value[modelId] || defaultModelSyncUpdateOptions()
  }

  function setUpdateOptions(modelId: string, options: ModelSyncUpdateOptions) {
    updateOptionsByModelId.value = {
      ...updateOptionsByModelId.value,
      [modelId]: options,
    }
  }

  function missingActionFor(name?: string): MissingModelAction {
    if (!name) return 'ignore'
    return missingActions.value[name] || 'ignore'
  }

  function setMissingAction(name: string | undefined, action: MissingModelAction) {
    if (!name) return
    missingActions.value = {
      ...missingActions.value,
      [name]: action,
    }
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
      if (item.name) {
        next[item.name] = 'ignore'
      }
    }
    missingActions.value = next
  }

  function buildSyncPayload() {
    const create: ModelSyncCreateItem[] = newModels.value
      .filter((model) => selectedCreateIds.value.has(model.modelId))
      .map((model) => {
        const profile = profileFor(model)
        return {
          modelId: model.modelId,
          displayName: model.displayName || model.modelId,
          modelType: profile.modelType,
          adapterType: profile.adapterType,
          features: profile.features,
          parameterConstraints: manualFeatureConstraints(model),
        }
      })

    const update: ModelSyncUpdateItem[] = []
    for (const model of changedModels.value) {
      if (!selectedUpdateIds.value.has(model.modelId) || !model.localModel?.name) continue
      const opts = updateOptionsFor(model.modelId)
      update.push({
        name: model.localModel.name,
        modelId: model.modelId,
        syncDisplayName: opts.syncDisplayName,
        overwriteManualCapabilities: opts.overwriteManualCapabilities,
        syncStructure: opts.syncStructure,
      })
    }

    const enableNames: string[] = []
    for (const model of disabledModels.value) {
      if (!selectedEnableIds.value.has(model.modelId) || !model.localModel?.name) continue
      enableNames.push(model.localModel.name)
      if (alsoSyncDisabledIds.value.has(model.modelId) && (model.changes?.length || 0) > 0) {
        const opts = updateOptionsFor(model.modelId)
        update.push({
          name: model.localModel.name,
          modelId: model.modelId,
          syncDisplayName: opts.syncDisplayName,
          overwriteManualCapabilities: opts.overwriteManualCapabilities,
          syncStructure: opts.syncStructure,
        })
      }
    }

    const disableNames = plannedDisableItems.value
      .map((item) => item.name)
      .filter((name): name is string => !!name)
    const deleteNames = plannedDeleteItems.value
      .map((item) => item.name)
      .filter((name): name is string => !!name)

    return { create, update, enableNames, disableNames, deleteNames }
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
            `${item.displayName || item.modelId}（${(item.referencedDefaultSlots || []).map(formatDefaultSlotLabel).join('、')}）`,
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
        const detail = result.detailLines.length ? `\n${result.detailLines.join('\n')}` : ''
        Toast.warning(`${result.summaryText}${detail}`)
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

  watch(
    [ctx.allModels, ctx.missingModels, ctx.selectedProviderType],
    ([items, missing, providerType]) => {
      const nextProfiles: DiscoveredModelProfiles = {}
      for (const model of items) {
        const previous = editedModelIds.value.has(model.modelId)
          ? profileOverrides.value[model.modelId]
          : undefined
        nextProfiles[model.modelId] = discoveredModelProfileForProviderType(providerType, model, {
          modelType: previous?.modelType || model.modelType,
          adapterType: previous?.adapterType || model.adapterType,
          features: featuresWithChoices(model.modelId, model.features),
        })
      }
      const newIdSet = new Set(newModels.value.map((item) => item.modelId))
      const changedIdSet = new Set(changedModels.value.map((item) => item.modelId))
      const disabledIdSet = new Set(disabledModels.value.map((item) => item.modelId))
      const missingNameSet = new Set(missing.map((item) => item.name).filter(Boolean))

      selectedCreateIds.value = new Set(
        [...selectedCreateIds.value].filter((id) => newIdSet.has(id)),
      )
      selectedUpdateIds.value = new Set(
        [...selectedUpdateIds.value].filter((id) => changedIdSet.has(id)),
      )
      selectedEnableIds.value = new Set(
        [...selectedEnableIds.value].filter((id) => disabledIdSet.has(id)),
      )
      alsoSyncDisabledIds.value = new Set(
        [...alsoSyncDisabledIds.value].filter((id) => disabledIdSet.has(id)),
      )
      const prunedMissing: Record<string, MissingModelAction> = {}
      for (const [name, action] of Object.entries(missingActions.value)) {
        if (missingNameSet.has(name)) {
          prunedMissing[name] = action
        }
      }
      missingActions.value = prunedMissing

      const isUnchanged =
        Object.keys(nextProfiles).length === Object.keys(profileOverrides.value).length &&
        Object.entries(nextProfiles).every(([modelId, profile]) => {
          const existing = profileOverrides.value[modelId]
          return (
            existing &&
            existing.modelType === profile.modelType &&
            existing.adapterType === profile.adapterType &&
            featuresEqual(existing.features, profile.features)
          )
        })
      if (!isUnchanged) {
        profileOverrides.value = nextProfiles
      }
    },
    { immediate: true },
  )

  return {
    activeTab,
    tabs,
    newModels,
    changedModels,
    disabledModels,
    upToDateModels,
    selectedCreateIds,
    selectedUpdateIds,
    selectedEnableIds,
    alsoSyncDisabledIds,
    expandedDiffIds,
    isSyncing,
    selectedCreatesNeedAdapter,
    plannedCreateCount,
    plannedUpdateCount,
    plannedEnableCount,
    plannedDisableItems,
    plannedDeleteItems,
    totalPlannedActions,
    profileFor,
    featureOptionsFor,
    adapterOptionsFor,
    setModelType,
    setAdapterType,
    isFeatureEnabled,
    toggleFeature,
    toggleCreate,
    toggleUpdate,
    toggleEnable,
    toggleAlsoSyncDisabled,
    toggleDiff,
    toggleAllCreates,
    toggleAllUpdates,
    toggleAllEnables,
    updateOptionsFor,
    setUpdateOptions,
    missingActionFor,
    setMissingAction,
    disableNonManualUnreferencedMissing,
    ignoreAllMissing,
    submitSync,
  }
}
