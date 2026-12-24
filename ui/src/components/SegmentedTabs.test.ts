import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import SegmentedTabs, { type Tab } from './SegmentedTabs.vue'

const tabs: Tab[] = [
  { label: '模型配置', value: 'providers' },
  { label: '模型列表', value: 'models' },
  { label: '测试', value: 'test' },
]
const wrappers: VueWrapper[] = []

describe('SegmentedTabs', () => {
  afterEach(() => {
    for (const wrapper of wrappers.splice(0)) {
      wrapper.unmount()
    }
    document.body.innerHTML = ''
  })

  it('renders an accessible segmented control and defaults to the first item', () => {
    const wrapper = mountTabs({ ariaLabel: 'AI Foundation 页面导航' })

    expect(wrapper.get('[role="radiogroup"]').attributes('aria-label')).toBe(
      'AI Foundation 页面导航',
    )
    expect(wrapper.findAll('[role="radio"]')).toHaveLength(3)
    expect(wrapper.findAll('[role="radio"]')[0]?.attributes('data-state')).toBe('checked')
  })

  it('updates the controlled value when an option is activated', async () => {
    const wrapper = mountTabs({ modelValue: 'providers' })

    await wrapper.findAll('[role="radio"]')[1]?.trigger('click')
    await flushPromises()

    expect(wrapper.emitted('update:modelValue')).toContainEqual(['models'])
    expect(wrapper.findAll('[role="radio"]')[1]?.attributes('data-state')).toBe('checked')
  })

  it('prevents activation when disabled', async () => {
    const wrapper = mountTabs({ disabled: true, modelValue: 'providers' })
    const target = wrapper.findAll('[role="radio"]')[1]

    expect(target?.attributes('disabled')).toBeDefined()
    await target?.trigger('click')

    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
  })

  it('moves selection with arrow keys', async () => {
    const wrapper = mountTabs({ modelValue: 'providers' })
    await flushPromises()
    const items = wrapper.findAll('[role="radio"]')
    const firstOption = items[0]?.element as HTMLElement

    firstOption.focus()
    await items[0]?.trigger('keydown', { key: 'ArrowRight' })

    await vi.waitFor(() => {
      expect(wrapper.emitted('update:modelValue')).toContainEqual(['models'])
    })
    expect(items[1]?.attributes('data-state')).toBe('checked')
  })
})

function mountTabs(props: Partial<InstanceType<typeof SegmentedTabs>['$props']> = {}) {
  const wrapper = mount(SegmentedTabs, {
    attachTo: document.body,
    props: {
      tabs,
      ...props,
      'onUpdate:modelValue': (value: string) => {
        void wrapper.setProps({ modelValue: value })
      },
    },
  })
  wrappers.push(wrapper)
  return wrapper
}
