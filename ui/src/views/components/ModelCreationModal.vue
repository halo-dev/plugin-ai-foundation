<script lang="ts" setup>
import { aiConsoleApiClient } from '@/api'
import type { AiModel, AiProvider } from '@/api/generated'
import { AiModelSpecDiscoveryConfidenceEnum, AiModelSpecDiscoverySourceEnum } from '@/api/generated'
import { QK_DEFAULT_MODEL_SLOTS } from '@/composables/use-default-model-slots-fetch'
import { QK_MODEL_OPTIONS } from '@/composables/use-model-options-fetch'
import { QK_MODELS } from '@/composables/use-models-fetch'
import type { ModelFormState } from '@/types/form'
import { Toast, VButton, VModal, VSpace } from '@halo-dev/components'
import { useMutation, useQueryClient } from '@tanstack/vue-query'
import { computed, useTemplateRef } from 'vue'
import ModelForm from './ModelForm.vue'

const props = defineProps<{
  provider: AiProvider
}>()

const emit = defineEmits<{
  (event: 'close'): void
}>()

const queryClient = useQueryClient()

const modal = useTemplateRef<InstanceType<typeof VModal>>('modal')
const form = useTemplateRef<InstanceType<typeof ModelForm>>('form')

const providerName = computed(() => props.provider.metadata.name)
const providerType = computed(() => props.provider.spec.providerType)

const { mutate, isPending } = useMutation({
  mutationFn: async (formState: ModelFormState) => {
    return await aiConsoleApiClient.model.createModel({
      aiModel: {
        apiVersion: 'aifoundation.halo.run/v1alpha1',
        kind: 'AiModel',
        metadata: { name: '' },
        spec: {
          providerName: providerName.value,
          modelId: formState.modelId,
          displayName: formState.displayName,
          enabled: formState.enabled,
          modelType: formState.modelType,
          features: formState.features?.length ? formState.features : undefined,
          capabilities: formState.capabilities,
          capabilitySources: formState.capabilitySources,
          parameterMappings: formState.parameterMappings,
          parameterConstraints: formState.parameterConstraints,
          catalogParameters: formState.catalogParameters,
          nativeOptions: formState.nativeOptions,
          discoverySource: AiModelSpecDiscoverySourceEnum.Manual,
          discoveryConfidence: AiModelSpecDiscoveryConfidenceEnum.High,
          ...(formState.adapterType ? { adapterType: formState.adapterType } : {}),
        } as AiModel['spec'],
      },
    })
  },
  onSuccess: () => {
    Toast.success('模型创建成功')
    modal.value?.close()
    queryClient.invalidateQueries({ queryKey: [QK_MODELS] })
    queryClient.invalidateQueries({ queryKey: [QK_MODEL_OPTIONS] })
    queryClient.invalidateQueries({ queryKey: [QK_DEFAULT_MODEL_SLOTS] })
  },
})

function onSubmit(data: ModelFormState) {
  mutate(data)
}
</script>

<template>
  <VModal
    mount-to-body
    title="创建模型"
    :centered="false"
    :width="600"
    ref="modal"
    @close="emit('close')"
  >
    <ModelForm
      ref="form"
      :provider-name="providerName"
      :provider-type="providerType"
      :inherited-mappings="provider.spec.parameterMappings"
      @submit="onSubmit"
    />
    <template #footer>
      <VSpace>
        <VButton
          color="neutral"
          variant="solid"
          :loading="isPending || form?.isSubmitting"
          @click="form?.submit()"
        >
          保存
        </VButton>
        <VButton @click="modal?.close()">取消</VButton>
      </VSpace>
    </template>
  </VModal>
</template>
