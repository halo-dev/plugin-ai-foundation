import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import UsageSelect from '../UsageSelect.vue'

vi.mock('@halo-dev/components', async () => {
  const { defineComponent } = await import('vue')
  return {
    VFilterDropdown: defineComponent({
      name: 'VFilterDropdown',
      props: {
        label: String,
        modelValue: String,
        options: { type: Array, default: () => [] },
        searchable: Boolean,
        remoteSearch: Boolean,
        searchPlaceholder: String,
        ariaLabel: String,
        clearLabel: String,
        emptyText: String,
        variant: String,
        showClearOption: Boolean,
      },
      emits: ['update:modelValue', 'search'],
      template: `
        <div
          class="filter-dropdown-stub"
          :data-label="label"
          :data-aria-label="ariaLabel"
          :data-remote-search="String(remoteSearch)"
          :data-variant="variant"
          :data-clear-label="clearLabel"
          :data-empty-text="emptyText"
          :data-show-clear-option="String(showClearOption)"
        >
          <input
            v-if="searchable"
            class="stub-search"
            :placeholder="searchPlaceholder"
            @input="$emit('search', $event.target.value)"
          />
          <button
            v-for="option in options"
            :key="option.value"
            class="stub-option"
            :data-value="option.value"
            @click="$emit('update:modelValue', option.value)"
          >{{ option.label }}</button>
          <button class="stub-clear" @click="$emit('update:modelValue', undefined)">clear</button>
        </div>
      `,
    }),
  }
})

const items = [
  { label: '全部', value: undefined },
  { label: '重复名称', value: 'model-1', description: 'provider-a-model-1' },
  { label: '重复名称', value: 'model-2', description: 'provider-b-model-2' },
]

function create(props: Partial<InstanceType<typeof UsageSelect>['$props']> = {}) {
  return mount(UsageSelect, {
    props: { label: '模型', items, searchable: true, ...props },
  })
}

describe('UsageSelect', () => {
  it('renders a VFilterDropdown with clear option and outline variant', () => {
    const wrapper = create({ modelValue: 'model-1' })
    const dropdown = wrapper.get('.filter-dropdown-stub')

    expect(dropdown.attributes('data-label')).toBe('模型')
    expect(dropdown.attributes('data-aria-label')).toBe('模型：重复名称')
    expect(dropdown.attributes('data-variant')).toBe('outline')
    expect(dropdown.attributes('data-clear-label')).toBe('全部')
    expect(dropdown.attributes('data-show-clear-option')).toBe('true')
    expect(dropdown.attributes('data-empty-text')).toBe('没有匹配的选项')
    expect(dropdown.attributes('data-remote-search')).toBe('false')
    expect(
      wrapper.findAll('.stub-option').map((option) => option.attributes('data-value')),
    ).toEqual(['model-1', 'model-2'])
    expect(wrapper.get('.stub-search').attributes('placeholder')).toBe('搜索模型名称或标识')
  })

  it('keeps a historical identifier visible when it is not in the options', () => {
    const wrapper = create({ modelValue: 'deleted-model' })
    expect(wrapper.get('.filter-dropdown-stub').attributes('data-aria-label')).toBe(
      '模型：deleted-model',
    )
  })

  it('supports explicitly selecting a deleted resource identifier', async () => {
    const wrapper = create({ allowCustom: true })
    expect(wrapper.get('.filter-dropdown-stub').attributes('data-remote-search')).toBe('true')

    await wrapper.get('.stub-search').setValue('  deleted-model  ')
    expect(wrapper.findAll('.stub-option')).toHaveLength(1)
    expect(wrapper.get('.stub-option').text()).toContain('历史标识：deleted-model')

    await wrapper.get('.stub-option').trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([['deleted-model']])
  })

  it('filters options by identifier and emits exact values for duplicate labels', async () => {
    const wrapper = create({ allowCustom: true })

    await wrapper.get('.stub-search').setValue('provider-b')
    const options = wrapper.findAll('.stub-option')
    expect(options).toHaveLength(2)
    expect(options[0]!.text()).toBe('重复名称')
    expect(options[1]!.text()).toBe('历史标识：provider-b')

    await options[0]!.trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([['model-2']])
  })

  it('clears a selection and resets the search keyword', async () => {
    const wrapper = create({ modelValue: 'model-2', allowCustom: true })
    await wrapper.get('.stub-search').setValue('deleted-model')
    expect(wrapper.findAll('.stub-option')).toHaveLength(1)

    await wrapper.get('.stub-clear').trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([[undefined]])
    expect(wrapper.findAll('.stub-option')).toHaveLength(2)
  })

  it('resets a stale custom search when the trigger is used again', async () => {
    const wrapper = create({ allowCustom: true })
    await wrapper.get('.stub-search').setValue('deleted-model')
    expect(wrapper.findAll('.stub-option')).toHaveLength(1)

    await wrapper.trigger('pointerdown')
    expect(wrapper.findAll('.stub-option')).toHaveLength(2)
  })

  it('hides the search input for non-searchable filters', () => {
    const wrapper = create({ searchable: false })
    expect(wrapper.find('.stub-search').exists()).toBe(false)
    expect(wrapper.get('.filter-dropdown-stub').attributes('data-remote-search')).toBe('false')
  })
})
