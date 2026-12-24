import { aiConsoleApiClient } from '@/api'
import type { AiProvider } from '@/api/generated'
import { QK_DEFAULT_MODEL_SLOTS } from '@/composables/use-default-model-slots-fetch'
import { QK_MODEL_OPTIONS } from '@/composables/use-model-options-fetch'
import { QK_MODEL_PARAMETERS } from '@/composables/use-model-parameters'
import { QK_PROVIDER, QK_PROVIDERS } from '@/composables/use-providers-fetch'
import ProviderEditingModal from '@/views/components/ProviderEditingModal.vue'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'

const invalidateQueries = vi.fn()

vi.mock('@/api', () => ({
  aiConsoleApiClient: {
    provider: {
      updateProvider: vi.fn(),
      testProviderConnectivity: vi.fn(),
    },
  },
}))

vi.mock('@tanstack/vue-query', () => ({
  useQueryClient: () => ({ invalidateQueries }),
  useMutation: ({
    mutationFn,
    onSuccess,
  }: {
    mutationFn: (value: unknown) => Promise<unknown>
    onSuccess?: () => Promise<void> | void
  }) => ({
    mutate: async (value: unknown) => {
      await mutationFn(value)
      await onSuccess?.()
    },
    isPending: ref(false),
  }),
}))

vi.mock('@halo-dev/components', () => {
  const Stub = {
    template: '<div><slot /><slot name="footer" /></div>',
    methods: { close: vi.fn() },
  }
  return {
    Toast: { success: vi.fn(), error: vi.fn() },
    VButton: Stub,
    VModal: Stub,
    VSpace: Stub,
  }
})

describe('ProviderEditingModal regression', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('catches connectivity check failure without unhandled rejection and invalidates caches', async () => {
    vi.mocked(aiConsoleApiClient.provider.updateProvider).mockResolvedValue({} as never)
    vi.mocked(aiConsoleApiClient.provider.testProviderConnectivity).mockRejectedValue(
      new Error('connectivity check failed'),
    )

    const provider: AiProvider = {
      apiVersion: 'aifoundation.halo.run/v1alpha1',
      kind: 'AiProvider',
      metadata: { name: 'openai-prod' },
      spec: {
        providerType: 'openai',
        displayName: 'OpenAI',
        enabled: true,
      },
    }

    const wrapper = mount(ProviderEditingModal, {
      props: { provider },
      global: {
        stubs: {
          ProviderForm: {
            name: 'ProviderForm',
            emits: ['submit'],
            template: '<form />',
          },
        },
      },
    })

    wrapper.findComponent({ name: 'ProviderForm' }).vm.$emit('submit', {
      displayName: 'OpenAI Updated',
    })
    await flushPromises()

    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: [QK_PROVIDERS] })
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: [QK_MODEL_OPTIONS] })
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: [QK_DEFAULT_MODEL_SLOTS] })
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: [QK_MODEL_PARAMETERS] })
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: [QK_PROVIDER, 'openai-prod'] })
    wrapper.unmount()
  })
})
