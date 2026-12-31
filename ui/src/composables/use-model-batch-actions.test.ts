import { aiConsoleApiClient } from '@/api'
import type { AiModel, DefaultModelSlots } from '@/api/generated'
import { useModelBatchActions } from '@/composables/use-model-batch-actions'
import { Dialog, Toast } from '@halo-dev/components'
import { flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'

const invalidateQueries = vi.fn()

vi.mock('@/api', () => ({
  aiConsoleApiClient: {
    model: {
      batchOperateModels: vi.fn(),
    },
  },
}))
vi.mock('@tanstack/vue-query', () => ({
  useQueryClient: () => ({ invalidateQueries }),
}))
vi.mock('@halo-dev/components', () => ({
  Dialog: { warning: vi.fn() },
  Toast: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
}))

function model(name: string, displayName: string, enabled = true): AiModel {
  return {
    apiVersion: 'aifoundation.halo.run/v1alpha1',
    kind: 'AiModel',
    metadata: { name },
    spec: {
      providerName: 'p1',
      modelId: name,
      displayName,
      enabled,
      modelType: 'language',
    },
  }
}

describe('useModelBatchActions', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(aiConsoleApiClient.model.batchOperateModels).mockResolvedValue({
      data: { action: 'delete', succeeded: ['m1'], failed: [] },
    } as never)
  })

  it('toggles selection, confirms batch delete with default-slot warning, and invalidates queries', async () => {
    const models = ref<AiModel[]>([model('m1', 'Model One'), model('m2', 'Model Two')])
    const slots = ref<DefaultModelSlots>({ languageModelName: 'm1' })

    const batch = useModelBatchActions(models, slots)
    batch.toggleSelection('m1')
    expect(batch.selectedCount.value).toBe(1)

    batch.handleBatchDelete()
    expect(Dialog.warning).toHaveBeenCalledTimes(1)
    const dialogArg = vi.mocked(Dialog.warning).mock.calls[0][0] as {
      description: string
      onConfirm: () => Promise<void>
    }
    expect(dialogArg.description).toContain('Model One（默认语言模型）')

    await dialogArg.onConfirm()
    await flushPromises()

    expect(aiConsoleApiClient.model.batchOperateModels).toHaveBeenCalledWith({
      modelBatchActionRequest: { action: 'delete', names: ['m1'] },
    })
    expect(Toast.success).toHaveBeenCalledWith('成功删除 1 个模型')
    expect(invalidateQueries).toHaveBeenCalled()
    expect(batch.selectedCount.value).toBe(0)
  })

  it('enables selected models directly without confirmation dialog', async () => {
    vi.mocked(aiConsoleApiClient.model.batchOperateModels).mockResolvedValue({
      data: { action: 'enable', succeeded: ['m1', 'm2'], failed: [] },
    } as never)
    const models = ref<AiModel[]>([model('m1', 'One', false), model('m2', 'Two', false)])
    const batch = useModelBatchActions(models)

    batch.toggleAllVisible(true)
    expect(batch.allVisibleSelected.value).toBe(true)

    batch.handleBatchEnable()
    await flushPromises()

    expect(Dialog.warning).not.toHaveBeenCalled()
    expect(aiConsoleApiClient.model.batchOperateModels).toHaveBeenCalledWith({
      modelBatchActionRequest: { action: 'enable', names: ['m1', 'm2'] },
    })
  })

  it('keeps failed selections and formats partial-failure toast details on one line', async () => {
    vi.mocked(aiConsoleApiClient.model.batchOperateModels).mockResolvedValue({
      data: {
        action: 'disable',
        succeeded: ['m1'],
        failed: [
          { name: 'm2', message: '锁定失败甲' },
          { name: 'm3', message: '锁定失败乙' },
        ],
      },
    } as never)
    const models = ref<AiModel[]>([model('m1', 'One'), model('m2', 'Two'), model('m3', 'Three')])
    const batch = useModelBatchActions(models)

    batch.toggleAllVisible(true)
    batch.handleBatchDisable()
    await flushPromises()

    expect(Toast.warning).toHaveBeenCalledTimes(1)
    const toastMessage = vi.mocked(Toast.warning).mock.calls[0][0]
    expect(toastMessage).not.toContain('\n')
    expect(toastMessage).toContain('m2: 锁定失败甲；m3: 锁定失败乙')
    expect(batch.selectedCount.value).toBe(2)
  })
})
