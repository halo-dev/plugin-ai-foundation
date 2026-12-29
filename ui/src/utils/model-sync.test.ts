import type { DiscoveredModel } from '@/composables/use-models-fetch'
import {
  classifyDiscoveryModel,
  formatDefaultSlotLabel,
  formatRecommendedActionLabel,
  formatSyncFieldLabel,
  formatSyncFieldValue,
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
    expect(syncSummary.detailLines).toEqual(['bad: Not found'])

    const batchSummary = summarizeBatchResponse('delete', {
      action: 'delete',
      succeeded: ['m1', 'm2'],
      failed: [],
    })
    expect(batchSummary.summaryText).toBe('成功删除 2 个模型')
    expect(batchSummary.hasFailures).toBe(false)
  })
})
