import type {
  AiModel,
  AiModelSpecAdapterTypeEnum,
  AiModelSpecFeaturesEnum,
  ModelParameterConstraints,
  ProviderTypeInfo,
} from '@/api/generated'
import type { DiscoveredModel } from '@/composables/use-models-fetch'
import {
  adapterOptionsForProviderType,
  discoveredModelProfileForProviderType,
  modelFeatureOptionsForProviderType,
  type DiscoveredModelProfiles,
} from '@/utils/model'
import { parameterFeatures, withFeatureSupport } from '@/utils/model-feature-support'
import { ref, watch, type Ref } from 'vue'

export interface DiscoveredModelProfilesContext {
  selectedProviderType: Ref<ProviderTypeInfo | undefined>
  allModels: Ref<DiscoveredModel[]>
}

export function useDiscoveredModelProfiles(ctx: DiscoveredModelProfilesContext) {
  const editedModelIds = ref(new Set<string>())
  const featureChoices = ref<Record<string, Partial<Record<AiModelSpecFeaturesEnum, boolean>>>>({})
  const profileOverrides = ref<DiscoveredModelProfiles>({})

  function profileFor(model: DiscoveredModel) {
    return (
      profileOverrides.value[model.modelId] ||
      discoveredModelProfileForProviderType(ctx.selectedProviderType.value, model)
    )
  }

  function featureOptionsFor(model: DiscoveredModel) {
    return modelFeatureOptionsForProviderType(
      ctx.selectedProviderType.value,
      profileFor(model).adapterType,
    )
  }

  function adapterOptionsFor(model: DiscoveredModel) {
    return adapterOptionsForProviderType(
      ctx.selectedProviderType.value,
      profileFor(model).modelType,
    )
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

  function setModelType(model: DiscoveredModel, modelType: AiModel['spec']['modelType']) {
    editedModelIds.value.add(model.modelId)
    const current = profileFor(model)
    const next = discoveredModelProfileForProviderType(ctx.selectedProviderType.value, model, {
      ...current,
      modelType,
      features: featuresWithChoices(model.modelId, current.features),
    })
    profileOverrides.value = { ...profileOverrides.value, [model.modelId]: next }
  }

  function setAdapterType(model: DiscoveredModel, adapterType: AiModelSpecAdapterTypeEnum) {
    editedModelIds.value.add(model.modelId)
    const current = profileFor(model)
    profileOverrides.value = {
      ...profileOverrides.value,
      [model.modelId]: discoveredModelProfileForProviderType(
        ctx.selectedProviderType.value,
        model,
        {
          ...current,
          adapterType,
          features: featuresWithChoices(model.modelId, current.features),
        },
      ),
    }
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
    const features = enabled
      ? [...profile.features, feature]
      : profile.features.filter((item) => item !== feature)
    profileOverrides.value = {
      ...profileOverrides.value,
      [model.modelId]: { ...profile, features },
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

  watch(
    [ctx.allModels, ctx.selectedProviderType],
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
      const currentKeys = Object.keys(profileOverrides.value)
      const isUnchanged =
        Object.keys(nextProfiles).length === currentKeys.length &&
        Object.entries(nextProfiles).every(([modelId, profile]) => {
          const existing = profileOverrides.value[modelId]
          return (
            existing &&
            existing.modelType === profile.modelType &&
            existing.adapterType === profile.adapterType &&
            existing.features.length === profile.features.length &&
            existing.features.every((feature, index) => feature === profile.features[index])
          )
        })
      if (!isUnchanged) {
        profileOverrides.value = nextProfiles
      }
    },
    { immediate: true },
  )

  return {
    profileFor,
    featureOptionsFor,
    adapterOptionsFor,
    setModelType,
    setAdapterType,
    isFeatureEnabled,
    toggleFeature,
    manualFeatureConstraints,
  }
}
