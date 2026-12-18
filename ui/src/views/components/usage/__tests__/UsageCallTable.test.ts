import type { UsageCallItem } from '@/api/generated'
import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref, type DirectiveBinding } from 'vue'
import UsageCallTable from '../UsageCallTable.vue'

vi.mock('@halo-dev/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@halo-dev/components')>()
  return {
    ...actual,
    IconErrorWarning: defineComponent({ template: '<svg data-test="attention-icon" />' }),
    VStatusDot: defineComponent({
      props: ['color', 'text'],
      template: '<span>{{ text }}</span>',
    }),
    VEmpty: defineComponent({
      props: ['title', 'message'],
      template: '<div data-test="empty"><div>{{ title }}</div><div>{{ message }}</div></div>',
    }),
    VButton: defineComponent({
      props: ['loading', 'disabled'],
      emits: ['click'],
      setup(props, { emit, slots }) {
        return () =>
          h(
            'button',
            { disabled: props.disabled, onClick: () => emit('click') },
            slots.default?.(),
          )
      },
    }),
    VTag: defineComponent({
      template: '<span><slot /></span>',
    }),
  }
})

vi.mock('@/composables/use-usage-statistics', () => ({
  useUsageCallDetail: () => ({
    data: ref(),
    isLoading: ref(false),
    isError: ref(false),
    refetch: vi.fn(),
  }),
}))

const UsageCallExecutionsStub = defineComponent({
  template: '<div data-test="executions">executions</div>',
})

function mountTable(props: Partial<InstanceType<typeof UsageCallTable>['$props']> = {}) {
  return mount(UsageCallTable, {
    props: { items: [], ...props },
    global: {
      stubs: {
        UsageCallExecutions: UsageCallExecutionsStub,
      },
      directives: {
        tooltip: (el: Element, binding: DirectiveBinding<string>) => {
          el.setAttribute('data-tooltip', binding.value)
        },
      },
    },
  })
}

function call(partial: Partial<UsageCallItem> = {}): UsageCallItem {
  return {
    id: 'call-1',
    status: 'SUCCEEDED',
    startedAt: '2026-08-10T08:00:00Z',
    durationMillis: 1000,
    callerPluginName: 'plugin-search',
    callerPluginVersion: '1.2.0',
    modelName: 'gpt-4o-prod',
    providerName: 'openai-main',
    requestModelId: 'gpt-4o',
    responseModelId: 'gpt-4o-2026-01-01',
    modelType: 'LANGUAGE',
    operation: 'language.generateText',
    stepCount: 1,
    attemptCount: 1,
    complete: true,
    usage: {
      inputTokens: 100,
      outputTokens: 50,
      accountedTotalTokens: 150,
      quality: 'REPORTED_COMPONENTS',
    },
    ...partial,
  }
}

describe('UsageCallTable', () => {
  it('renders skeleton rows while loading instead of a spinner', () => {
    const wrapper = mountTable({ loading: true })
    expect(wrapper.find('[data-test="loading"]').exists()).toBe(false)
    expect(wrapper.findAll('.usage-skel-bar')).toHaveLength(5)
    expect(wrapper.find('thead').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('暂无调用记录')
  })

  it('shows error state and emits retry', async () => {
    const wrapper = mountTable({ error: true })
    expect(wrapper.text()).toContain('调用历史加载失败')
    await wrapper.find('button').trigger('click')
    expect(wrapper.emitted('retry')).toHaveLength(1)
  })

  it('keeps loaded rows visible when loading the next page fails', async () => {
    const wrapper = mountTable({ items: [call()], hasNextPage: true, loadMoreError: true })

    expect(wrapper.text()).toContain('plugin-search')
    expect(wrapper.text()).not.toContain('调用历史加载失败')
    const retry = wrapper.findAll('button').find((button) => button.text() === '加载失败，重试')
    expect(retry).toBeDefined()
    await retry!.trigger('click')
    expect(wrapper.emitted('loadMore')).toHaveLength(1)
  })

  it('shows empty state with retention hint', () => {
    const wrapper = mountTable({ items: [] })
    expect(wrapper.text()).toContain('暂无调用记录')
    expect(wrapper.text()).toContain('90 天')
  })

  it('renders all terminal statuses and explicit unknown values', async () => {
    const wrapper = mountTable({
      items: [
        call({ id: 'c1', status: 'CANCELLED', usage: undefined }),
        call({ id: 'c2', status: 'TIMED_OUT' }),
        call({ id: 'c3', status: 'ABANDONED' }),
        call({ id: 'c4', status: 'IN_PROGRESS' }),
        call({
          id: 'c5',
          status: 'FAILED',
          callerPluginName: undefined,
          modelName: undefined,
          requestModelId: undefined,
          providerName: undefined,
          errorType: 'PROVIDER_ERROR',
        }),
      ],
    })
    const text = wrapper.text()
    expect(text).toContain('已取消')
    expect(text).toContain('超时')
    expect(text).toContain('已废弃')
    expect(text).toContain('进行中')
    expect(text).toContain('失败')
    // Unknown caller/model/token render explicitly as unknown
    expect(text).toContain('未知插件')
    expect(text).toContain('未知模型')
    await wrapper.findAll('tbody tr.group')[4]!.trigger('click')
    expect(wrapper.text()).toContain('PROVIDER_ERROR')
    expect((text.match(/未知/g) || []).length).toBeGreaterThanOrEqual(3)
  })

  it('keeps partial and missing usage qualities in the expanded detail', async () => {
    const wrapper = mountTable({
      items: [
        call({
          id: 'c1',
          usage: { accountedTotalTokens: 80, quality: 'PARTIAL' },
          missingExecutionCount: 2,
        }),
        call({ id: 'c2', usage: { quality: 'MISSING' } }),
      ],
    })
    // Row markers are reserved for lost events; quality details live in the expanded detail
    const rows = wrapper.findAll('tbody tr.group')
    expect(rows[0]!.find('[data-test="attention-icon"]').exists()).toBe(false)
    expect(rows[1]!.find('[data-test="attention-icon"]').exists()).toBe(false)
    await rows[0]!.trigger('click')
    expect(wrapper.text()).toContain('部分用量')
    expect(wrapper.text()).toContain('2 条执行记录缺少用量')
    await rows[0]!.trigger('click')
    await rows[1]!.trigger('click')
    expect(wrapper.text()).toContain('用量缺失')
  })

  it.each([
    { complete: true, tooltip: undefined },
    { complete: false, tooltip: '调用记录不完整' },
  ])(
    'shows the attention tooltip only for an incomplete call record ($complete)',
    ({ complete, tooltip }) => {
      const wrapper = mountTable({ items: [call({ complete })] })
      const icon = wrapper.find('[data-test="attention-icon"]')
      expect(icon.exists()).toBe(tooltip !== undefined)
      if (tooltip !== undefined) {
        expect(icon.attributes('data-tooltip')).toBe(tooltip)
        expect(icon.attributes('aria-label')).toBe(tooltip)
        expect(icon.attributes('title')).toBeUndefined()
      }
    },
  )

  it('marks streaming and incomplete calls', async () => {
    const wrapper = mountTable({
      items: [call({ id: 'c1', streaming: true, complete: false })],
    })
    expect(wrapper.get('[data-test="attention-icon"]').attributes('data-tooltip')).toBe(
      '调用记录不完整',
    )
    await wrapper.find('tbody tr.group').trigger('click')
    expect(wrapper.text()).toContain('流式')
  })

  it('uses historical snapshots without linking to live resources', async () => {
    const wrapper = mountTable({ items: [call()] })
    const text = wrapper.text()
    expect(text).toContain('plugin-search')
    await wrapper.find('tbody tr.group').trigger('click')
    expect(wrapper.text()).toContain('插件版本')
    expect(wrapper.text()).toContain('1.2.0')
    expect(wrapper.text()).toContain('gpt-4o-prod')
    expect(wrapper.text()).toContain('openai-main')
    expect(wrapper.text()).toContain('gpt-4o → gpt-4o-2026-01-01')
    expect(wrapper.find('a').exists()).toBe(false)
  })

  it('expands execution details on click and collapses again', async () => {
    const wrapper = mountTable({ items: [call()] })
    const row = wrapper.find('tbody tr.group')
    expect(wrapper.find('[data-test="executions"]').exists()).toBe(false)

    await row.trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="executions"]').exists()).toBe(true)
    expect(wrapper.find('button[aria-expanded]').attributes('aria-expanded')).toBe('true')

    await row.trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="executions"]').exists()).toBe(false)
  })

  it('emits loadMore from the pagination button', async () => {
    const wrapper = mountTable({ items: [call()], hasNextPage: true })
    expect(wrapper.text()).toContain('已加载 1 条')
    const loadMore = wrapper.findAll('button').find((button) => button.text() === '加载更多')
    expect(loadMore).toBeDefined()
    await loadMore!.trigger('click')
    expect(wrapper.emitted('loadMore')).toHaveLength(1)
  })

  it('shows loaded-all hint when there is no next page', () => {
    const wrapper = mountTable({ items: [call()], hasNextPage: false })
    expect(wrapper.text()).toContain('共 1 条，已加载全部')
    expect(wrapper.text()).not.toContain('加载更多')
  })
  it('keeps a single detail open when using the expand control', async () => {
    const wrapper = mountTable({ items: [call({ id: 'c1' }), call({ id: 'c2' })] })
    const expandButtons = () => wrapper.findAll('button[aria-expanded]')
    await expandButtons()[0]!.trigger('click')
    expect(expandButtons()[0]!.attributes('aria-expanded')).toBe('true')
    await expandButtons()[1]!.trigger('click')
    expect(expandButtons()[0]!.attributes('aria-expanded')).toBe('false')
    expect(expandButtons()[1]!.attributes('aria-expanded')).toBe('true')
    expect(wrapper.findAll('[data-test="executions"]')).toHaveLength(1)
  })
  it('prioritizes consumption and keeps technical metadata collapsed', async () => {
    const wrapper = mountTable({ items: [call()] })
    await wrapper.get('tbody tr.group').trigger('click')
    expect(wrapper.get('[aria-label="本次消耗"]').text()).toContain('150')
    expect(wrapper.get('details').attributes('open')).toBeUndefined()
    expect(wrapper.get('details').text()).toContain('gpt-4o-prod')
    expect(wrapper.get('[aria-label="本次消耗"]').text()).not.toContain('缓存读取')
  })
})
