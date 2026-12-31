import { aiConsoleApiClient } from '@/api'
import type {
  AiProvider,
  MissingLocalModelItem,
  ModelCatalogStatus,
  ModelParameterConstraints,
  ProviderTypeInfo,
} from '@/api/generated'
import type { DiscoveredModel } from '@/composables/use-models-fetch'
import { featureConstraints, featuresWithConstraints } from '@/utils/model-feature-support'
import { Dialog } from '@halo-dev/components'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import ProviderModelsDiscoveryModal from './ProviderModelsDiscoveryModal.vue'

const discoveryData = ref<{
  models: DiscoveredModel[]
  missingModels?: MissingLocalModelItem[]
  catalog?: ModelCatalogStatus
}>({ models: [] })
const refetchModels = vi.fn()
const providerTypes = ref<ProviderTypeInfo[]>([])
const catalogStatus = ref<ModelCatalogStatus>({ available: true })
const isLoadingModels = ref(false)

vi.mock('@/api', () => ({
  aiConsoleApiClient: {
    provider: { refreshModelCatalog: vi.fn(), syncProviderModels: vi.fn() },
    model: { createModel: vi.fn(), updateModel: vi.fn() },
  },
}))
vi.mock('@/composables/use-models-fetch', () => ({
  QK_MODELS: 'models',
  QK_DISCOVERED_MODELS: 'discovered-models',
  useDiscoverModelsFetch: () => ({
    data: discoveryData,
    isLoading: isLoadingModels,
    refetch: refetchModels,
  }),
  useModelCatalogStatusFetch: () => ({ data: catalogStatus, refetch: vi.fn() }),
}))
vi.mock('@/composables/use-provider-types-fetch', () => ({
  useProviderTypesFetch: () => ({
    data: providerTypes,
    isLoading: ref(false),
    isError: ref(false),
  }),
}))
vi.mock('@tanstack/vue-query', () => ({ useQueryClient: () => ({ invalidateQueries: vi.fn() }) }))
vi.mock('@/utils/focus', () => ({ setFocus: vi.fn() }))
vi.mock('@halo-dev/components', async () => {
  const { defineComponent: def, h: render } = await import('vue')
  const container = def({
    setup(_, { slots, expose }) {
      expose({ close: vi.fn() })
      return () =>
        render(
          'div',
          Object.values(slots).flatMap((slot) => slot?.()),
        )
    },
  })
  return {
    Dialog: { warning: vi.fn() },
    Toast: { warning: vi.fn(), success: vi.fn(), error: vi.fn() },
    VAlert: container,
    VButton: def({
      props: ['disabled', 'loading'],
      setup:
        (props, { slots }) =>
        () =>
          render('button', { disabled: props.disabled }, slots.default?.()),
    }),
    IconInformation: def({ template: '<svg />' }),
    IconRefreshLine: def({ template: '<svg />' }),
    VEmpty: container,
    VEntity: container,
    VEntityContainer: container,
    VEntityField: container,
    VLoading: container,
    VModal: container,
    VSpace: container,
    VStatusDot: container,
    VTag: def({
      props: {
        checkable: Boolean,
        checked: Boolean,
        color: String,
        variant: String,
        size: String,
      },
      emits: ['update:checked', 'click'],
      setup(props, { slots, emit }) {
        return () =>
          render(
            'span',
            {
              'data-checkable': props.checkable ? 'true' : undefined,
              'aria-pressed': props.checkable ? String(props.checked) : undefined,
              'data-color': props.color,
              onClick: (e: MouseEvent) => {
                if (props.checkable) emit('update:checked', !props.checked)
                emit('click', e)
              },
            },
            slots.default?.(),
          )
      },
    }),
    VSegmentedControl: def({
      props: ['modelValue', 'options'],
      emits: ['update:modelValue'],
      setup(props, { emit }) {
        return () =>
          render(
            'div',
            (props.options as { value: string; label: string; badge?: number }[]).map((option) =>
              render(
                'button',
                {
                  type: 'button',
                  'data-value': option.value,
                  'data-badge': option.badge !== undefined ? String(option.badge) : undefined,
                  'aria-pressed': String(props.modelValue === option.value),
                  onClick: () => emit('update:modelValue', option.value),
                },
                option.label,
              ),
            ),
          )
      },
    }),
  }
})

const tooltipStub = {
  mounted(el: HTMLElement, binding: { value: string }) {
    el.setAttribute('data-tooltip', binding.value)
  },
}

function model(
  id: string,
  features: DiscoveredModel['features'],
  overrides: Partial<DiscoveredModel> = {},
): DiscoveredModel {
  return {
    modelId: id,
    displayName: id,
    name: '',
    modelType: 'language',
    adapterType: 'openai-chat',
    features,
    source: 'rule',
    confidence: 'medium',
    syncStatus: 'new',
    ...overrides,
  }
}

function mountDiscovery() {
  const provider: AiProvider = {
    apiVersion: 'aifoundation.halo.run/v1alpha1',
    kind: 'AiProvider',
    metadata: { name: 'openai-prod' },
    spec: { providerType: 'openai', displayName: 'OpenAI', enabled: true },
  }
  return mount(ProviderModelsDiscoveryModal, {
    props: { provider },
    global: {
      stubs: {
        SearchInput: defineComponent({
          props: ['modelValue'],
          emits: ['update:modelValue'],
          setup(props, { emit }) {
            return () =>
              h('input', {
                value: props.modelValue,
                placeholder: '搜索模型名称或 ID',
                onInput: (e: Event) =>
                  emit('update:modelValue', (e.target as HTMLInputElement).value),
              })
          },
        }),
      },
      directives: { tooltip: tooltipStub },
    },
  })
}

describe('discovery catalog refresh and sync workflow', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    catalogStatus.value = { available: true }
    isLoadingModels.value = false
    discoveryData.value = {
      models: [model('edited', ['tool-call']), model('untouched', ['tool-call'])],
      missingModels: [],
    }
    providerTypes.value = [
      {
        providerType: 'openai',
        supportedModelTypes: ['language'],
        supportedFeatures: ['tool-call', 'reasoning'],
        adapters: [
          {
            adapterType: 'openai-chat',
            modelType: 'language',
            supportedFeatures: ['tool-call', 'reasoning'],
          },
        ],
      },
    ]
    vi.mocked(aiConsoleApiClient.provider.refreshModelCatalog).mockResolvedValue({
      data: { available: true },
    } as never)
    vi.mocked(aiConsoleApiClient.provider.syncProviderModels).mockResolvedValue({
      data: {
        providerName: 'openai-prod',
        created: ['m1', 'm2'],
        updated: [],
        enabled: [],
        disabled: [],
        deleted: [],
        skipped: [],
        failed: [],
      },
    } as never)
    refetchModels.mockImplementation(async () => {
      discoveryData.value = {
        models: [model('edited', ['tool-call', 'reasoning']), model('untouched', ['reasoning'])],
        missingModels: [],
      }
    })
  })

  it('updates untouched recommendations, preserves manual deselection, and syncs only on request', async () => {
    const wrapper = mountDiscovery()
    const buttons = (label: string) =>
      wrapper.findAll('button').filter((button) => button.text().trim() === label)
    const featureTags = (label: string) =>
      wrapper.findAll('[data-checkable="true"]').filter((tag) => tag.text().trim() === label)
    expect(
      (wrapper.get('input[aria-label="选择 edited"]').element as HTMLInputElement).checked,
    ).toBe(true)
    expect(
      (wrapper.get('input[aria-label="选择 untouched"]').element as HTMLInputElement).checked,
    ).toBe(true)
    await featureTags('工具调用')[0].trigger('click')
    await wrapper.get('button[aria-label="刷新能力目录"]').trigger('click')
    await flushPromises()

    expect(featureTags('工具调用')[0].attributes('aria-pressed')).toBe('false')
    expect(featureTags('推理')[0].attributes('aria-pressed')).toBe('true')
    expect(featureTags('推理')[1].attributes('aria-pressed')).toBe('true')
    expect(aiConsoleApiClient.provider.syncProviderModels).not.toHaveBeenCalled()

    await buttons('执行同步 (2)')[0].trigger('click')
    await flushPromises()
    expect(aiConsoleApiClient.provider.syncProviderModels).toHaveBeenCalledTimes(1)
    const payload = vi.mocked(aiConsoleApiClient.provider.syncProviderModels).mock.calls[0][0]
      .providerModelsSyncRequest
    expect(payload.create).toHaveLength(2)
    expect(payload.create![0].features).toEqual(['reasoning'])
    expect(payload.create![0].parameterConstraints).toEqual({ toolCalling: false })
    expect(payload.create![1].features).toEqual(['reasoning'])
    wrapper.unmount()
  })

  it('toggles feature VTag without changing row selection', async () => {
    discoveryData.value = {
      models: [model('edited', ['tool-call'])],
      missingModels: [],
    }
    const wrapper = mountDiscovery()
    const rowCheckbox = wrapper.get('input[aria-label="选择 edited"]')
    expect((rowCheckbox.element as HTMLInputElement).checked).toBe(true)

    const tag = wrapper
      .findAll('[data-checkable="true"]')
      .find((el) => el.text().trim() === '工具调用')!
    await tag.trigger('click')

    expect(tag.attributes('aria-pressed')).toBe('false')
    expect((rowCheckbox.element as HTMLInputElement).checked).toBe(true)
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '执行同步 (1)')).toBe(true)
    wrapper.unmount()
  })

  it('applies a background catalog update after the initial discovery finishes', async () => {
    isLoadingModels.value = true
    const wrapper = mountDiscovery()
    catalogStatus.value = { available: true, fetchedAt: '2026-10-26T11:00:00Z' }
    await flushPromises()
    expect(refetchModels).not.toHaveBeenCalled()

    isLoadingModels.value = false
    await flushPromises()
    expect(refetchModels).toHaveBeenCalledTimes(1)
    expect(aiConsoleApiClient.provider.syncProviderModels).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('keeps a deliberate choice after toggling back to the original recommendation', async () => {
    discoveryData.value = { models: [model('edited', ['tool-call'])], missingModels: [] }
    refetchModels.mockImplementation(async () => {
      discoveryData.value = {
        models: [model('edited', ['tool-call', 'reasoning'])],
        missingModels: [],
      }
    })
    const wrapper = mountDiscovery()
    await wrapper.get('input[aria-label="选择 edited"]').setValue(true)
    const toolButton = wrapper
      .findAll('[data-checkable="true"]')
      .find((button) => button.text().trim() === '工具调用')!
    await toolButton.trigger('click')
    await toolButton.trigger('click')
    await wrapper.get('button[aria-label="刷新能力目录"]').trigger('click')
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((button) => button.text().trim() === '执行同步 (1)')!
      .trigger('click')
    await flushPromises()

    const created = vi.mocked(aiConsoleApiClient.provider.syncProviderModels).mock.calls[0][0]
      .providerModelsSyncRequest.create![0]
    expect(created.features).toEqual(['tool-call', 'reasoning'])
    expect(created.parameterConstraints).toEqual({ toolCalling: true })
    wrapper.unmount()
  })

  it.each([
    { feature: 'tool-call', label: '工具调用', constraints: { toolCalling: false } },
    { feature: 'structured-output', label: '结构化输出', constraints: { structuredOutput: false } },
    { feature: 'reasoning', label: '推理', constraints: { reasoning: { supported: false } } },
  ] as const)(
    'persists an explicit $feature choice when refreshed recommendations agree',
    async ({ feature, label, constraints }) => {
      const supportedFeatures = ['tool-call', 'structured-output', 'reasoning'] as const
      providerTypes.value[0].supportedFeatures = [...supportedFeatures]
      providerTypes.value[0].adapters![0].supportedFeatures = [...supportedFeatures]
      discoveryData.value = { models: [model('edited', [feature])], missingModels: [] }
      refetchModels.mockImplementation(async () => {
        discoveryData.value = { models: [model('edited', [])], missingModels: [] }
      })
      const wrapper = mountDiscovery()
      await wrapper.get('input[aria-label="选择 edited"]').setValue(true)
      await wrapper
        .findAll('[data-checkable="true"]')
        .find((button) => button.text().trim() === label)!
        .trigger('click')
      await wrapper.get('button[aria-label="刷新能力目录"]').trigger('click')
      await flushPromises()
      await wrapper
        .findAll('button')
        .find((button) => button.text().trim() === '执行同步 (1)')!
        .trigger('click')
      await flushPromises()

      const created = vi.mocked(aiConsoleApiClient.provider.syncProviderModels).mock.calls[0][0]
        .providerModelsSyncRequest.create![0]
      expect(created.parameterConstraints).toEqual(constraints)
      const laterRecommendations: ModelParameterConstraints = {
        toolCalling: true,
        structuredOutput: true,
        reasoning: { supported: true },
      }
      expect(
        featuresWithConstraints(
          created.features ?? undefined,
          featureConstraints({ constraints: laterRecommendations }, created.parameterConstraints),
        ),
      ).not.toContain(feature)
      wrapper.unmount()
    },
  )

  it('groups changed and missing models and prompts confirmation before disabling a default-slot model', async () => {
    discoveryData.value = {
      models: [
        model('gpt-4o', ['tool-call'], {
          syncStatus: 'changed',
          localModel: {
            name: 'm-gpt-4o',
            displayName: 'My GPT-4o',
            enabled: true,
            modelType: 'language',
          },
          changes: [
            {
              field: 'displayName',
              localValue: 'My GPT-4o',
              discoveredValue: 'gpt-4o',
              protectedByManualOverride: true,
              impact: 'overwrite-manual',
            },
          ],
        }),
      ],
      missingModels: [
        {
          name: 'm-old',
          modelId: 'gpt-3.5',
          displayName: 'Old GPT',
          enabled: true,
          modelType: 'language',
          likelyManual: false,
          referencedDefaultSlots: ['language'],
        },
      ],
    }

    const wrapper = mountDiscovery()
    // Auto-selects 'changed' tab when 'new' is empty
    const changedTab = wrapper.get('button[data-value="changed"]')
    expect(changedTab.attributes('aria-pressed')).toBe('true')

    // Model with only manual-protected displayName diff is not preselected
    expect(
      wrapper
        .findAll('button')
        .find((b) => b.text().trim() === '执行同步')
        ?.attributes('disabled'),
    ).toBeDefined()

    // Switch to missing tab and mark 'm-old' as disable
    const missingTab = wrapper.get('button[data-value="missing"]')
    await missingTab.trigger('click')
    const disableButton = wrapper.findAll('button').find((b) => b.text().trim() === '禁用')!
    await disableButton.trigger('click')

    // Trigger sync -> should open confirmation dialog with default-slot warning
    const syncButton = wrapper.findAll('button').find((b) => b.text().trim() === '执行同步 (1)')!
    await syncButton.trigger('click')

    expect(Dialog.warning).toHaveBeenCalledTimes(1)
    const dialogArg = vi.mocked(Dialog.warning).mock.calls[0][0] as {
      description: string
      onConfirm: () => Promise<void>
    }
    expect(dialogArg.description).toContain('Old GPT（默认语言模型）')

    await dialogArg.onConfirm()
    await flushPromises()
    expect(aiConsoleApiClient.provider.syncProviderModels).toHaveBeenCalledWith({
      name: 'openai-prod',
      providerModelsSyncRequest: {
        create: [],
        update: [],
        enableNames: [],
        disableNames: ['m-old'],
        deleteNames: [],
      },
    })
    wrapper.unmount()
  })

  it('allows inspecting field diffs and override options in the disabled tab before enabling with sync', async () => {
    discoveryData.value = {
      models: [
        model('gpt-4o', ['streaming', 'tool-call'], {
          syncStatus: 'changed',
          recommendedAction: 'enable',
          localModel: {
            name: 'm-disabled-gpt-4o',
            displayName: '我的离线 GPT-4o',
            enabled: false,
            modelType: 'language',
          },
          changes: [
            {
              field: 'streaming',
              localValue: 'false',
              discoveredValue: 'true',
              protectedByManualOverride: true,
              impact: 'overwrite-manual',
            },
          ],
        }),
      ],
      missingModels: [],
    }

    const wrapper = mountDiscovery()
    const disabledTab = wrapper.get('button[data-value="disabled"]')
    expect(disabledTab.attributes('aria-pressed')).toBe('true')
    expect(wrapper.text()).toContain('建议启用')

    // Expand diff panel on disabled model and check overwrite manual capability option
    const viewDiffBtn = wrapper.findAll('button').find((b) => b.text().trim() === '查看差异')!
    await viewDiffBtn.trigger('click')
    expect(wrapper.text()).toContain('流式输出')
    expect(wrapper.text()).toContain('保留手动')

    // Select disabled model to enable, opt in to also sync, and opt in to overwrite manual capabilities
    const checkboxByLabel = (text: string) =>
      wrapper
        .findAll('label')
        .find((label) => label.text().includes(text))!
        .get('input[type="checkbox"]')
    await wrapper.get('input[aria-label="选择 我的离线 GPT-4o"]').setValue(true)
    await checkboxByLabel('启用时一并同步').setValue(true)
    await checkboxByLabel('覆盖手动能力').setValue(true)

    const syncButton = wrapper.findAll('button').find((b) => b.text().trim() === '执行同步 (1)')!
    await syncButton.trigger('click')

    expect(Dialog.warning).toHaveBeenCalledTimes(1)
    const dialogArg = vi.mocked(Dialog.warning).mock.calls[0][0] as {
      description: string
      onConfirm: () => Promise<void>
    }
    expect(dialogArg.description).toContain('覆盖管理员手动配置')

    await dialogArg.onConfirm()
    await flushPromises()
    expect(aiConsoleApiClient.provider.syncProviderModels).toHaveBeenCalledWith({
      name: 'openai-prod',
      providerModelsSyncRequest: {
        create: [],
        update: [
          {
            name: 'm-disabled-gpt-4o',
            modelId: 'gpt-4o',
            syncDisplayName: false,
            overwriteManualCapabilities: true,
            syncStructure: false,
          },
        ],
        enableNames: ['m-disabled-gpt-4o'],
        disableNames: [],
        deleteNames: [],
      },
    })
    wrapper.unmount()
  })

  it('filters by substring with per-group match badges and cross-group jump actions', async () => {
    discoveryData.value = {
      models: [
        model('gpt-4o-mini', ['streaming'], {
          syncStatus: 'changed',
          displayName: 'gpt-4o-mini',
          localModel: {
            name: 'local-gpt-4o-mini',
            displayName: '离线GPT-mini',
            enabled: true,
            modelType: 'language',
          },
        }),
        model('gpt-4.1', ['streaming'], { syncStatus: 'new', displayName: 'gpt-4.1' }),
      ],
      missingModels: [
        {
          name: 'm-legacy',
          modelId: 'legacy-remote',
          displayName: 'Legacy Remote',
          enabled: true,
          modelType: 'language',
          likelyManual: false,
        },
      ],
    }

    const wrapper = mountDiscovery()
    await wrapper.get('button[data-value="changed"]').trigger('click')
    expect(wrapper.findAll('input[aria-label^="选择 "]')).toHaveLength(1)
    expect(wrapper.find('input[aria-label="选择 离线GPT-mini"]').exists()).toBe(true)

    const search = wrapper.get('input[placeholder="搜索模型名称或 ID"]')
    await search.setValue('gpt-4.1')

    expect(wrapper.get('button[data-value="new"]').attributes('data-badge')).toBe('1')
    expect(wrapper.get('button[data-value="changed"]').attributes('data-badge')).toBe('0')
    expect(wrapper.findAll('input[aria-label^="选择 "]')).toHaveLength(0)
    expect(wrapper.find('input[aria-label="选择 离线GPT-mini"]').exists()).toBe(false)

    const jumpNew = wrapper
      .findAll('button')
      .find(
        (b) => !b.attributes('data-value') && b.text().includes('新增') && b.text().includes('1'),
      )!
    await jumpNew.trigger('click')
    expect(wrapper.get('button[data-value="new"]').attributes('aria-pressed')).toBe('true')
    expect(wrapper.find('input[aria-label="选择 gpt-4.1"]').exists()).toBe(true)

    await search.setValue('legacy-remote')
    expect(wrapper.get('button[data-value="missing"]').attributes('data-badge')).toBe('1')
    expect(wrapper.get('button[data-value="new"]').attributes('data-badge')).toBe('0')
    const jumpMissing = wrapper
      .findAll('button')
      .find(
        (b) =>
          !b.attributes('data-value') && b.text().includes('远端未返回') && b.text().includes('1'),
      )!
    await jumpMissing.trigger('click')
    expect(wrapper.get('button[data-value="missing"]').attributes('aria-pressed')).toBe('true')
    expect(wrapper.text()).toContain('legacy-remote')
    wrapper.unmount()
  })

  it('updates diff result labels and sync payload when display name override toggles', async () => {
    discoveryData.value = {
      models: [
        model('gpt-4o', ['streaming'], {
          syncStatus: 'changed',
          localModel: {
            name: 'm-gpt-4o',
            displayName: '本地自定义名',
            enabled: true,
            modelType: 'language',
          },
          changes: [
            {
              field: 'displayName',
              localValue: '本地自定义名',
              discoveredValue: 'gpt-4o',
              protectedByManualOverride: true,
              impact: 'overwrite-manual',
            },
          ],
        }),
      ],
      missingModels: [],
    }

    const wrapper = mountDiscovery()
    await wrapper.get('input[aria-label="选择 本地自定义名"]').setValue(true)
    const viewDiff = wrapper.findAll('button').find((b) => b.text().trim() === '查看差异')!
    await viewDiff.trigger('click')
    expect(wrapper.text()).toContain('保留本地')

    const overrideLabel = wrapper
      .findAll('label')
      .find((l) => l.text().includes('覆盖显示名'))!
      .get('input[type="checkbox"]')
    await overrideLabel.setValue(true)
    expect(wrapper.text()).toContain('将覆盖')
    expect(wrapper.text()).not.toContain('保留本地')

    const syncButton = wrapper.findAll('button').find((b) => b.text().trim() === '执行同步 (1)')!
    await syncButton.trigger('click')
    expect(Dialog.warning).toHaveBeenCalledTimes(1)
    const dialogArg = vi.mocked(Dialog.warning).mock.calls[0][0] as {
      onConfirm: () => Promise<void>
    }
    await dialogArg.onConfirm()
    await flushPromises()

    const payload = vi.mocked(aiConsoleApiClient.provider.syncProviderModels).mock.calls[0][0]
      .providerModelsSyncRequest
    expect(payload.update).toHaveLength(1)
    expect(payload.update![0].syncDisplayName).toBe(true)
    wrapper.unmount()
  })
})
