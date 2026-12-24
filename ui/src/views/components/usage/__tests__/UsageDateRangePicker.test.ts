import { VDateRangePickerDropdown } from '@halo-dev/components'
import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import UsageDateRangePicker from '../UsageDateRangePicker.vue'

function mountPicker(props: { fromDate?: string; toDate?: string } = {}) {
  return mount(UsageDateRangePicker, { props })
}

describe('UsageDateRangePicker', () => {
  it('shows the selected range on the trigger', () => {
    const wrapper = mountPicker({ fromDate: '2026-08-01', toDate: '2026-08-10' })
    expect(wrapper.find('button[aria-label="自定义起止日期"]').text()).toContain(
      '2026-08-01 至 2026-08-10',
    )
  })

  it('shows placeholder text when the range is incomplete', () => {
    const wrapper = mountPicker({ fromDate: '2026-08-01' })
    expect(wrapper.text()).toContain('选择起止日期')
  })

  it('forwards the completed range from the Halo picker', async () => {
    const wrapper = mountPicker({ fromDate: '2026-08-01', toDate: '2026-08-10' })

    wrapper.findComponent(VDateRangePickerDropdown).vm.$emit('update:modelValue', {
      start: '2026-08-02',
      end: '2026-08-15',
    })
    await flushPromises()

    expect(wrapper.emitted('update')).toEqual([[{ fromDate: '2026-08-02', toDate: '2026-08-15' }]])
  })

  it('does not emit until both dates are picked', async () => {
    const wrapper = mountPicker({ fromDate: '2026-08-01', toDate: '2026-08-10' })

    wrapper.findComponent(VDateRangePickerDropdown).vm.$emit('update:modelValue', {
      start: '2026-08-02',
    })
    await flushPromises()

    expect(wrapper.emitted('update')).toBeUndefined()
  })
})
