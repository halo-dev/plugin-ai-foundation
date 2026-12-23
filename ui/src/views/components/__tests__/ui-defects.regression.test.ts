import type { AiModel, AiProvider, UsageTrendPoint } from '@/api/generated'
import { AiModelSpecModelTypeEnum } from '@/api/generated'
import { isEnabledTestableModel, type WorkbenchMessage } from '@/utils/model-test-workbench'
import ProviderList from '@/views/components/ProviderList.vue'
import UsageStackedChart from '@/views/components/usage/UsageStackedChart.vue'
import ChatMessageItem from '@/views/components/workbench/ChatMessageItem.vue'
import EmbeddingTestPanel from '@/views/components/workbench/EmbeddingTestPanel.vue'
import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, ref } from 'vue'

const providersRef = ref<AiProvider[] | undefined>([])
const selectedProviderRef = ref<string | undefined>('provider-a')

vi.mock('@/composables/use-providers-fetch', () => ({
  useProvidersFetch: () => ({
    data: providersRef,
    isLoading: ref(false),
  }),
}))

vi.mock('@/composables/use-provider-state', () => ({
  useProviderQueryState: () => ({
    selectedProvider: selectedProviderRef,
  }),
}))

vi.mock('@halo-dev/components', () => {
  const Stub = {
    template: '<div><slot /><slot name="header" /><slot name="icon" /></div>',
  }
  return {
    IconAddCircle: Stub,
    VButton: Stub,
    VCard: Stub,
    VEmpty: Stub,
    VLoading: Stub,
    VTag: Stub,
  }
})

describe('Console UI defect regressions', () => {
  beforeEach(() => {
    providersRef.value = []
    selectedProviderRef.value = 'provider-a'
  })

  it('recognizes all enabled model types as testable in the workbench', () => {
    const makeModel = (modelType: AiModel['spec']['modelType'], enabled = true): AiModel => ({
      apiVersion: 'aifoundation.halo.run/v1alpha1',
      kind: 'AiModel',
      metadata: { name: `model-${modelType}` },
      spec: {
        providerName: 'provider-a',
        modelId: 'm',
        displayName: 'M',
        enabled,
        modelType,
      },
    })

    expect(isEnabledTestableModel(makeModel(AiModelSpecModelTypeEnum.Language))).toBe(true)
    expect(isEnabledTestableModel(makeModel(AiModelSpecModelTypeEnum.Embedding))).toBe(true)
    expect(isEnabledTestableModel(makeModel(AiModelSpecModelTypeEnum.Rerank))).toBe(true)
    expect(isEnabledTestableModel(makeModel(AiModelSpecModelTypeEnum.ImageGeneration))).toBe(true)
    expect(isEnabledTestableModel(makeModel(AiModelSpecModelTypeEnum.Decision))).toBe(true)
    expect(isEnabledTestableModel(makeModel(AiModelSpecModelTypeEnum.Language, false))).toBe(false)
  })

  it('positions UsageStackedChart warning cap above the sum of stacked segments', () => {
    const point: UsageTrendPoint = {
      bucketStart: '2026-01-01T00:00:00Z',
      resolution: 'DAY',
      callCount: 2,
      inputTokens: 50,
      outputTokens: 50,
      accountedTotalTokens: 100,
      partialUsageCalls: 1,
      complete: true,
    }

    const wrapper = mount(UsageStackedChart, {
      props: {
        points: [point],
        metric: 'tokens',
        labelOf: (key: string) => key,
        from: '2026-01-01T00:00:00Z',
        to: '2026-01-02T00:00:00Z',
        timeZone: 'UTC',
      },
    })

    const segmentRects = wrapper.findAll('rect.usage-segment')
    expect(segmentRects).toHaveLength(2)
    const topOfStack = Math.min(...segmentRects.map((rect) => Number(rect.attributes('y'))))
    const warningRect = wrapper
      .findAll('rect')
      .find((rect) => rect.attributes('fill') === 'var(--ui-color-warning)')
    expect(warningRect).toBeDefined()
    expect(Number(warningRect!.attributes('y'))).toBeLessThanOrEqual(topOfStack)
  })

  it('clamps negative cosine similarity bar width to 0%', () => {
    const wrapper = mount(EmbeddingTestPanel, {
      props: {
        inputs: 'a\nb',
        result: {
          embeddingsCount: 2,
          firstPairSimilarity: -0.42,
          embeddings: [],
        },
        isLoading: false,
        disabled: false,
      },
    })

    const bar = wrapper.find('.bg-teal-600')
    expect(bar.attributes('style')).toContain('width: 0%')
  })

  it('clears selectedProvider when providers list becomes empty', async () => {
    providersRef.value = [
      {
        apiVersion: 'aifoundation.halo.run/v1alpha1',
        kind: 'AiProvider',
        metadata: { name: 'provider-a' },
        spec: {
          providerType: 'openai',
          displayName: 'OpenAI',
        },
      },
    ]
    selectedProviderRef.value = 'provider-a'

    const wrapper = mount(ProviderList, {
      global: {
        stubs: {
          ProviderCreationModal: true,
          ProviderListItem: true,
        },
      },
    })

    expect(selectedProviderRef.value).toBe('provider-a')
    providersRef.value = []
    await nextTick()
    expect(selectedProviderRef.value).toBeUndefined()
    wrapper.unmount()
  })

  it('keeps file-only user messages out of assistant markdown and exposes keyboard focus actions', () => {
    const fileOnlyUserMessage: WorkbenchMessage = {
      id: 'u-1',
      role: 'user',
      content: '',
      files: [{ id: 'f-1', title: 'photo.png', mediaType: 'image/png', url: 'https://example.com/a.png' }],
    }
    const userWrapper = mount(ChatMessageItem, {
      props: {
        message: fileOnlyUserMessage,
        index: 0,
      },
    })
    expect(userWrapper.find('.ai-markdown').exists()).toBe(false)
    userWrapper.unmount()

    const assistantMessage: WorkbenchMessage = {
      id: 'a-1',
      role: 'assistant',
      content: 'Hello',
      state: 'done',
    }
    const assistantWrapper = mount(ChatMessageItem, {
      props: {
        message: assistantMessage,
        index: 1,
      },
    })
    const actionBar = assistantWrapper.find('.group-hover\\:opacity-100')
    expect(actionBar.exists()).toBe(true)
    expect(actionBar.classes()).toContain('focus-within:opacity-100')
    assistantWrapper.unmount()
  })
})
