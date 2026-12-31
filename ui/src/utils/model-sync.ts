import type {
  DefaultModelSlots,
  MissingLocalModelItem,
  ModelBatchActionRequestActionEnum,
  ModelBatchActionResponse,
  ModelParameterConstraints,
  ModelSyncCreateItem,
  ModelSyncFieldChange,
  ProviderModelsSyncRequest,
  ProviderModelsSyncResponse,
  ProviderTypeInfo,
} from '@/api/generated'
import { DiscoveredModelItemSyncStatusEnum } from '@/api/generated'
import type { DiscoveredModel } from '@/composables/use-models-fetch'
import { modelFeatureLabel, modelTypeLabel } from '@/types'
import type { DiscoveredModelProfile } from './model'

export type DiscoverySyncTab = 'new' | 'changed' | 'disabled' | 'upToDate' | 'missing'

export type MissingModelAction = 'ignore' | 'disable' | 'delete'

export interface ModelSyncUpdateOptions {
  syncDisplayName: boolean
  overwriteManualCapabilities: boolean
  syncStructure: boolean
}

export function defaultModelSyncUpdateOptions(): ModelSyncUpdateOptions {
  return {
    syncDisplayName: false,
    overwriteManualCapabilities: false,
    syncStructure: false,
  }
}

export interface ModelSyncDraft {
  selected?: boolean
  alsoSync?: boolean
  updateOptions?: ModelSyncUpdateOptions
}

export function defaultModelSyncSelected(
  model: DiscoveredModel,
  resolvedAdapterType?: string | null,
): boolean {
  const kind = classifyDiscoveryModel(model)
  if (kind === 'new') return Boolean(resolvedAdapterType)
  if (kind === 'changed') {
    return !model.changes?.length || model.changes.some((change) => change.impact === 'safe')
  }
  return false
}

export function updateOptionsForDraft(draft?: ModelSyncDraft): ModelSyncUpdateOptions {
  return draft?.updateOptions || defaultModelSyncUpdateOptions()
}

export function matchesModelKeyword(
  query: string | undefined,
  fields: Array<string | null | undefined>,
): boolean {
  const q = (query || '').trim().toLowerCase()
  if (!q) return true
  return fields.some((field) => !!field && field.toLowerCase().includes(q))
}

export function matchesDiscoveredModelKeyword(model: DiscoveredModel, query: string): boolean {
  return matchesModelKeyword(query, [
    model.modelId,
    model.displayName,
    model.localModel?.displayName,
    model.localModel?.name,
  ])
}

export function matchesMissingModelKeyword(item: MissingLocalModelItem, query: string): boolean {
  return matchesModelKeyword(query, [item.modelId, item.displayName, item.name])
}

export function formatDetailToastMessage(summary: string, detailLines: string[]): string {
  if (!detailLines.length) return summary
  return `${summary}；${detailLines.join('；')}`
}

export function featureChangeTokens(
  localValue?: string | null,
  discoveredValue?: string | null,
): { label: string; added: boolean }[] {
  const localItems = new Set(
    (localValue || '')
      .split(',')
      .map((item) => item.trim())
      .filter(Boolean),
  )
  const remoteItems = (discoveredValue || '')
    .split(',')
    .map((item) => item.trim())
    .filter(Boolean)
  if (!remoteItems.length) return []
  return remoteItems.map((item) => ({
    label: modelFeatureLabel(item),
    added: !localItems.has(item),
  }))
}

export interface BuildModelSyncPayloadInput {
  newModels: DiscoveredModel[]
  changedModels: DiscoveredModel[]
  disabledModels: DiscoveredModel[]
  missingModels: MissingLocalModelItem[]
  drafts: Record<string, ModelSyncDraft>
  missingActions: Record<string, MissingModelAction>
  profileFor: (model: DiscoveredModel) => DiscoveredModelProfile
  manualConstraintsFor: (model: DiscoveredModel) => ModelParameterConstraints | undefined
}

export function buildModelSyncPayload(
  input: BuildModelSyncPayloadInput,
): Required<ProviderModelsSyncRequest> {
  const { drafts, missingActions, profileFor } = input
  const isSelected = (model: DiscoveredModel) => {
    const draft = drafts[model.modelId]
    return draft?.selected ?? defaultModelSyncSelected(model, profileFor(model).adapterType)
  }
  const updateItem = (model: DiscoveredModel) => {
    const opts = updateOptionsForDraft(drafts[model.modelId])
    return {
      name: model.localModel!.name!,
      modelId: model.modelId,
      syncDisplayName: opts.syncDisplayName,
      overwriteManualCapabilities: opts.overwriteManualCapabilities,
      syncStructure: opts.syncStructure,
    }
  }

  const create: ModelSyncCreateItem[] = input.newModels.filter(isSelected).map((model) => {
    const profile = profileFor(model)
    return {
      modelId: model.modelId,
      displayName: model.displayName || model.modelId,
      modelType: profile.modelType,
      adapterType: profile.adapterType,
      features: profile.features,
      parameterConstraints: input.manualConstraintsFor(model),
    }
  })

  const update = [
    ...input.changedModels
      .filter(isSelected)
      .filter((model) => model.localModel?.name)
      .map(updateItem),
    ...input.disabledModels
      .filter((model) => isSelected(model) && drafts[model.modelId]?.alsoSync)
      .filter((model) => model.localModel?.name)
      .map(updateItem),
  ]

  const enableNames = input.disabledModels
    .filter(isSelected)
    .map((model) => model.localModel?.name)
    .filter((name): name is string => Boolean(name))
  const disableNames = input.missingModels
    .filter((item) => item.name && missingActions[item.name] === 'disable')
    .map((item) => item.name!)
  const deleteNames = input.missingModels
    .filter((item) => item.name && missingActions[item.name] === 'delete')
    .map((item) => item.name!)

  return { create, update, enableNames, disableNames, deleteNames }
}

export function classifyDiscoveryModel(
  model: DiscoveredModel,
): Exclude<DiscoverySyncTab, 'missing'> {
  if (model.localModel && model.localModel.enabled === false) {
    return 'disabled'
  }
  if (model.syncStatus === DiscoveredModelItemSyncStatusEnum.Changed) {
    return 'changed'
  }
  if (model.syncStatus === DiscoveredModelItemSyncStatusEnum.UpToDate) {
    return 'upToDate'
  }
  return 'new'
}

const SYNC_FIELD_LABELS: Record<string, string> = {
  displayName: '显示名称',
  modelType: '模型类型',
  adapterType: '调用接口',
  streaming: '流式输出',
  features: '特性标签',
  'capabilities.language': '语言能力',
  'capabilities.imageGeneration': '图像能力',
  catalogParameters: '目录参数约束',
}

export function formatSyncFieldLabel(field?: string): string {
  if (!field) return '未知字段'
  return SYNC_FIELD_LABELS[field] || field
}

export function formatSyncFieldValue(
  field: string | undefined,
  value: string | null | undefined,
  providerType?: ProviderTypeInfo,
): string {
  if (value === undefined || value === null || value === '') {
    return '无'
  }
  if (field === 'modelType') {
    return modelTypeLabel(value)
  }
  if (field === 'adapterType') {
    const adapter = providerType?.adapters?.find((item) => item.adapterType === value)
    return adapter?.displayName || value
  }
  if (field === 'streaming') {
    if (value === 'true') return '支持'
    if (value === 'false') return '不支持'
  }
  if (field === 'features') {
    const items = value
      .split(',')
      .map((item) => item.trim())
      .filter(Boolean)
    return items.length ? items.map((item) => modelFeatureLabel(item)).join('、') : '无'
  }
  return value
}

export function hasProtectedChange(changes?: ModelSyncFieldChange[]): boolean {
  return !!changes?.some((change) => change.protectedByManualOverride)
}

export function hasBreakingChange(changes?: ModelSyncFieldChange[]): boolean {
  return !!changes?.some((change) => change.impact === 'breaking')
}

export function hasDisplayNameChange(changes?: ModelSyncFieldChange[]): boolean {
  return !!changes?.some((change) => change.field === 'displayName')
}

export function hasManualCapabilityChange(changes?: ModelSyncFieldChange[]): boolean {
  return !!changes?.some(
    (change) => change.protectedByManualOverride && change.field !== 'displayName',
  )
}

const RECOMMENDED_ACTION_LABELS: Record<string, string> = {
  create: '建议导入',
  update: '建议更新',
  enable: '建议启用',
  none: '无需同步',
}

export function formatRecommendedActionLabel(action?: string | null): string {
  if (!action) return ''
  return RECOMMENDED_ACTION_LABELS[action] || ''
}

const DEFAULT_SLOT_LABELS: Record<string, string> = {
  language: '默认语言模型',
  embedding: '默认 Embedding 模型',
  rerank: '默认 Rerank 模型',
  'image-generation': '默认图像生成模型',
  decision: '默认决策模型',
}

export function formatDefaultSlotLabel(slot: string): string {
  return DEFAULT_SLOT_LABELS[slot] || slot
}

export function referencedDefaultSlotsForModel(
  modelName: string | undefined,
  slots?: DefaultModelSlots,
): string[] {
  if (!modelName || !slots) {
    return []
  }
  const refs: string[] = []
  if (slots.languageModelName === modelName) refs.push('language')
  if (slots.embeddingModelName === modelName) refs.push('embedding')
  if (slots.rerankModelName === modelName) refs.push('rerank')
  if (slots.imageGenerationModelName === modelName) refs.push('image-generation')
  if (slots.decisionModelName === modelName) refs.push('decision')
  return refs
}

export function summarizeSyncResponse(response: ProviderModelsSyncResponse) {
  const parts: string[] = []
  const created = response.created?.length || 0
  const updated = response.updated?.length || 0
  const enabled = response.enabled?.length || 0
  const disabled = response.disabled?.length || 0
  const deleted = response.deleted?.length || 0
  const skipped = response.skipped || []
  const failed = response.failed || []

  if (created > 0) parts.push(`新增 ${created}`)
  if (updated > 0) parts.push(`更新 ${updated}`)
  if (enabled > 0) parts.push(`启用 ${enabled}`)
  if (disabled > 0) parts.push(`禁用 ${disabled}`)
  if (deleted > 0) parts.push(`删除 ${deleted}`)
  if (skipped.length > 0) parts.push(`跳过 ${skipped.length}`)
  if (failed.length > 0) parts.push(`失败 ${failed.length}`)

  const summaryText = parts.length > 0 ? `同步完成：${parts.join('，')}` : '同步完成，无变更'
  const detailLines = [
    ...failed.map(
      (item) => `${item.modelId || item.name || '未知模型'}: ${item.message || '执行失败'}`,
    ),
    ...skipped.map(
      (item) => `跳过 ${item.modelId || item.name || '未知模型'}: ${item.reason || '无需变更'}`,
    ),
  ]

  return {
    summaryText,
    hasWarnings: failed.length > 0 || skipped.length > 0,
    hasFailures: failed.length > 0,
    changedCount: created + updated + enabled + disabled + deleted,
    detailLines,
  }
}

const BATCH_ACTION_LABELS: Record<ModelBatchActionRequestActionEnum, string> = {
  enable: '启用',
  disable: '禁用',
  delete: '删除',
}

export function summarizeBatchResponse(
  action: ModelBatchActionRequestActionEnum,
  response: ModelBatchActionResponse,
) {
  const label = BATCH_ACTION_LABELS[action] || action
  const succeeded = response.succeeded?.length || 0
  const failed = response.failed || []
  const detailLines = failed.map((item) => `${item.name || '未知模型'}: ${item.message || '失败'}`)

  if (failed.length > 0) {
    return {
      summaryText: `批量${label}完成：成功 ${succeeded} 个，失败 ${failed.length} 个`,
      hasFailures: true,
      succeeded,
      detailLines,
    }
  }
  return {
    summaryText: `成功${label} ${succeeded} 个模型`,
    hasFailures: false,
    succeeded,
    detailLines,
  }
}
