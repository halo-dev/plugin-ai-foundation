<script lang="ts" setup>
import { aiConsoleApiClient } from '@/api'
import type {
  AiModel,
  AiModelSpecAdapterTypeEnum,
  AiModelSpecFeaturesEnum,
  AiProvider,
  ModelParameterConstraints,
} from '@/api/generated'
import {
  QK_MODELS,
  useDiscoverModelsFetch,
  useModelCatalogStatusFetch,
  type DiscoveredModel,
} from '@/composables/use-models-fetch'
import { useProviderTypesFetch } from '@/composables/use-provider-types-fetch'
import {
  capabilityDomainSource,
  capabilitySourceLabel,
  capabilitySummaryLabels,
} from '@/utils/capabilities'
import { setFocus } from '@/utils/focus'
import {
  adapterOptionsForProviderType,
  createModelFromDiscovered,
  discoveredModelProfileForProviderType,
  groupDiscoveredModels,
  modelFeatureOptionsForProviderType,
  modelImportFailureMessage,
  modelTypeOptionsForProviderType,
  summarizeModelImportResults,
  type DiscoveredModelProfiles,
} from '@/utils/model'
import { parameterFeatures, withFeatureSupport } from '@/utils/model-feature-support'
import {
  Toast,
  VButton,
  VEmpty,
  VEntity,
  VEntityContainer,
  VEntityField,
  VLoading,
  VModal,
  VSpace,
  VTag,
} from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { useFuse } from '@vueuse/integrations/useFuse'
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import RiCheckLine from '~icons/ri/check-line'
import ModelCatalogProvenance from './ModelCatalogProvenance.vue'
import ModelCatalogStatus from './ModelCatalogStatus.vue'

const props = defineProps<{
  provider: AiProvider
}>()

const emit = defineEmits<{
  (event: 'close'): void
}>()

const queryClient = useQueryClient()

const modal = ref<InstanceType<typeof VModal> | null>(null)

const providerName = computed(() => props.provider.metadata.name || '')

const { data: models, isLoading, refetch: refetchModels } = useDiscoverModelsFetch(providerName)
const isRefreshingCatalog = ref(false)
const { data: catalogStatus, refetch: refetchCatalogStatus } = useModelCatalogStatusFetch()
const editedModelIds = ref(new Set<string>())
const featureChoices = ref<Record<string, Partial<Record<AiModelSpecFeaturesEnum, boolean>>>>({})

async function refreshCatalog() {
  if (isRefreshingCatalog.value || isImporting.value) return
  isRefreshingCatalog.value = true
  try {
    const { data } = await aiConsoleApiClient.provider.refreshModelCatalog()
    await refetchCatalogStatus()
    if (data.error) {
      Toast.warning(data.error)
    } else {
      Toast.success('能力目录已刷新')
    }
    // Only refresh discovery. Saved models are never updated by this action.
    await refetchModels()
  } catch {
    Toast.warning('能力目录刷新失败，仍可使用当前模型列表')
  } finally {
    isRefreshingCatalog.value = false
  }
}
const {
  data: providerTypes,
  isLoading: isLoadingProviderTypes,
  isError: isProviderTypesError,
  refetch: refetchProviderTypes,
} = useProviderTypesFetch()
const selectedProviderType = computed(() =>
  providerTypes.value?.find((type) => type.providerType === props.provider.spec.providerType),
)

const keyword = shallowRef('')

const allModels = computed(() => models.value?.models || [])

const { results } = useFuse(keyword, allModels, {
  fuseOptions: {
    keys: ['displayName', 'modelId'],
    threshold: 0.3,
  },
})

const filteredModels = computed(() => {
  if (!keyword.value) {
    return allModels.value
  }
  return results.value.map((r) => r.item)
})

const filteredModelGroups = computed(() => groupDiscoveredModels(filteredModels.value))

const selectedModels = ref<Set<string>>(new Set())
const profileOverrides = ref<DiscoveredModelProfiles>({})
const isImporting = shallowRef(false)
const selectedModelCount = computed(() => selectedModels.value.size)
watch([() => catalogStatus.value?.fetchedAt, isLoading], ([fetchedAt, loading]) => {
  if (
    fetchedAt &&
    fetchedAt !== models.value?.catalog?.fetchedAt &&
    !loading &&
    !isRefreshingCatalog.value &&
    !isImporting.value
  ) {
    void refetchModels()
  }
})
const selectedModelsNeedAdapter = computed(() =>
  allModels.value.some(
    (model) => selectedModels.value.has(model.modelId) && !profileFor(model).adapterType,
  ),
)
const selectedVisibleModelCount = computed(() => {
  return filteredModels.value.filter((model) => selectedModels.value.has(model.modelId)).length
})
const allFilteredSelected = computed(() => {
  return (
    filteredModels.value.length > 0 &&
    selectedVisibleModelCount.value === filteredModels.value.length
  )
})
const resultText = computed(() => {
  return keyword.value
    ? `找到 ${filteredModels.value.length} 个模型`
    : `共 ${allModels.value.length} 个模型`
})

const modelTypeOptions = computed(() => modelTypeOptionsForProviderType(selectedProviderType.value))

function featuresEqual(
  a: NonNullable<AiModel['spec']['features']>,
  b: NonNullable<AiModel['spec']['features']>,
) {
  return a.length === b.length && a.every((item, index) => item === b[index])
}

function profileFor(model: DiscoveredModel) {
  return (
    profileOverrides.value[model.modelId] ||
    discoveredModelProfileForProviderType(selectedProviderType.value, model)
  )
}

function featureOptionsFor(model: DiscoveredModel) {
  return modelFeatureOptionsForProviderType(
    selectedProviderType.value,
    profileFor(model).adapterType,
  )
}

function adapterOptionsFor(model: DiscoveredModel) {
  return adapterOptionsForProviderType(selectedProviderType.value, profileFor(model).modelType)
}

function featuresWithChoices(modelId: string, recommended: AiModelSpecFeaturesEnum[] = []) {
  const features = new Set(recommended)
  const choices = featureChoices.value[modelId] || {}
  for (const feature of Object.keys(choices) as AiModelSpecFeaturesEnum[]) {
    if (choices[feature]) features.add(feature)
    else features.delete(feature)
  }
  return [...features]
}

function setModelType(model: DiscoveredModel, event: Event) {
  editedModelIds.value.add(model.modelId)
  const current = profileFor(model)
  const next = discoveredModelProfileForProviderType(selectedProviderType.value, model, {
    ...current,
    modelType: (event.target as HTMLSelectElement).value as AiModel['spec']['modelType'],
    features: featuresWithChoices(model.modelId, current.features),
  })
  profileOverrides.value = {
    ...profileOverrides.value,
    [model.modelId]: next,
  }
}

function setAdapterType(model: DiscoveredModel, event: Event) {
  editedModelIds.value.add(model.modelId)
  const current = profileFor(model)
  profileOverrides.value = {
    ...profileOverrides.value,
    [model.modelId]: discoveredModelProfileForProviderType(selectedProviderType.value, model, {
      ...current,
      adapterType: (event.target as HTMLSelectElement).value as AiModelSpecAdapterTypeEnum,
      features: featuresWithChoices(model.modelId, current.features),
    }),
  }
}

function isSelected(model: DiscoveredModel) {
  return selectedModels.value.has(model.modelId)
}

function isFeatureEnabled(model: DiscoveredModel, feature: AiModelSpecFeaturesEnum) {
  return profileFor(model).features.includes(feature)
}

function toggleFeature(model: DiscoveredModel, feature: AiModelSpecFeaturesEnum) {
  if (!featureOptionsFor(model).some((item) => item.value === feature)) {
    return
  }
  const profile = profileFor(model)
  const enabled = !profile.features.includes(feature)
  featureChoices.value[model.modelId] = {
    ...featureChoices.value[model.modelId],
    [feature]: enabled,
  }
  let features = profile.features
  if (!profile.features.includes(feature)) {
    features = [...profile.features, feature]
  } else {
    features = profile.features.filter((item) => item !== feature)
  }
  profileOverrides.value = {
    ...profileOverrides.value,
    [model.modelId]: {
      ...profile,
      features,
    },
  }
}

function manualFeatureConstraints(model: DiscoveredModel) {
  if (profileFor(model).modelType !== 'language') return undefined
  let constraints: ModelParameterConstraints | undefined
  const supportedFeatures = featureOptionsFor(model).map((option) => option.value)
  for (const feature of parameterFeatures) {
    const enabled = featureChoices.value[model.modelId]?.[feature]
    if (enabled !== undefined && supportedFeatures.includes(feature)) {
      constraints = withFeatureSupport(constraints, feature, enabled)
    }
  }
  return constraints
}

function capabilitySourceLabels(model: DiscoveredModel) {
  const domains = [
    ['language', '语言能力'],
    ['imageGeneration', '图像能力'],
  ] as const
  return domains
    .map(([domain, label]) => {
      const source = capabilityDomainSource(model.capabilities, model.capabilitySources, domain)
      return source ? `${label}: ${capabilitySourceLabel(source, model.catalogMatch, domain)}` : ''
    })
    .filter(Boolean)
}

function toggleSelection(model: DiscoveredModel) {
  if (selectedModels.value.has(model.modelId)) {
    selectedModels.value.delete(model.modelId)
  } else {
    selectedModels.value.add(model.modelId)
  }
}

function toggleFilteredSelection() {
  const next = new Set(selectedModels.value)
  if (allFilteredSelected.value) {
    filteredModels.value.forEach((model) => next.delete(model.modelId))
  } else {
    filteredModels.value.forEach((model) => next.add(model.modelId))
  }
  selectedModels.value = next
}

function clearSelection() {
  selectedModels.value = new Set()
}

async function handleImport() {
  if (isImporting.value) return

  const data = allModels.value.filter((model) => selectedModels.value.has(model.modelId))

  if (data.length === 0) return

  isImporting.value = true
  try {
    const results = await Promise.allSettled(
      data.map(async (model) => {
        const newModel = createModelFromDiscovered(
          providerName.value,
          model,
          {
            ...profileFor(model),
            parameterConstraints: manualFeatureConstraints(model),
          },
          selectedProviderType.value,
        )

        await aiConsoleApiClient.model.createModel({
          aiModel: newModel,
        })
        return model.modelId
      }),
    )

    const { succeeded, failed } = summarizeModelImportResults(data, results)

    if (failed.length > 0) {
      const failedIds = failed.map(modelImportFailureMessage).join('\n')
      Toast.warning(`导入完成：成功 ${succeeded} 个，失败 ${failed.length} 个\n${failedIds}`)
    } else {
      Toast.success(`成功导入 ${succeeded} 个模型`)
    }

    modal.value?.close()

    if (succeeded > 0) {
      queryClient.invalidateQueries({ queryKey: [QK_MODELS] })
    }
  } finally {
    isImporting.value = false
  }
}

watch(
  [allModels, selectedProviderType],
  ([items, providerType]) => {
    const nextProfiles: DiscoveredModelProfiles = {}
    for (const model of items) {
      const previous = editedModelIds.value.has(model.modelId)
        ? profileOverrides.value[model.modelId]
        : undefined
      nextProfiles[model.modelId] = discoveredModelProfileForProviderType(providerType, model, {
        modelType: previous?.modelType || model.modelType,
        adapterType: previous?.adapterType || model.adapterType,
        features: featuresWithChoices(model.modelId, model.features),
      })
    }
    selectedModels.value = new Set(
      [...selectedModels.value].filter((id) => items.some((item) => item.modelId === id)),
    )
    const isUnchanged =
      Object.keys(nextProfiles).length === Object.keys(profileOverrides.value).length &&
      Object.entries(nextProfiles).every(([modelId, profile]) => {
        const existing = profileOverrides.value[modelId]
        return (
          existing &&
          existing.modelType === profile.modelType &&
          existing.adapterType === profile.adapterType &&
          featuresEqual(existing.features, profile.features)
        )
      })
    if (!isUnchanged) {
      profileOverrides.value = nextProfiles
    }
  },
  { immediate: true },
)

onMounted(() => {
  setFocus('model-discovery-search-input')
})
</script>

<template>
  <VModal
    title="从供应商获取模型"
    ref="modal"
    :width="920"
    mount-to-body
    :centered="false"
    :body-class="['!p-0']"
    @close="emit('close')"
  >
    <div class=":uno: bg-gray-50/60 flex flex-col max-h-[72vh] min-h-0">
      <div class=":uno: px-4 py-3 border-b border-gray-100 bg-white flex-none">
        <div class=":uno: mb-3 flex flex-col gap-3 sm:flex-row sm:items-start">
          <div class=":uno: flex-1 min-w-0">
            <div class=":uno: text-sm text-gray-950 font-semibold">
              {{ selectedProviderType?.displayName || provider.spec.providerType }}
            </div>
            <div class=":uno: text-xs text-gray-500 mt-1 flex flex-wrap gap-2 items-center">
              <span>{{ resultText }}</span>
              <span class=":uno: rounded-full bg-gray-300 h-1 w-1"></span>
              <span>已选择 {{ selectedModelCount }} 个</span>
            </div>
          </div>
          <div class=":uno: flex flex-wrap gap-2 items-center">
            <VButton
              size="sm"
              @click="toggleFilteredSelection"
              :disabled="filteredModels.length === 0"
            >
              {{ allFilteredSelected ? '取消当前选择' : '选择所有' }}
            </VButton>
            <VButton size="sm" @click="clearSelection" :disabled="selectedModelCount === 0">
              清空选择
            </VButton>
          </div>
        </div>
        <SearchInput
          id="model-discovery-search-input"
          sync
          v-model="keyword"
          placeholder="搜索模型名称或供应商模型 ID..."
        />
      </div>
      <ModelCatalogStatus
        :status="catalogStatus"
        :refreshing="isRefreshingCatalog"
        :disabled="isImporting"
        @refresh="refreshCatalog"
      />
      <div class=":uno: flex-1 min-h-0 overflow-y-auto">
        <VLoading v-if="isLoading || isLoadingProviderTypes" />
        <div
          v-else-if="isProviderTypesError || !selectedProviderType"
          class=":uno: text-sm text-gray-500 px-4 py-12 flex flex-col gap-3 items-center"
        >
          <span>无法加载供应商接口信息</span>
          <VButton size="sm" @click="refetchProviderTypes()">重试</VButton>
        </div>
        <VEmpty v-else-if="allModels.length === 0" title="无数据" message="无法获取到模型列表" />
        <VEmpty
          v-else-if="filteredModels.length === 0"
          title="无匹配结果"
          message="未找到匹配的模型"
        />
        <div v-else class=":uno: p-3 flex flex-col gap-3">
          <section
            v-for="group in filteredModelGroups"
            :key="group.key"
            class=":uno: border border-gray-100 rounded-lg bg-white overflow-hidden"
          >
            <div
              class=":uno: px-4 py-2.5 border-b border-gray-100 bg-gray-50/90 flex items-center top-0 justify-between sticky z-1 backdrop-blur"
            >
              <div class=":uno: text-xs text-gray-900 font-medium">
                {{ group.label }}
              </div>
              <VTag>{{ group.models.length }} 个</VTag>
            </div>
            <VEntityContainer>
              <VEntity
                @click="toggleSelection(model)"
                v-for="model in group.models"
                :key="model.modelId"
                :class="{
                  ':uno: bg-blue-50/40 hover:bg-blue-50/60': isSelected(model),
                }"
              >
                <template #checkbox>
                  <input
                    @click.stop
                    type="checkbox"
                    :checked="isSelected(model)"
                    @change="toggleSelection(model)"
                  />
                </template>
                <template #start>
                  <VEntityField
                    :title="model.displayName || model.modelId"
                    :description="
                      model.displayName && model.displayName !== model.modelId
                        ? `供应商模型 ID: ${model.modelId}`
                        : ''
                    "
                  />
                </template>
                <template #end>
                  <div
                    class=":uno: flex flex-col gap-2 max-w-[34rem] w-full items-stretch sm:items-end"
                    @click.stop
                  >
                    <div class=":uno: flex flex-wrap gap-2 items-center justify-end">
                      <select
                        :value="profileFor(model).modelType"
                        class=":uno: select-default min-w-30"
                        @change="setModelType(model, $event)"
                      >
                        <option
                          v-for="item in modelTypeOptions"
                          :key="item.value"
                          :value="item.value"
                        >
                          {{ item.label }}
                        </option>
                      </select>
                      <select
                        v-if="adapterOptionsFor(model).length > 1"
                        :value="profileFor(model).adapterType || ''"
                        :aria-label="`${model.displayName || model.modelId} 调用接口`"
                        class=":uno: select-default min-w-36"
                        @change="setAdapterType(model, $event)"
                      >
                        <option disabled value="">选择调用接口</option>
                        <option
                          v-for="item in adapterOptionsFor(model)"
                          :key="item.value"
                          :value="item.value"
                        >
                          {{ item.label }}
                        </option>
                      </select>
                    </div>
                    <div class=":uno: flex flex-wrap gap-1.5 justify-end">
                      <button
                        v-for="item in featureOptionsFor(model)"
                        :key="item.value"
                        type="button"
                        class=":uno: text-xs px-2 border rounded-md inline-flex gap-1 h-7 transition items-center"
                        :class="
                          isFeatureEnabled(model, item.value)
                            ? ':uno: border-blue-200 bg-blue-50 text-blue-700 hover:bg-blue-100'
                            : ':uno: border-gray-200 bg-white text-gray-500 hover:border-gray-300 hover:bg-gray-50 hover:text-gray-700'
                        "
                        :aria-pressed="isFeatureEnabled(model, item.value)"
                        @click="toggleFeature(model, item.value)"
                      >
                        <RiCheckLine
                          v-if="isFeatureEnabled(model, item.value)"
                          class=":uno: size-3.5"
                        />
                        {{ item.label }}
                      </button>
                    </div>
                    <div
                      v-if="
                        capabilitySummaryLabels(model.capabilities).length ||
                        capabilitySourceLabels(model).length
                      "
                      class=":uno: flex flex-wrap gap-1.5 justify-end"
                    >
                      <VTag
                        v-for="capability in capabilitySummaryLabels(model.capabilities)"
                        :key="capability"
                      >
                        {{ capability }}
                      </VTag>
                      <span
                        v-for="source in capabilitySourceLabels(model)"
                        :key="source"
                        class=":uno: text-xs text-gray-500 leading-6 px-2 rounded bg-gray-50 inline-flex h-6 items-center"
                      >
                        {{ source }}
                      </span>
                    </div>
                    <ModelCatalogProvenance v-if="model.catalogMatch" :match="model.catalogMatch" />
                  </div>
                </template>
              </VEntity>
            </VEntityContainer>
          </section>
        </div>
      </div>
    </div>
    <template #footer>
      <div class=":uno: flex flex-col gap-3 w-full sm:flex-row sm:items-center sm:justify-between">
        <div class=":uno: text-sm text-gray-500">
          已选择 {{ selectedModelCount }} 个模型
          <span v-if="selectedModelsNeedAdapter"> · 请选择调用接口</span>
        </div>
        <VSpace>
          <VButton
            color="neutral"
            variant="solid"
            @click="handleImport"
            :loading="isImporting"
            :disabled="
              selectedModelCount === 0 ||
              selectedModelsNeedAdapter ||
              isImporting ||
              isRefreshingCatalog
            "
          >
            {{ selectedModelCount > 0 ? `导入 ${selectedModelCount} 个模型` : '导入' }}
          </VButton>
          <VButton @click="modal?.close()">关闭</VButton>
        </VSpace>
      </div>
    </template>
  </VModal>
</template>
