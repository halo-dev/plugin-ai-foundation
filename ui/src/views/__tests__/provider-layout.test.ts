import { AI_FOUNDATION_ROUTE_NAMES } from '@/routes'
import ProviderConfigView from '@/views/ProviderConfigView.vue'
import ProviderManager from '@/views/ProviderManager.vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/providers',
        name: AI_FOUNDATION_ROUTE_NAMES.PROVIDERS,
        component: ProviderConfigView,
      },
      {
        path: '/test',
        name: AI_FOUNDATION_ROUTE_NAMES.TEST,
        component: { render: () => null },
      },
    ],
  })
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('provider config layout', () => {
  it('only enables full-height page fill for the test workbench route', async () => {
    const router = createTestRouter()
    await router.push({ name: AI_FOUNDATION_ROUTE_NAMES.PROVIDERS })
    await router.isReady()

    const wrapper = mount(ProviderManager, {
      global: {
        plugins: [router],
        stubs: {
          SegmentedTabs: true,
          RouterView: true,
        },
      },
    })

    expect(wrapper.find('.v-page').classes()).not.toContain('v-page--fill')

    await router.push({ name: AI_FOUNDATION_ROUTE_NAMES.TEST })
    await nextTick()
    expect(wrapper.find('.v-page').classes()).toContain('v-page--fill')

    await router.push({ name: AI_FOUNDATION_ROUTE_NAMES.PROVIDERS })
    await nextTick()
    expect(wrapper.find('.v-page').classes()).not.toContain('v-page--fill')
    wrapper.unmount()
  })

  it('scrolls the window back to top when the selected provider changes', async () => {
    const router = createTestRouter()
    await router.push({
      name: AI_FOUNDATION_ROUTE_NAMES.PROVIDERS,
      query: { provider: 'provider-a' },
    })
    await router.isReady()

    const scrollTo = vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
    const wrapper = mount(ProviderConfigView, {
      global: {
        plugins: [router],
        stubs: {
          ProviderList: true,
          ProviderDetail: true,
        },
      },
    })
    await flushPromises()
    expect(scrollTo).not.toHaveBeenCalled()

    await router.push({ query: { provider: 'provider-b' } })
    await nextTick()
    expect(scrollTo).toHaveBeenCalledWith({ top: 0 })

    wrapper.unmount()
  })
})
