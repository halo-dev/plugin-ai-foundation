import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it } from 'vitest'
import AdvancedSettingsCollapsible from './AdvancedSettingsCollapsible.vue'

const wrappers: VueWrapper[] = []

describe('AdvancedSettingsCollapsible', () => {
  afterEach(() => {
    for (const wrapper of wrappers.splice(0)) {
      wrapper.unmount()
    }
    document.body.innerHTML = ''
  })

  it('is collapsed by default while keeping form content mounted', async () => {
    const wrapper = mountCollapsible()
    await flushPromises()
    const trigger = wrapper.get('button')
    const contentId = trigger.attributes('aria-controls')

    expect(trigger.attributes('aria-expanded')).toBe('false')
    expect(contentId).toBeTruthy()
    const content = wrapper.get(`#${contentId}`)
    expect(content.attributes('data-state')).toBe('closed')
    expect(content.attributes('id')).toBe(contentId)
    expect(content.attributes('hidden')).toBeDefined()
    expect(wrapper.find('[data-testid="advanced-field"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('来源：手动配置')
  })

  it('expands and collapses when clicked', async () => {
    const wrapper = mountCollapsible()
    await flushPromises()
    const trigger = wrapper.get('button')
    const content = wrapper.get(`#${trigger.attributes('aria-controls')}`)

    await trigger.trigger('click')
    await flushPromises()
    expect(trigger.attributes('aria-expanded')).toBe('true')
    expect(content.attributes('hidden')).toBeUndefined()
    expect(content.attributes('data-state')).toBe('open')

    await trigger.trigger('click')
    await flushPromises()
    expect(trigger.attributes('aria-expanded')).toBe('false')
    expect(content.attributes('hidden')).toBeDefined()
    expect(content.attributes('data-state')).toBe('closed')
  })

  it('keeps the bordered accordion inside a form stack wrapper', () => {
    const wrapper = mountCollapsible()
    const root = wrapper.element as HTMLElement

    expect(root.classList.contains('v-accordion')).toBe(false)
    expect(root.firstElementChild?.classList.contains('v-accordion')).toBe(true)
  })
})

function mountCollapsible() {
  const wrapper = mount(AdvancedSettingsCollapsible, {
    attachTo: document.body,
    props: {
      sourceLabel: '手动配置',
    },
    slots: {
      default: '<input data-testid="advanced-field" />',
    },
  })
  wrappers.push(wrapper)
  return wrapper
}
