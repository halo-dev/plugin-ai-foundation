import type { DiscoveredModel } from '@/composables/use-models-fetch'
import type { DiscoveredModelProfile } from '@/utils/model'
import {
  buildModelSyncPayload,
  classifyDiscoveryModel,
  defaultModelSyncSelected,
  featureChangeTokens,
  formatDefaultSlotLabel,
  formatDetailToastMessage,
  formatRecommendedActionLabel,
  formatSyncFieldLabel,
  formatSyncFieldValue,
  matchesModelKeyword,
  referencedDefaultSlotsForModel,
  summarizeBatchResponse,
  summarizeSyncResponse,
} from '@/utils/model-sync'
import { describe, expect, it } from 'vitest'

function baseModel(overrides: Partial<DiscoveredModel> = {}): DiscoveredModel {
  return {
    modelId: 'gpt-4o',
    displayName: 'GPT-4o',
    name: '',
    modelType: 'language',
    adapterType: 'openai-chat',
    features: ['streaming'],
    source: 'remote',
    confidence: 'high',
    ...overrides,
  }
}

describe('model-sync utilities', () => {
  it('classifies discovered models orthogonally by local enabled state and syncStatus', () => {
    expect(classifyDiscoveryModel(baseModel({ syncStatus: 'new' }))).toBe('new')
    expect(
      classifyDiscoveryModel(
        baseModel({
          syncStatus: 'changed',
          localModel: { name: 'm1', displayName: 'M1', enabled: true, modelType: 'language' },
        }),
      ),
    ).toBe('changed')
    expect(
      classifyDiscoveryModel(
        baseModel({
          syncStatus: 'up-to-date',
          localModel: { name: 'm1', displayName: 'M1', enabled: true, modelType: 'language' },
        }),
      ),
    ).toBe('upToDate')
    expect(
      classifyDiscoveryModel(
        baseModel({
          syncStatus: 'changed',
          localModel: { name: 'm1', displayName: 'M1', enabled: false, modelType: 'language' },
        }),
      ),
    ).toBe('disabled')
  })

  it('formats field labels, streaming values, and recommended actions cleanly', () => {
    expect(formatSyncFieldLabel('capabilities.language')).toBe('语言能力')
    expect(formatSyncFieldLabel('streaming')).toBe('流式输出')
    expect(formatSyncFieldValue('streaming', 'false')).toBe('不支持')
    expect(formatSyncFieldValue('streaming', 'true')).toBe('支持')
    expect(formatSyncFieldValue('modelType', 'language')).toBe('语言模型')
    expect(formatSyncFieldValue('features', 'streaming,tool-call')).toBe('流式输出、工具调用')
    expect(formatSyncFieldValue('features', '')).toBe('无')
    expect(
      formatSyncFieldValue('adapterType', 'openai-chat', {
        adapters: [{ adapterType: 'openai-chat', displayName: 'OpenAI Chat' }],
      }),
    ).toBe('OpenAI Chat')
    expect(formatRecommendedActionLabel('update')).toBe('建议更新')
    expect(formatRecommendedActionLabel('enable')).toBe('建议启用')
  })

  it('finds referenced default slots for a model name', () => {
    const slots = referencedDefaultSlotsForModel('m-lang', {
      languageModelName: 'm-lang',
      decisionModelName: 'm-lang',
      embeddingModelName: 'm-emb',
    })
    expect(slots).toEqual(['language', 'decision'])
    expect(slots.map(formatDefaultSlotLabel)).toEqual(['默认语言模型', '默认决策模型'])
  })

  it('summarizes sync and batch responses including failures', () => {
    const syncSummary = summarizeSyncResponse({
      created: ['m1'],
      updated: ['m2'],
      disabled: ['m3'],
      skipped: [{ modelId: 'dup', action: 'create', reason: 'Model already exists' }],
      failed: [{ modelId: 'bad', action: 'update', message: 'Not found' }],
    })
    expect(syncSummary.summaryText).toContain('新增 1')
    expect(syncSummary.summaryText).toContain('更新 1')
    expect(syncSummary.summaryText).toContain('禁用 1')
    expect(syncSummary.summaryText).toContain('跳过 1')
    expect(syncSummary.summaryText).toContain('失败 1')
    expect(syncSummary.hasFailures).toBe(true)
    expect(syncSummary.detailLines).toEqual(['bad: Not found', '跳过 dup: Model already exists'])

    const batchSummary = summarizeBatchResponse('delete', {
      action: 'delete',
      succeeded: ['m1', 'm2'],
      failed: [],
    })
    expect(batchSummary.summaryText).toBe('成功删除 2 个模型')
    expect(batchSummary.hasFailures).toBe(false)
  })

  it('preselects importable new and changed models while keeping disabled and missing conservative', () => {
    expect(defaultModelSyncSelected(baseModel({ syncStatus: 'new' }), 'openai-chat')).toBe(true)
    expect(defaultModelSyncSelected(baseModel({ syncStatus: 'new' }), undefined)).toBe(false)
    expect(
      defaultModelSyncSelected(
        baseModel({
          syncStatus: 'changed',
          localModel: { name: 'm1', displayName: 'M1', enabled: true, modelType: 'language' },
        }),
      ),
    ).toBe(true)
    expect(
      defaultModelSyncSelected(
        baseModel({
          syncStatus: 'up-to-date',
          localModel: { name: 'm1', displayName: 'M1', enabled: true, modelType: 'language' },
        }),
      ),
    ).toBe(false)
    expect(
      defaultModelSyncSelected(
        baseModel({
          syncStatus: 'changed',
          localModel: { name: 'm1', displayName: 'M1', enabled: false, modelType: 'language' },
        }),
      ),
    ).toBe(false)
    expect(
      defaultModelSyncSelected(
        baseModel({
          syncStatus: 'changed',
          localModel: { name: 'm1', displayName: 'M1', enabled: true, modelType: 'language' },
          changes: [
            {
              field: 'modelType',
              localValue: 'embedding',
              discoveredValue: 'language',
              protectedByManualOverride: false,
              impact: 'breaking',
            },
          ],
        }),
      ),
    ).toBe(false)
    expect(
      defaultModelSyncSelected(
        baseModel({
          syncStatus: 'changed',
          localModel: { name: 'm1', displayName: 'M1', enabled: true, modelType: 'language' },
          changes: [
            {
              field: 'displayName',
              localValue: 'Local',
              discoveredValue: 'gpt-4o',
              protectedByManualOverride: true,
              impact: 'overwrite-manual',
            },
          ],
        }),
      ),
    ).toBe(false)
  })

  it('marks only newly discovered features as added tokens', () => {
    expect(featureChangeTokens('streaming', 'streaming,tool-call,structured-output')).toEqual([
      { label: '流式输出', added: false },
      { label: '工具调用', added: true },
      { label: '结构化输出', added: true },
    ])
    expect(featureChangeTokens('streaming', '')).toEqual([])
  })

  it('builds sync payloads from explicit draft overrides without counting stale ids', () => {
    const newResolved = baseModel({ modelId: 'new-1', displayName: 'New One', syncStatus: 'new' })
    const newMissingAdapter = baseModel({
      modelId: 'new-2',
      displayName: 'New Two',
      syncStatus: 'new',
      adapterType: undefined,
    })
    const changed = baseModel({
      modelId: 'chg-1',
      syncStatus: 'changed',
      localModel: { name: 'local-chg', displayName: 'Local', enabled: true, modelType: 'language' },
    })
    const disabled = baseModel({
      modelId: 'dis-1',
      syncStatus: 'changed',
      localModel: {
        name: 'local-dis',
        displayName: 'Disabled',
        enabled: false,
        modelType: 'language',
      },
    })
    const profiles: Record<string, DiscoveredModelProfile> = {
      'new-1': { modelType: 'language', adapterType: 'openai-chat', features: ['streaming'] },
      'new-2': { modelType: 'language', features: ['streaming'] },
    }

    const payload = buildModelSyncPayload({
      newModels: [newResolved, newMissingAdapter],
      changedModels: [changed],
      disabledModels: [disabled],
      missingModels: [
        { name: 'gone-1', modelId: 'gone-1', modelType: 'language' },
        { name: 'gone-2', modelId: 'gone-2', modelType: 'language' },
      ],
      drafts: {
        'new-1': { selected: false },
        'new-2': { selected: true },
        'chg-1': {
          updateOptions: {
            syncDisplayName: true,
            overwriteManualCapabilities: false,
            syncStructure: false,
          },
        },
        'dis-1': { selected: true, alsoSync: true },
        stale: { selected: true },
      },
      missingActions: { 'gone-1': 'disable', 'gone-2': 'delete' },
      profileFor: (model) => profiles[model.modelId] || { modelType: 'language', features: [] },
      manualConstraintsFor: () => undefined,
    })

    expect(payload.create.map((item) => item.modelId)).toEqual(['new-2'])
    expect(payload.create[0].adapterType).toBeUndefined()
    expect(payload.update).toEqual([
      {
        name: 'local-chg',
        modelId: 'chg-1',
        syncDisplayName: true,
        overwriteManualCapabilities: false,
        syncStructure: false,
      },
      {
        name: 'local-dis',
        modelId: 'dis-1',
        syncDisplayName: false,
        overwriteManualCapabilities: false,
        syncStructure: false,
      },
    ])
    expect(payload.enableNames).toEqual(['local-dis'])
    expect(payload.disableNames).toEqual(['gone-1'])
    expect(payload.deleteNames).toEqual(['gone-2'])
  })

  it('matches model keywords by case-insensitive substring without fuzzy false positives', () => {
    expect(matchesModelKeyword('gpt-4.1', ['gpt-4o-mini'])).toBe(false)
    expect(matchesModelKeyword('gpt-4.1', ['gpt-4.1-mini'])).toBe(true)
    expect(matchesModelKeyword('GPT-4.1', [null, undefined, 'Local GPT-4.1 Pro'])).toBe(true)
    expect(matchesModelKeyword('  ', ['anything'])).toBe(true)
    expect(matchesModelKeyword('   ', [])).toBe(true)
    expect(matchesModelKeyword('legacy', [null, undefined])).toBe(false)
  })

  it('formats toast detail lines with Chinese separators on a single line', () => {
    const msg = formatDetailToastMessage('同步完成：跳过 2', [
      '跳过 m1: reason one',
      '跳过 m2: reason two',
    ])
    expect(msg).toBe('同步完成：跳过 2；跳过 m1: reason one；跳过 m2: reason two')
    expect(msg).not.toContain('\n')
    expect(formatDetailToastMessage('同步完成', [])).toBe('同步完成')
  })
})
