<script lang="ts" setup>
import { aiConsoleApiClient } from '@/api'
import type {
  AiModel,
  AiModelSpecAdapterTypeEnum,
  AiModelSpecFeaturesEnum,
  AiProvider,
  MissingLocalModelItem,
  ModelParameterConstraints,
  ModelSyncCreateItem,
  ModelSyncUpdateItem,
} from '@/api/generated'
import { QK_DEFAULT_MODEL_SLOTS } from '@/composables/use-default-model-slots-fetch'
import { QK_MODEL_OPTIONS } from '@/composables/use-model-options-fetch'
import { QK_MODEL_PARAMETERS, QK_MODEL_PARAMETER_SOURCE } from '@/composables/use-model-parameters'
import {
  QK_DISCOVERED_MODELS,
  QK_MODELS,
  useDiscoverModelsFetch,
  useModelCatalogStatusFetch,
  type DiscoveredModel,
} from '@/composables/use-models-fetch'
import { useProviderTypesFetch } from '@/composables/use-provider-types-fetch'
import { modelTypeLabel } from '@/types'
import {
  capabilityDomainSource,
  capabilitySourceLabel,
  capabilitySummaryLabels,
} from '@/utils/capabilities'
import { setFocus } from '@/utils/focus'
import {
  adapterOptionsForProviderType,
  discoveredModelProfileForProviderType,
  groupDiscoveredModels,
  modelFeatureOptionsForProviderType,
  modelTypeOptionsForProviderType,
  type DiscoveredModelProfiles,
} from '@/utils/model'
import { parameterFeatures, withFeatureSupport } from '@/utils/model-feature-support'
import {
  classifyDiscoveryModel,
  defaultModelSyncUpdateOptions,
  formatDefaultSlotLabel,
  hasBreakingChange,
  hasProtectedChange,
  summarizeSyncResponse,
  type DiscoverySyncTab,
  type MissingModelAction,
  type ModelSyncUpdateOptions,
} from '@/utils/model-sync'
import {
  Dialog,
  Toast,
  VAlert,
  VButton,
  VEmpty,
  VEntity,
  VEntityContainer,
  VEntityField,
  VLoading,
  VModal,
  VSpace,
  VTag,
} from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { useFuse } from '@vueuse/integrations/useFuse'
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import RiCheckLine from '~icons/ri/check-line'
import ModelCatalogProvenance from './ModelCatalogProvenance.vue'
import ModelCatalogStatus from './ModelCatalogStatus.vue'
import ModelSyncDiffPanel from './ModelSyncDiffPanel.vue'

const props = defineProps<{
  provider: AiProvider
}>()

const emit = defineEmits<{
  (event: 'close'): void
}>()

const queryClient = useQueryClient()

const modal = ref<InstanceType<typeof VModal> | null>(null)
const providerName = computed(() => props.provider.metadata.name || '')

const {
  data: discoveryData,
  isLoading,
  refetch: refetchModels,
} = useDiscoverModelsFetch(providerName)
const isRefreshingCatalog = ref(false)
const { data: catalogStatus, refetch: refetchCatalogStatus } = useModelCatalogStatusFetch()
const editedModelIds = ref(new Set<string>())
const featureChoices = ref<Record<string, Partial<Record<AiModelSpecFeaturesEnum, boolean>>>>({})

const {
  data: providerTypes,
  isLoading: isLoadingProviderTypes,
  isError: isProviderTypesError,
  refetch: refetchProviderTypes,
} = useProviderTypesFetch()
const selectedProviderType = computed(() =>
  providerTypes.value?.find((type) => type.providerType === props.provider.spec.providerType),
)

const keyword = shallowRef('')
const activeTab = shallowRef<DiscoverySyncTab>('new')
const hasAutoSelectedTab = shallowRef(false)

const allModels = computed(() => discoveryData.value?.models || [])
const missingModels = computed<MissingLocalModelItem[]>(
  () => discoveryData.value?.missingModels || [],
)

const newModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'new'),
)
const changedModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'changed'),
)
const disabledModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'disabled'),
)
const upToDateModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'upToDate'),
)

const { results: discoveredSearchResults } = useFuse(keyword, allModels, {
  fuseOptions: {
    keys: ['displayName', 'modelId', 'localModel.displayName'],
    threshold: 0.3,
  },
})

const { results: missingSearchResults } = useFuse(keyword, missingModels, {
  fuseOptions: {
    keys: ['displayName', 'modelId'],
    threshold: 0.3,
  },
})

const filteredDiscovered = computed(() =>
  keyword.value ? discoveredSearchResults.value.map((r) => r.item) : allModels.value,
)
const filteredNewModels = computed(() =>
  filteredDiscovered.value.filter((model) => classifyDiscoveryModel(model) === 'new'),
)
const filteredChangedModels = computed(() =>
  filteredDiscovered.value.filter((model) => classifyDiscoveryModel(model) === 'changed'),
)
const filteredDisabledModels = computed(() =>
  filteredDiscovered.value.filter((model) => classifyDiscoveryModel(model) === 'disabled'),
)
const filteredUpToDateModels = computed(() =>
  filteredDiscovered.value.filter((model) => classifyDiscoveryModel(model) === 'upToDate'),
)
const filteredMissingModels = computed(() =>
  keyword.value ? missingSearchResults.value.map((r) => r.item) : missingModels.value,
)

const filteredNewModelGroups = computed(() => groupDiscoveredModels(filteredNewModels.value))

// Conservative selection state: nothing pre-selected on open
const selectedCreateIds = ref<Set<string>>(new Set())
const selectedUpdateIds = ref<Set<string>>(new Set())
const selectedEnableIds = ref<Set<string>>(new Set())
const alsoSyncDisabledIds = ref<Set<string>>(new Set())
const expandedDiffIds = ref<Set<string>>(new Set())
const updateOptionsByModelId = ref<Record<string, ModelSyncUpdateOptions>>({})
const missingActions = ref<Record<string, MissingModelAction>>({})
const profileOverrides = ref<DiscoveredModelProfiles>({})
const isSyncing = shallowRef(false)

const tabs = computed(() => [
  { key: 'new' as const, label: '新增', count: newModels.value.length },
  { key: 'changed' as const, label: '可更新', count: changedModels.value.length },
  { key: 'disabled' as const, label: '本地已禁用', count: disabledModels.value.length },
  { key: 'upToDate' as const, label: '已是最新', count: upToDateModels.value.length },
  { key: 'missing' as const, label: '远端已消失', count: missingModels.value.length },
])

const modelTypeOptions = computed(() => modelTypeOptionsForProviderType(selectedProviderType.value))

const selectedCreatesNeedAdapter = computed(() =>
  newModels.value.some(
    (model) => selectedCreateIds.value.has(model.modelId) && !profileFor(model).adapterType,
  ),
)

const plannedCreateCount = computed(() => selectedCreateIds.value.size)
const plannedUpdateCount = computed(() => selectedUpdateIds.value.size)
const plannedEnableCount = computed(() => selectedEnableIds.value.size)
const plannedDisableItems = computed(() =>
  missingModels.value.filter((item) => item.name && missingActions.value[item.name] === 'disable'),
)
const plannedDeleteItems = computed(() =>
  missingModels.value.filter((item) => item.name && missingActions.value[item.name] === 'delete'),
)
const totalPlannedActions = computed(
  () =>
    plannedCreateCount.value +
    plannedUpdateCount.value +
    plannedEnableCount.value +
    plannedDisableItems.value.length +
    plannedDeleteItems.value.length,
)

const overviewText = computed(() => {
  const parts = [`远端发现 ${allModels.value.length} 个`]
  if (missingModels.value.length > 0) {
    parts.push(`远端未返回 ${missingModels.value.length} 个`)
  }
  return parts.join(' · ')
})

const hasAnyData = computed(() => allModels.value.length > 0 || missingModels.value.length > 0)

const currentTabFilteredCount = computed(() => {
  switch (activeTab.value) {
    case 'new':
      return filteredNewModels.value.length
    case 'changed':
      return filteredChangedModels.value.length
    case 'disabled':
      return filteredDisabledModels.value.length
    case 'upToDate':
      return filteredUpToDateModels.value.length
    case 'missing':
      return filteredMissingModels.value.length
    default:
      return 0
  }
})

const allFilteredNewSelected = computed(
  () =>
    filteredNewModels.value.length > 0 &&
    filteredNewModels.value.every((model) => selectedCreateIds.value.has(model.modelId)),
)
const allFilteredChangedSelected = computed(
  () =>
    filteredChangedModels.value.length > 0 &&
    filteredChangedModels.value.every((model) => selectedUpdateIds.value.has(model.modelId)),
)
const allFilteredDisabledSelected = computed(
  () =>
    filteredDisabledModels.value.length > 0 &&
    filteredDisabledModels.value.every((model) => selectedEnableIds.value.has(model.modelId)),
)

async function refreshCatalog() {
  if (isRefreshingCatalog.value || isSyncing.value) return
  isRefreshingCatalog.value = true
  try {
    const { data } = await aiConsoleApiClient.provider.refreshModelCatalog()
    await refetchCatalogStatus()
    if (data.error) {
      Toast.warning(data.error)
    } else {
      Toast.success('能力目录已刷新')
    }
    // Only refresh discovery preview. Saved models are never modified automatically.
    await refetchModels()
  } catch {
    Toast.warning('能力目录刷新失败，仍可使用当前模型列表')
  } finally {
    isRefreshingCatalog.value = false
  }
}

watch([() => catalogStatus.value?.fetchedAt, isLoading], ([fetchedAt, loading]) => {
  if (
    fetchedAt &&
    fetchedAt !== discoveryData.value?.catalog?.fetchedAt &&
    !loading &&
    !isRefreshingCatalog.value &&
    !isSyncing.value
  ) {
    void refetchModels()
  }
})

watch(
  [allModels, missingModels, isLoading],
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
    } else if (missingModels.value.length > 0) {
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
    discoveredModelProfileForProviderType(selectedProviderType.value, model)
  )
}

function featureOptionsFor(model: DiscoveredModel) {
  return modelFeatureOptionsForProviderType(
    selectedProviderType.value,
    profileFor(model).adapterType,
  )
}

function adapterOptionsFor(model: DiscoveredModel) {
  return adapterOptionsForProviderType(selectedProviderType.value, profileFor(model).modelType)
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

function setModelType(model: DiscoveredModel, event: Event) {
  editedModelIds.value.add(model.modelId)
  const current = profileFor(model)
  const next = discoveredModelProfileForProviderType(selectedProviderType.value, model, {
    ...current,
    modelType: (event.target as HTMLSelectElement).value as AiModel['spec']['modelType'],
    features: featuresWithChoices(model.modelId, current.features),
  })
  profileOverrides.value = {
    ...profileOverrides.value,
    [model.modelId]: next,
  }
}

function setAdapterType(model: DiscoveredModel, event: Event) {
  editedModelIds.value.add(model.modelId)
  const current = profileFor(model)
  profileOverrides.value = {
    ...profileOverrides.value,
    [model.modelId]: discoveredModelProfileForProviderType(selectedProviderType.value, model, {
      ...current,
      adapterType: (event.target as HTMLSelectElement).value as AiModelSpecAdapterTypeEnum,
      features: featuresWithChoices(model.modelId, current.features),
    }),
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

function capabilitySourceLabels(model: DiscoveredModel) {
  const domains = [
    ['language', '语言能力'],
    ['imageGeneration', '图像能力'],
  ] as const
  return domains
    .map(([domain, label]) => {
      const source = capabilityDomainSource(model.capabilities, model.capabilitySources, domain)
      return source ? `${label}: ${capabilitySourceLabel(source, model.catalogMatch, domain)}` : ''
    })
    .filter(Boolean)
}

function toggleCreate(modelId: string) {
  const next = new Set(selectedCreateIds.value)
  if (next.has(modelId)) next.delete(modelId)
  else next.add(modelId)
  selectedCreateIds.value = next
}

function toggleUpdate(modelId: string) {
  const next = new Set(selectedUpdateIds.value)
  if (next.has(modelId)) next.delete(modelId)
  else next.add(modelId)
  selectedUpdateIds.value = next
}

function toggleEnable(modelId: string) {
  const next = new Set(selectedEnableIds.value)
  if (next.has(modelId)) next.delete(modelId)
  else next.add(modelId)
  selectedEnableIds.value = next
}

function toggleAlsoSyncDisabled(modelId: string) {
  const next = new Set(alsoSyncDisabledIds.value)
  if (next.has(modelId)) next.delete(modelId)
  else next.add(modelId)
  alsoSyncDisabledIds.value = next
}

function toggleDiff(modelId: string) {
  const next = new Set(expandedDiffIds.value)
  if (next.has(modelId)) next.delete(modelId)
  else next.add(modelId)
  expandedDiffIds.value = next
}

function toggleFilteredNewSelection() {
  const next = new Set(selectedCreateIds.value)
  if (allFilteredNewSelected.value) {
    filteredNewModels.value.forEach((model) => next.delete(model.modelId))
  } else {
    filteredNewModels.value.forEach((model) => next.add(model.modelId))
  }
  selectedCreateIds.value = next
}

function toggleFilteredChangedSelection() {
  const next = new Set(selectedUpdateIds.value)
  if (allFilteredChangedSelected.value) {
    filteredChangedModels.value.forEach((model) => next.delete(model.modelId))
  } else {
    filteredChangedModels.value.forEach((model) => next.add(model.modelId))
  }
  selectedUpdateIds.value = next
}

function toggleFilteredDisabledSelection() {
  const next = new Set(selectedEnableIds.value)
  if (allFilteredDisabledSelected.value) {
    filteredDisabledModels.value.forEach((model) => next.delete(model.modelId))
  } else {
    filteredDisabledModels.value.forEach((model) => next.add(model.modelId))
  }
  selectedEnableIds.value = next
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

function disableNonManualUnreferencedMissing() {
  const next = { ...missingActions.value }
  for (const item of filteredMissingModels.value) {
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

function ignoreAllMissing() {
  const next = { ...missingActions.value }
  for (const item of filteredMissingModels.value) {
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
      update.push({
        name: model.localModel.name,
        modelId: model.modelId,
        syncDisplayName: false,
        overwriteManualCapabilities: false,
        syncStructure: false,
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

function handleSyncClick() {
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
  if (payload.enableNames.length > 0) lines.push(`启用 ${payload.enableNames.length} 个已禁用模型`)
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
      name: providerName.value,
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
      modal.value?.close()
    } else {
      await refetchModels()
    }
  } catch (error) {
    Toast.error('模型同步失败: ' + (error as Error).message)
  } finally {
    isSyncing.value = false
  }
}

watch(
  [allModels, missingModels, selectedProviderType],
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

    selectedCreateIds.value = new Set([...selectedCreateIds.value].filter((id) => newIdSet.has(id)))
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

onMounted(() => {
  setFocus('model-discovery-search-input')
})
</script>

<template>
  <VModal
    title="从供应商发现并同步模型"
    ref="modal"
    :width="960"
    mount-to-body
    :centered="false"
    :body-class="['!p-0']"
    @close="emit('close')"
  >
    <div class=":uno: bg-gray-50/60 flex flex-col max-h-[74vh] min-h-0">
      <div class=":uno: px-4 pt-3 border-b border-gray-100 bg-white flex-none">
        <div class=":uno: mb-3 flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
          <div class=":uno: flex gap-2 min-w-0 items-center">
            <div class=":uno: text-sm text-gray-950 font-semibold truncate">
              {{ selectedProviderType?.displayName || provider.spec.providerType }}
            </div>
            <span class=":uno: text-xs text-gray-500">{{ overviewText }}</span>
          </div>
        </div>
        <SearchInput
          id="model-discovery-search-input"
          sync
          v-model="keyword"
          placeholder="搜索模型名称或供应商模型 ID..."
        />
        <div class=":uno: mt-3 flex gap-1 overflow-x-auto -mb-px" role="tablist">
          <button
            v-for="tab in tabs"
            :key="tab.key"
            type="button"
            role="tab"
            :aria-selected="activeTab === tab.key"
            class=":uno: text-xs font-medium px-3 py-2 border-b-2 inline-flex gap-1.5 cursor-pointer whitespace-nowrap transition items-center"
            :class="
              activeTab === tab.key
                ? ':uno: border-gray-900 text-gray-900'
                : ':uno: border-transparent text-gray-500 hover:text-gray-800'
            "
            @click="activeTab = tab.key"
          >
            <span>{{ tab.label }}</span>
            <span
              class=":uno: text-[11px] leading-4 px-1.5 rounded-full tabular-nums"
              :class="
                activeTab === tab.key
                  ? ':uno: bg-gray-900 text-white'
                  : tab.count > 0 && (tab.key === 'changed' || tab.key === 'missing')
                    ? ':uno: bg-orange-100 text-orange-700'
                    : tab.count > 0 && tab.key === 'new'
                      ? ':uno: bg-blue-100 text-blue-700'
                      : ':uno: bg-gray-100 text-gray-600'
              "
            >
              {{ tab.count }}
            </span>
          </button>
        </div>
      </div>

      <ModelCatalogStatus
        :status="catalogStatus"
        :refreshing="isRefreshingCatalog"
        :disabled="isSyncing"
        @refresh="refreshCatalog"
      />

      <!-- Tab contextual toolbar -->
      <div
        v-if="!isLoading && !isLoadingProviderTypes && selectedProviderType && hasAnyData"
        class=":uno: text-xs text-gray-600 px-4 py-2 border-b border-gray-100 bg-gray-50/90 flex flex-none flex-wrap gap-2 items-center justify-between"
      >
        <template v-if="activeTab === 'new'">
          <span>
            显示 {{ filteredNewModels.length }} 个新增模型 · 已勾选 {{ selectedCreateIds.size }} 个
          </span>
          <div class=":uno: flex gap-2 items-center">
            <VButton
              size="sm"
              :disabled="filteredNewModels.length === 0"
              @click="toggleFilteredNewSelection"
            >
              {{ allFilteredNewSelected ? '取消当前全选' : '全选当前新增' }}
            </VButton>
            <VButton
              size="sm"
              :disabled="selectedCreateIds.size === 0"
              @click="selectedCreateIds = new Set()"
            >
              清空本组
            </VButton>
          </div>
        </template>

        <template v-else-if="activeTab === 'changed'">
          <span>
            显示 {{ filteredChangedModels.length }} 个可更新模型 · 已勾选
            {{ selectedUpdateIds.size }} 个（默认保留手动配置与自定义名称）
          </span>
          <div class=":uno: flex gap-2 items-center">
            <VButton
              size="sm"
              :disabled="filteredChangedModels.length === 0"
              @click="toggleFilteredChangedSelection"
            >
              {{ allFilteredChangedSelected ? '取消当前全选' : '全选当前可更新' }}
            </VButton>
            <VButton
              size="sm"
              :disabled="selectedUpdateIds.size === 0"
              @click="selectedUpdateIds = new Set()"
            >
              清空本组
            </VButton>
          </div>
        </template>

        <template v-else-if="activeTab === 'disabled'">
          <span> 本地已禁用但在远端仍存在 · 已选择重新启用 {{ selectedEnableIds.size }} 个 </span>
          <div class=":uno: flex gap-2 items-center">
            <VButton
              size="sm"
              :disabled="filteredDisabledModels.length === 0"
              @click="toggleFilteredDisabledSelection"
            >
              {{ allFilteredDisabledSelected ? '取消当前全选' : '全选启用' }}
            </VButton>
            <VButton
              size="sm"
              :disabled="selectedEnableIds.size === 0"
              @click="selectedEnableIds = new Set()"
            >
              清空本组
            </VButton>
          </div>
        </template>

        <template v-else-if="activeTab === 'upToDate'">
          <span>以下模型与远端/目录信息一致，无需同步（只读展示，避免重复导入）</span>
        </template>

        <template v-else-if="activeTab === 'missing'">
          <span>逐项选择处理方式，默认全部忽略</span>
          <div class=":uno: flex gap-2 items-center">
            <VButton
              size="sm"
              :disabled="filteredMissingModels.length === 0"
              @click="disableNonManualUnreferencedMissing"
            >
              非手动且未引用项全部禁用
            </VButton>
            <VButton
              size="sm"
              :disabled="filteredMissingModels.length === 0"
              @click="ignoreAllMissing"
            >
              全部忽略
            </VButton>
          </div>
        </template>
      </div>

      <div class=":uno: flex-1 min-h-0 overflow-y-auto">
        <VLoading v-if="isLoading || isLoadingProviderTypes" />
        <div
          v-else-if="isProviderTypesError || !selectedProviderType"
          class=":uno: text-sm text-gray-500 px-4 py-12 flex flex-col gap-3 items-center"
        >
          <span>无法加载供应商接口信息</span>
          <VButton size="sm" @click="refetchProviderTypes()">重试</VButton>
        </div>
        <VEmpty v-else-if="!hasAnyData" title="无数据" message="无法获取到模型列表" />
        <VEmpty
          v-else-if="currentTabFilteredCount === 0"
          :title="keyword ? '无匹配结果' : '当前分组暂无模型'"
          :message="keyword ? '未找到匹配的模型' : '你可以切换到其他同步状态分组查看'"
        />

        <!-- NEW TAB -->
        <div v-else-if="activeTab === 'new'" class=":uno: p-3 flex flex-col gap-3">
          <section
            v-for="group in filteredNewModelGroups"
            :key="group.key"
            class=":uno: border border-gray-100 rounded-lg bg-white overflow-hidden"
          >
            <div
              class=":uno: px-4 py-2.5 border-b border-gray-100 bg-gray-50/90 flex items-center top-0 justify-between sticky z-1 backdrop-blur"
            >
              <div class=":uno: text-xs text-gray-900 font-medium">
                {{ group.label }}
              </div>
              <VTag>{{ group.models.length }} 个</VTag>
            </div>
            <VEntityContainer>
              <VEntity
                v-for="model in group.models"
                :key="model.modelId"
                :class="{
                  ':uno: bg-blue-50/40 hover:bg-blue-50/60': selectedCreateIds.has(model.modelId),
                }"
                @click="toggleCreate(model.modelId)"
              >
                <template #checkbox>
                  <input
                    @click.stop
                    type="checkbox"
                    :checked="selectedCreateIds.has(model.modelId)"
                    @change="toggleCreate(model.modelId)"
                  />
                </template>
                <template #start>
                  <VEntityField
                    :title="model.displayName || model.modelId"
                    :description="
                      model.displayName && model.displayName !== model.modelId
                        ? `供应商模型 ID: ${model.modelId}`
                        : ''
                    "
                  />
                </template>
                <template #end>
                  <div
                    class=":uno: flex flex-col gap-2 max-w-[34rem] w-full items-stretch sm:items-end"
                    @click.stop
                  >
                    <div class=":uno: flex flex-wrap gap-2 items-center justify-end">
                      <select
                        :value="profileFor(model).modelType"
                        class=":uno: select-default min-w-30"
                        @change="setModelType(model, $event)"
                      >
                        <option
                          v-for="item in modelTypeOptions"
                          :key="item.value"
                          :value="item.value"
                        >
                          {{ item.label }}
                        </option>
                      </select>
                      <select
                        v-if="adapterOptionsFor(model).length > 1"
                        :value="profileFor(model).adapterType || ''"
                        :aria-label="`${model.displayName || model.modelId} 调用接口`"
                        class=":uno: select-default min-w-36"
                        @change="setAdapterType(model, $event)"
                      >
                        <option disabled value="">选择调用接口</option>
                        <option
                          v-for="item in adapterOptionsFor(model)"
                          :key="item.value"
                          :value="item.value"
                        >
                          {{ item.label }}
                        </option>
                      </select>
                    </div>
                    <div class=":uno: flex flex-wrap gap-1.5 justify-end">
                      <button
                        v-for="item in featureOptionsFor(model)"
                        :key="item.value"
                        type="button"
                        class=":uno: text-xs px-2 border rounded-md inline-flex gap-1 h-7 transition items-center"
                        :class="
                          isFeatureEnabled(model, item.value)
                            ? ':uno: border-blue-200 bg-blue-50 text-blue-700 hover:bg-blue-100'
                            : ':uno: border-gray-200 bg-white text-gray-500 hover:border-gray-300 hover:bg-gray-50 hover:text-gray-700'
                        "
                        :aria-pressed="isFeatureEnabled(model, item.value)"
                        @click="toggleFeature(model, item.value)"
                      >
                        <RiCheckLine
                          v-if="isFeatureEnabled(model, item.value)"
                          class=":uno: size-3.5"
                        />
                        {{ item.label }}
                      </button>
                    </div>
                    <div
                      v-if="
                        capabilitySummaryLabels(model.capabilities).length ||
                        capabilitySourceLabels(model).length
                      "
                      class=":uno: flex flex-wrap gap-1.5 justify-end"
                    >
                      <VTag
                        v-for="capability in capabilitySummaryLabels(model.capabilities)"
                        :key="capability"
                      >
                        {{ capability }}
                      </VTag>
                      <span
                        v-for="source in capabilitySourceLabels(model)"
                        :key="source"
                        class=":uno: text-xs text-gray-500 leading-6 px-2 rounded bg-gray-50 inline-flex h-6 items-center"
                      >
                        {{ source }}
                      </span>
                    </div>
                    <ModelCatalogProvenance v-if="model.catalogMatch" :match="model.catalogMatch" />
                  </div>
                </template>
              </VEntity>
            </VEntityContainer>
          </section>
        </div>

        <!-- CHANGED TAB -->
        <div v-else-if="activeTab === 'changed'" class=":uno: p-3">
          <div class=":uno: border border-gray-100 rounded-lg bg-white overflow-hidden">
            <VEntityContainer>
              <VEntity
                v-for="model in filteredChangedModels"
                :key="model.modelId"
                :class="{
                  ':uno: bg-blue-50/40 hover:bg-blue-50/60': selectedUpdateIds.has(model.modelId),
                }"
                @click="toggleUpdate(model.modelId)"
              >
                <template #checkbox>
                  <input
                    @click.stop
                    type="checkbox"
                    :checked="selectedUpdateIds.has(model.modelId)"
                    @change="toggleUpdate(model.modelId)"
                  />
                </template>
                <template #start>
                  <div class=":uno: flex-1 min-w-0">
                    <VEntityField
                      :title="model.localModel?.displayName || model.displayName || model.modelId"
                      :description="`供应商模型 ID: ${model.modelId} · 内部模型 ID: ${model.localModel?.name || ''}`"
                    />
                    <ModelSyncDiffPanel
                      v-if="expandedDiffIds.has(model.modelId) && model.changes?.length"
                      :changes="model.changes"
                      :options="updateOptionsFor(model.modelId)"
                      :provider-type="selectedProviderType"
                      @update:options="setUpdateOptions(model.modelId, $event)"
                    />
                  </div>
                </template>
                <template #end>
                  <div class=":uno: flex flex-wrap gap-1.5 items-center justify-end" @click.stop>
                    <VTag color="warning">{{ model.changes?.length || 0 }} 项差异</VTag>
                    <VTag v-if="hasProtectedChange(model.changes)">含手动覆盖保护</VTag>
                    <VTag v-if="hasBreakingChange(model.changes)" color="danger">含结构变更</VTag>
                    <VButton size="sm" variant="ghost" @click="toggleDiff(model.modelId)">
                      {{ expandedDiffIds.has(model.modelId) ? '收起差异' : '查看差异' }}
                    </VButton>
                  </div>
                </template>
              </VEntity>
            </VEntityContainer>
          </div>
        </div>

        <!-- DISABLED TAB -->
        <div v-else-if="activeTab === 'disabled'" class=":uno: p-3">
          <div class=":uno: border border-gray-100 rounded-lg bg-white overflow-hidden">
            <VEntityContainer>
              <VEntity
                v-for="model in filteredDisabledModels"
                :key="model.modelId"
                :class="{
                  ':uno: bg-blue-50/40 hover:bg-blue-50/60': selectedEnableIds.has(model.modelId),
                }"
                @click="toggleEnable(model.modelId)"
              >
                <template #checkbox>
                  <input
                    @click.stop
                    type="checkbox"
                    :checked="selectedEnableIds.has(model.modelId)"
                    @change="toggleEnable(model.modelId)"
                  />
                </template>
                <template #start>
                  <div class=":uno: flex-1 min-w-0">
                    <VEntityField
                      :title="model.localModel?.displayName || model.displayName || model.modelId"
                      :description="`供应商模型 ID: ${model.modelId} · 内部模型 ID: ${model.localModel?.name || ''}`"
                    />
                    <label
                      v-if="
                        selectedEnableIds.has(model.modelId) && (model.changes?.length || 0) > 0
                      "
                      class=":uno: text-xs text-gray-600 mt-1.5 inline-flex gap-1.5 cursor-pointer items-center"
                      @click.stop
                    >
                      <input
                        type="checkbox"
                        :checked="alsoSyncDisabledIds.has(model.modelId)"
                        @change="toggleAlsoSyncDisabled(model.modelId)"
                      />
                      <span
                        >启用时一并同步
                        {{ model.changes?.length }} 项远端发现更新（保留手动配置）</span
                      >
                    </label>
                  </div>
                </template>
                <template #end>
                  <div class=":uno: flex flex-wrap gap-1.5 items-center justify-end" @click.stop>
                    <VTag>本地已禁用</VTag>
                    <VTag v-if="(model.changes?.length || 0) > 0" color="warning">
                      {{ model.changes?.length }} 项差异
                    </VTag>
                    <VTag :color="selectedEnableIds.has(model.modelId) ? 'primary' : 'neutral'">
                      {{ selectedEnableIds.has(model.modelId) ? '将重新启用' : '保持禁用' }}
                    </VTag>
                  </div>
                </template>
              </VEntity>
            </VEntityContainer>
          </div>
        </div>

        <!-- UP-TO-DATE TAB -->
        <div v-else-if="activeTab === 'upToDate'" class=":uno: p-3">
          <div class=":uno: border border-gray-100 rounded-lg bg-white overflow-hidden">
            <VEntityContainer>
              <VEntity
                v-for="model in filteredUpToDateModels"
                :key="model.modelId"
                class=":uno: opacity-80"
              >
                <template #start>
                  <VEntityField
                    :title="model.localModel?.displayName || model.displayName || model.modelId"
                    :description="`供应商模型 ID: ${model.modelId} · 内部模型 ID: ${model.localModel?.name || ''}`"
                  />
                </template>
                <template #end>
                  <div class=":uno: flex flex-wrap gap-1.5 items-center justify-end">
                    <VTag>{{ modelTypeLabel(model.modelType) }}</VTag>
                    <VTag color="primary">已是最新</VTag>
                  </div>
                </template>
              </VEntity>
            </VEntityContainer>
          </div>
        </div>

        <!-- MISSING TAB -->
        <div v-else-if="activeTab === 'missing'" class=":uno: p-3 flex flex-col gap-3">
          <VAlert
            color="warning"
            title="以下本地模型未出现在本次远端发现结果中，系统不会自动删除"
            description="部分供应商接口可能不返回全部模型或自定义接入点；手动添加的模型通常也不在远端列表中，请确认后再选择禁用或删除。"
            :closable="false"
          />
          <div class=":uno: border border-gray-100 rounded-lg bg-white overflow-hidden">
            <VEntityContainer>
              <VEntity
                v-for="item in filteredMissingModels"
                :key="item.name"
                :class="{
                  ':uno: bg-orange-50/40': missingActionFor(item.name) === 'disable',
                  ':uno: bg-red-50/40': missingActionFor(item.name) === 'delete',
                }"
              >
                <template #start>
                  <VEntityField
                    :title="item.displayName || item.modelId"
                    :description="`供应商模型 ID: ${item.modelId} · 内部模型 ID: ${item.name}`"
                  />
                </template>
                <template #end>
                  <div class=":uno: flex flex-col gap-2 items-end" @click.stop>
                    <div class=":uno: flex flex-wrap gap-1.5 items-center justify-end">
                      <VTag>{{ modelTypeLabel(item.modelType) }}</VTag>
                      <VTag v-if="item.likelyManual" color="primary">手动添加</VTag>
                      <VTag v-else color="warning">远端未返回</VTag>
                      <VTag v-if="item.enabled === false">已禁用</VTag>
                      <VTag
                        v-for="slot in item.referencedDefaultSlots || []"
                        :key="slot"
                        color="danger"
                      >
                        {{ formatDefaultSlotLabel(slot) }}
                      </VTag>
                    </div>
                    <div
                      class=":uno: border border-gray-200 rounded-md bg-white inline-flex overflow-hidden"
                    >
                      <button
                        type="button"
                        class=":uno: text-xs px-2.5 py-1 border-r border-gray-200 cursor-pointer transition"
                        :class="
                          missingActionFor(item.name) === 'ignore'
                            ? ':uno: bg-gray-100 text-gray-900 font-medium'
                            : ':uno: text-gray-500 hover:bg-gray-50'
                        "
                        @click="setMissingAction(item.name, 'ignore')"
                      >
                        忽略
                      </button>
                      <button
                        type="button"
                        class=":uno: text-xs px-2.5 py-1 border-r border-gray-200 cursor-pointer transition"
                        :class="
                          missingActionFor(item.name) === 'disable'
                            ? ':uno: bg-orange-100 text-orange-800 font-medium'
                            : ':uno: text-gray-500 hover:bg-gray-50'
                        "
                        @click="setMissingAction(item.name, 'disable')"
                      >
                        禁用
                      </button>
                      <button
                        type="button"
                        class=":uno: text-xs px-2.5 py-1 cursor-pointer transition"
                        :class="
                          missingActionFor(item.name) === 'delete'
                            ? ':uno: bg-red-100 text-red-700 font-medium'
                            : ':uno: text-gray-500 hover:bg-gray-50'
                        "
                        @click="setMissingAction(item.name, 'delete')"
                      >
                        删除
                      </button>
                    </div>
                  </div>
                </template>
              </VEntity>
            </VEntityContainer>
          </div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class=":uno: flex flex-col gap-3 w-full sm:flex-row sm:items-center sm:justify-between">
        <div class=":uno: text-xs text-gray-500 flex flex-wrap gap-1.5 items-center">
          <template v-if="totalPlannedActions > 0">
            <span>待执行：</span>
            <button
              v-if="plannedCreateCount > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'new'"
            >
              <VTag color="primary">新增 {{ plannedCreateCount }}</VTag>
            </button>
            <button
              v-if="plannedUpdateCount > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'changed'"
            >
              <VTag color="warning">更新 {{ plannedUpdateCount }}</VTag>
            </button>
            <button
              v-if="plannedEnableCount > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'disabled'"
            >
              <VTag color="primary">启用 {{ plannedEnableCount }}</VTag>
            </button>
            <button
              v-if="plannedDisableItems.length > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'missing'"
            >
              <VTag color="warning">禁用 {{ plannedDisableItems.length }}</VTag>
            </button>
            <button
              v-if="plannedDeleteItems.length > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'missing'"
            >
              <VTag color="danger">删除 {{ plannedDeleteItems.length }}</VTag>
            </button>
          </template>
          <span v-else>暂未选择同步操作</span>
          <span v-if="selectedCreatesNeedAdapter" class=":uno: text-orange-600">
            · 请为新增模型选择调用接口
          </span>
        </div>
        <VSpace>
          <VButton
            color="neutral"
            variant="solid"
            :loading="isSyncing"
            :disabled="
              totalPlannedActions === 0 ||
              selectedCreatesNeedAdapter ||
              isSyncing ||
              isRefreshingCatalog
            "
            @click="handleSyncClick"
          >
            {{ totalPlannedActions > 0 ? `执行同步 (${totalPlannedActions})` : '执行同步' }}
          </VButton>
          <VButton @click="modal?.close()">关闭</VButton>
        </VSpace>
      </div>
    </template>
  </VModal>
</template>
