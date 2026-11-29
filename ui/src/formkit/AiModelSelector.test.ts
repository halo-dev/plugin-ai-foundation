import type { ModelOption } from '@/api/generated'
import { useModelOptionsFetch } from '@/composables/use-model-options-fetch'
import { AI_FOUNDATION_ROUTE_NAMES } from '@/routes'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, ref } from 'vue'
import { createMemoryHistory, createRouter, RouterLink } from 'vue-router'
import AiModelSelector from './AiModelSelector.vue'

vi.mock('@/composables/use-model-options-fetch', () => ({
  useModelOptionsFetch: vi.fn(),
}))

vi.mock('@halo-dev/components', () => ({
  VLoading: { template: '<div>Loading</div>' },
}))

const modelOptions = ref<ModelOption[]>([])
const isLoading = ref(false)
const wrappers: VueWrapper[] = []

describe('AiModelSelector', () => {
  beforeEach(() => {
    modelOptions.value = [
      modelOption({
        name: 'deepseek-chat',
        displayName: 'DeepSeek Chat',
        modelId: 'deepseek-chat',
        providerName: 'deepseek',
        providerDisplayName: 'DeepSeek',
        providerTypeDisplayName: '深度求索 DeepSeek',
      }),
      modelOption({
        name: 'openai-gpt-4o',
        displayName: 'GPT-4o',
        modelId: 'gpt-4o',
        providerName: 'openai',
        providerDisplayName: 'OpenAI Production',
        providerTypeDisplayName: 'OpenAI',
        features: ['tool-call'],
      }),
      modelOption({
        name: 'disabled-model',
        displayName: 'Disabled Model',
        modelId: 'disabled-model',
        providerName: 'openai',
        providerDisplayName: 'OpenAI Production',
        providerTypeDisplayName: 'OpenAI',
        available: false,
        unavailableReason: 'model-disabled',
      }),
    ]
    isLoading.value = false
    vi.mocked(useModelOptionsFetch).mockReturnValue({
      data: modelOptions,
      isLoading,
    } as ReturnType<typeof useModelOptionsFetch>)
  })

  afterEach(() => {
    for (const wrapper of wrappers.splice(0)) {
      wrapper.unmount()
    }
    document.body.innerHTML = ''
    vi.clearAllMocks()
  })

  it('selects an available model and updates the controlled value', async () => {
    const wrapper = mountSelector()

    await openSelector(wrapper)
    await selectOption('GPT-4o')

    expect(wrapper.emitted('update:modelValue')).toContainEqual(['openai-gpt-4o'])
    expect(wrapper.get('[role="combobox"]').text()).toContain('GPT-4o')
    expect(document.querySelector('[role="listbox"]')).toBeNull()
  })

  it('keeps a global styling hook on the teleported content', async () => {
    const wrapper = mountSelector()

    await openSelector(wrapper)
    const listbox = document.querySelector<HTMLElement>('[role="listbox"]')

    expect(listbox).not.toBeNull()
    expect(listbox?.classList.contains('ai-model-selector__content')).toBe(true)
    expect(wrapper.element.contains(listbox)).toBe(false)
  })

  it('clears a selected model with undefined', async () => {
    const wrapper = mountSelector({ modelValue: 'deepseek-chat' })

    await wrapper.get('button[aria-label="清除"]').trigger('click')

    expect(wrapper.emitted('update:modelValue')).toContainEqual([undefined])
    expect(wrapper.get('[role="combobox"]').text()).toContain('请选择模型')
  })

  it('filters models by keyword and resets the search after closing', async () => {
    const wrapper = mountSelector({ searchPlaceholder: '搜索模型...' })

    await openSelector(wrapper)
    await searchFor('deepseek')

    expect(getOptions()).toHaveLength(1)
    expect(getOptions()[0]?.textContent).toContain('DeepSeek Chat')
    expect(document.body.textContent).toContain('DeepSeek (深度求索 DeepSeek)')
    expect(getProviderButton('OpenAI Production (OpenAI)')).not.toBeNull()

    await pressSearchKey('Escape')
    await openSelector(wrapper)

    expect((getSearchInput() as HTMLInputElement).value).toBe('')
    expect(getOptions()).toHaveLength(3)
    expect(getOptions().map((option) => option.textContent)).toEqual([
      expect.stringContaining('DeepSeek Chat'),
      expect.stringContaining('GPT-4o'),
      expect.stringContaining('Disabled Model'),
    ])
  })

  it('filters models by provider from the rail and resets after closing', async () => {
    const wrapper = mountSelector({ searchPlaceholder: '搜索模型...' })
    await openSelector(wrapper)
    await clickProviderFilter('OpenAI Production (OpenAI)')

    expect(getOptions().map((option) => option.textContent)).toEqual([
      expect.stringContaining('GPT-4o'),
      expect.stringContaining('Disabled Model'),
    ])
    expect(document.body.textContent).toContain('OpenAI Production (OpenAI)')
    expect(getProviderButton('OpenAI Production (OpenAI)')?.getAttribute('aria-pressed')).toBe(
      'true',
    )

    await pressSearchKey('Escape')
    await openSelector(wrapper)

    expect(getOptions()).toHaveLength(3)
    expect(getProviderButton('全部供应商')?.getAttribute('aria-pressed')).toBe('true')
  })

  it('keeps the provider rail when a search has no matches', async () => {
    const wrapper = mountSelector({ searchPlaceholder: '搜索模型...' })

    await openSelector(wrapper)
    await searchFor('no-such-model')

    expect(getOptions()).toHaveLength(0)
    expect(document.body.textContent).toContain('未找到匹配模型')
    expect(getProviderButton('DeepSeek (深度求索 DeepSeek)')).not.toBeNull()

    await clickProviderFilter('DeepSeek (深度求索 DeepSeek)')

    expect(document.body.textContent).toContain('未找到匹配模型')
    expect(getProviderButton('DeepSeek (深度求索 DeepSeek)')?.getAttribute('aria-pressed')).toBe(
      'true',
    )
  })

  it('remounts the list content and returns focus to search after switching providers', async () => {
    const wrapper = mountSelector({ searchPlaceholder: '搜索模型...' })

    await openSelector(wrapper)
    const previousInput = getSearchInput()
    previousInput.focus()

    await clickProviderFilter('DeepSeek (深度求索 DeepSeek)')

    expect(getSearchInput()).not.toBe(previousInput)
    await vi.waitFor(() => {
      expect(document.activeElement).toBe(getSearchInput())
    })
  })

  it('filters a provider named all independently from the all button', async () => {
    modelOptions.value = [
      modelOption({
        name: 'all-named-model',
        displayName: 'All Named Model',
        modelId: 'all-named-model',
        providerName: 'all',
        providerDisplayName: 'All Named',
        providerTypeDisplayName: 'OpenAI',
      }),
      modelOption({
        name: 'other-model',
        displayName: 'Other Model',
        modelId: 'other-model',
        providerName: 'other',
        providerDisplayName: 'Other Provider',
        providerTypeDisplayName: 'OpenAI',
      }),
    ]
    const wrapper = mountSelector({ searchPlaceholder: '搜索模型...' })

    await openSelector(wrapper)
    await clickProviderFilter('All Named (OpenAI)')

    expect(getOptions().map((option) => option.textContent)).toEqual([
      expect.stringContaining('All Named Model'),
    ])
    expect(getProviderButton('All Named (OpenAI)')?.getAttribute('aria-pressed')).toBe('true')
    expect(getProviderButton('全部供应商')?.getAttribute('aria-pressed')).toBe('false')
  })

  it('renders unavailable models without allowing selection', async () => {
    const wrapper = mountSelector()

    await openSelector(wrapper)
    const option = getOption('Disabled Model')

    expect(option.getAttribute('aria-disabled')).toBe('true')
    expect(option.textContent).toContain('模型已禁用')

    await dispatchPointerEvent(option, 'pointerup')

    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    expect(document.querySelector('[role="listbox"]')).not.toBeNull()
  })

  it('reflects external model value changes and clearing', async () => {
    const wrapper = mountSelector({ modelValue: 'deepseek-chat' })

    expect(wrapper.get('[role="combobox"]').text()).toContain('DeepSeek Chat')

    await wrapper.setProps({ modelValue: 'openai-gpt-4o' })
    expect(wrapper.get('[role="combobox"]').text()).toContain('GPT-4o')

    await wrapper.setProps({ modelValue: undefined })
    expect(wrapper.get('[role="combobox"]').text()).toContain('请选择模型')
  })

  it('drops the stale model snapshot when the controlled value is not in the options', async () => {
    const wrapper = mountSelector({ modelValue: 'deepseek-chat' })

    expect(wrapper.get('[role="combobox"]').text()).toContain('DeepSeek Chat')

    await wrapper.setProps({ modelValue: 'removed-model' })

    expect(wrapper.get('[role="combobox"]').text()).toContain('removed-model')
    expect(wrapper.get('[role="combobox"]').text()).not.toContain('DeepSeek Chat')
  })

  it('keeps models missing required features selectable with a warning', async () => {
    const wrapper = mountSelector({ requiredFeatures: 'tool-call' })

    expect(vi.mocked(useModelOptionsFetch).mock.calls[0]?.[0]).not.toHaveProperty(
      'requiredFeatures',
    )

    await openSelector(wrapper)

    expect(getOptions()).toHaveLength(3)
    expect(getOption('DeepSeek Chat').textContent).toContain(
      '当前模型不支持工具调用，可能无法正常使用',
    )
    expect(getOption('GPT-4o').textContent).not.toContain('当前模型不支持')
    expect(getOption('Disabled Model').textContent).not.toContain('当前模型不支持')

    await selectOption('DeepSeek Chat')

    expect(wrapper.emitted('update:modelValue')).toContainEqual(['deepseek-chat'])
  })

  it('links to the model management page from the dropdown footer', async () => {
    const wrapper = mountSelector()

    await openSelector(wrapper)
    const link = wrapper.findComponent(RouterLink)

    expect(link.exists()).toBe(true)
    expect(link.props('to')).toEqual({ name: AI_FOUNDATION_ROUTE_NAMES.MODELS })
    expect(link.text()).toContain('管理模型')
  })
})

function mountSelector(props: Record<string, unknown> = {}) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/ai-foundation/models',
        name: AI_FOUNDATION_ROUTE_NAMES.MODELS,
        component: { template: '<div />' },
      },
    ],
  })
  const wrapper = mount(AiModelSelector, {
    attachTo: document.body,
    global: {
      plugins: [router],
      directives: { tooltip: {} },
    },
    props: {
      ...props,
      'onUpdate:modelValue': (value: string | undefined) => {
        void wrapper.setProps({ modelValue: value })
      },
    },
  })
  wrappers.push(wrapper)
  return wrapper
}

async function openSelector(wrapper: VueWrapper) {
  await wrapper.get('[role="combobox"]').trigger('pointerdown', {
    button: 0,
    ctrlKey: false,
    pointerId: 1,
    pointerType: 'mouse',
  })
  await flushPromises()
}

async function selectOption(label: string) {
  await dispatchPointerEvent(getOption(label), 'pointerup')
}

async function searchFor(keyword: string) {
  const input = getSearchInput() as HTMLInputElement
  input.value = keyword
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await nextTick()
}

async function pressSearchKey(key: string) {
  getSearchInput().dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, key }))
  await flushPromises()
}

function getSearchInput() {
  const input = document.querySelector('input[placeholder="搜索模型..."]')
  if (!(input instanceof HTMLInputElement)) {
    throw new Error('Expected model search input to be rendered')
  }
  return input
}

function getOption(label: string) {
  const option = Array.from(document.querySelectorAll<HTMLElement>('[role="option"]')).find(
    (element) => element.textContent?.includes(label),
  )
  if (!option) {
    throw new Error(`Expected option ${label} to be rendered`)
  }
  return option
}

function getOptions() {
  return Array.from(document.querySelectorAll<HTMLElement>('[role="option"]'))
}

function getProviderButton(label: string) {
  return document.querySelector<HTMLElement>(`button[aria-label="${label}"]`)
}

async function clickProviderFilter(label: string) {
  const button = getProviderButton(label)
  if (!button) {
    throw new Error(`Expected provider filter ${label} to be rendered`)
  }
  button.dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await flushPromises()
}

async function dispatchPointerEvent(element: HTMLElement, type: string) {
  element.dispatchEvent(
    new PointerEvent(type, {
      bubbles: true,
      button: 0,
      pointerId: 1,
      pointerType: 'mouse',
    }),
  )
  await flushPromises()
}

function modelOption({
  name,
  displayName,
  modelId,
  providerName,
  providerDisplayName,
  providerTypeDisplayName,
  available = true,
  features,
  unavailableReason,
}: {
  name: string
  displayName: string
  modelId: string
  providerName: string
  providerDisplayName: string
  providerTypeDisplayName: string
  available?: boolean
  features?: ModelOption['features']
  unavailableReason?: ModelOption['unavailableReason']
}): ModelOption {
  return {
    name,
    displayName,
    modelId,
    modelType: 'language',
    features: features ?? [],
    available,
    unavailableReason,
    provider: {
      name: providerName,
      displayName: providerDisplayName,
      providerType: providerName,
      providerTypeDisplayName,
      enabled: true,
    },
  }
}
