package run.halo.aifoundation.endpoint;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import run.halo.aifoundation.capability.CapabilitySource;
import run.halo.aifoundation.capability.ImageGenerationCapability;
import run.halo.aifoundation.capability.InputSource;
import run.halo.aifoundation.capability.LanguageCapability;
import run.halo.aifoundation.capability.ModelCapabilities;
import run.halo.aifoundation.capability.ModelCapabilitySources;
import run.halo.aifoundation.catalog.ModelCatalogMatch;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.extension.ModelParameterConstraints;
import run.halo.aifoundation.extension.ModelParameterProfile;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.DiscoveryConfidence;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;
import run.halo.app.extension.Metadata;

@Component
class ModelSyncMerger {

    private static final List<ModelFeature> PARAMETER_FEATURES =
            List.of(ModelFeature.TOOL_CALL, ModelFeature.STRUCTURED_OUTPUT, ModelFeature.REASONING);

    record MergeResult(AiModel merged, boolean changed) {}

    AiModel buildNewModel(
            AiProvider provider,
            AiProviderType providerType,
            ProviderModelsSyncRequest.ModelSyncCreateItem item,
            @Nullable DiscoveredModel discovered) {
        var model = new AiModel();
        model.setMetadata(new Metadata());

        var spec = new AiModel.AiModelSpec();
        spec.setProviderName(provider.getMetadata().getName());
        spec.setModelId(item.modelId());
        var displayName = item.displayName() != null && !item.displayName().isBlank()
                ? item.displayName().trim()
                : (discovered != null
                                && discovered.displayName() != null
                                && !discovered.displayName().isBlank()
                        ? discovered.displayName()
                        : item.modelId());
        spec.setDisplayName(displayName);
        spec.setEnabled(true);

        var modelType = item.modelType() != null
                ? item.modelType()
                : (discovered != null && discovered.modelType() != null ? discovered.modelType() : ModelType.LANGUAGE);
        spec.setModelType(modelType);

        var adapterType = item.adapterType();
        if (adapterType == null && discovered != null && discovered.modelType() == modelType) {
            adapterType = discovered.adapterType() != null
                    ? discovered.adapterType()
                    : providerType.recommendAdapterType(discovered).orElse(null);
        }
        if (adapterType == null) {
            adapterType = providerType.recommendAdapterType(modelType).orElse(null);
        }
        spec.setAdapterType(adapterType);

        var supportedFeatures = supportedFeaturesFor(providerType, adapterType);
        var requestedFeatures = item.features() != null
                ? new ArrayList<>(item.features())
                : (discovered != null ? new ArrayList<>(discovered.features()) : new ArrayList<ModelFeature>());

        var manualConstraints = copyConstraints(item.parameterConstraints());
        if (modelType == ModelType.LANGUAGE && discovered != null) {
            for (var feature : PARAMETER_FEATURES) {
                boolean wasIncluded = discovered.features().contains(feature);
                boolean nowIncluded = requestedFeatures.contains(feature);
                if (wasIncluded != nowIncluded && featureSupport(feature, manualConstraints) == null) {
                    manualConstraints = withFeatureSupport(manualConstraints, feature, nowIncluded);
                }
            }
        }
        manualConstraints = filterFeatureSupport(manualConstraints, supportedFeatures);
        spec.setParameterConstraints(manualConstraints);

        var discoveredProfile = discovered != null ? discovered.catalogParameters() : null;
        if (discoveredProfile != null
                && discovered.modelType() == modelType
                && adapterType == discoveredProfile.getAdapterType()
                && Objects.equals(discoveredProfile.getModelId(), item.modelId())) {
            spec.setCatalogParameters(discoveredProfile);
        }

        var mergedFeatures = applyConstraintFeatures(
                requestedFeatures,
                spec.getCatalogParameters(),
                manualConstraints,
                provider.getSpec().getParameterMappings(),
                null,
                supportedFeatures);
        spec.setFeatures(mergedFeatures);

        if (discovered != null) {
            spec.setDiscoverySource(discovered.source());
            spec.setDiscoveryConfidence(discovered.confidence());
            applyDiscoveredCapabilitiesForCreate(spec, discovered, modelType, adapterType);
            if (discovered.catalogMatch() != null && discovered.modelType() == modelType) {
                spec.setCatalogMatch(reconcileCatalogMatchForCreate(spec, discovered, adapterType));
            }
        } else {
            spec.setDiscoverySource(DiscoverySource.MANUAL);
            spec.setDiscoveryConfidence(DiscoveryConfidence.HIGH);
        }

        spec.setNativeOptions(Map.of());
        model.setSpec(spec);
        return model;
    }

    MergeResult mergeExistingModel(
            AiModel existing,
            DiscoveredModel discovered,
            AiProvider provider,
            AiProviderType providerType,
            ProviderModelsSyncRequest.ModelSyncUpdateItem options) {
        var originalSpec = existing.getSpec();
        var mergedSpec = copySpec(originalSpec);
        boolean changed = false;

        var discoveredAdapter = resolveEffectiveAdapter(discovered, providerType);
        var targetModelType = originalSpec.getModelType();
        var targetAdapterType = originalSpec.getAdapterType();

        if (options.syncStructure()) {
            if (discovered.modelType() != null && targetModelType != discovered.modelType()) {
                mergedSpec.setModelType(discovered.modelType());
                targetModelType = discovered.modelType();
                changed = true;
            }
            if (discoveredAdapter != null && targetAdapterType != discoveredAdapter) {
                mergedSpec.setAdapterType(discoveredAdapter);
                targetAdapterType = discoveredAdapter;
                changed = true;
            }
        }

        if (options.syncDisplayName()
                && discovered.displayName() != null
                && !discovered.displayName().isBlank()
                && !Objects.equals(originalSpec.getDisplayName(), discovered.displayName())) {
            mergedSpec.setDisplayName(discovered.displayName());
            changed = true;
        }

        var languageManual = isLanguageDomainManual(originalSpec);
        var imageManual = isImageDomainManual(originalSpec);

        // Merge capabilities per domain while preserving manual overrides unless explicitly opted in.
        if (mergeCapabilities(
                originalSpec, mergedSpec, discovered, targetModelType, languageManual, imageManual, options)) {
            changed = true;
        }

        // Update catalogParameters if compatible with target model/adapter.
        var desiredCatalogParameters = compatibleCatalogParameters(
                discovered.catalogParameters(),
                provider,
                providerType,
                mergedSpec.getModelId(),
                targetModelType,
                targetAdapterType);
        if (desiredCatalogParameters != null) {
            if (!Objects.equals(originalSpec.getCatalogParameters(), desiredCatalogParameters)) {
                mergedSpec.setCatalogParameters(desiredCatalogParameters);
                changed = true;
            }
        } else if (options.syncStructure()
                && originalSpec.getCatalogParameters() != null
                && !matchesIdentity(
                        originalSpec.getCatalogParameters(),
                        providerType.getProviderType(),
                        mergedSpec.getModelId(),
                        targetAdapterType)) {
            mergedSpec.setCatalogParameters(null);
            changed = true;
        }

        // Merge features while honoring parameterConstraints and manual language domain protection.
        var desiredFeatures = computeMergedFeatures(
                originalSpec,
                discovered,
                provider,
                providerType,
                targetModelType,
                targetAdapterType,
                desiredCatalogParameters != null ? desiredCatalogParameters : mergedSpec.getCatalogParameters(),
                options.overwriteManualCapabilities());
        if (!sameFeatureSet(originalSpec.getFeatures(), desiredFeatures)) {
            mergedSpec.setFeatures(desiredFeatures);
            changed = true;
        }

        // Update discovery provenance when non-manual or explicitly overwriting.
        var existingSource = originalSpec.getDiscoverySource();
        if (existingSource != DiscoverySource.MANUAL || options.overwriteManualCapabilities()) {
            if (discovered.source() != null && existingSource != discovered.source()) {
                mergedSpec.setDiscoverySource(discovered.source());
                changed = true;
            }
            if (discovered.confidence() != null && originalSpec.getDiscoveryConfidence() != discovered.confidence()) {
                mergedSpec.setDiscoveryConfidence(discovered.confidence());
                changed = true;
            }
        }

        // Update catalogMatch provenance when modelType matches.
        if (discovered.catalogMatch() != null && targetModelType == discovered.modelType()) {
            var nextCatalogMatch = filterCatalogMatchForMerge(
                    discovered.catalogMatch(),
                    mergedSpec,
                    languageManual && !options.overwriteManualCapabilities(),
                    imageManual && !options.overwriteManualCapabilities());
            if (!catalogMatchEffectivelyEqual(originalSpec.getCatalogMatch(), nextCatalogMatch) && changed) {
                mergedSpec.setCatalogMatch(nextCatalogMatch);
            }
        } else if (options.syncStructure()
                && targetModelType != discovered.modelType()
                && originalSpec.getCatalogMatch() != null) {
            mergedSpec.setCatalogMatch(null);
            changed = true;
        }

        var merged = new AiModel();
        merged.setMetadata(existing.getMetadata());
        merged.setSpec(mergedSpec);
        return new MergeResult(merged, changed);
    }

    List<ModelFeature> computeMergedFeatures(
            AiModel.AiModelSpec localSpec,
            DiscoveredModel discovered,
            AiProvider provider,
            AiProviderType providerType,
            ModelType targetModelType,
            @Nullable AdapterType targetAdapterType,
            @Nullable ModelParameterProfile effectiveCatalogProfile,
            boolean overwriteManualCapabilities) {
        var supported = supportedFeaturesFor(providerType, targetAdapterType);
        if (targetModelType != ModelType.LANGUAGE) {
            var result = new LinkedHashSet<ModelFeature>();
            for (var f : discovered.features()) {
                if (supported.contains(f)) {
                    result.add(f);
                }
            }
            return List.copyOf(result);
        }

        var localFeatures = localSpec.getFeatures() != null ? localSpec.getFeatures() : List.<ModelFeature>of();
        var merged = new LinkedHashSet<ModelFeature>();
        for (var f : discovered.features()) {
            if (supported.contains(f)) {
                merged.add(f);
            }
        }

        if (isLanguageDomainManual(localSpec) && !overwriteManualCapabilities) {
            preserveFeature(merged, localFeatures, ModelFeature.VISION, supported);
            preserveFeature(merged, localFeatures, ModelFeature.AUDIO_INPUT, supported);
        }

        return applyConstraintFeatures(
                List.copyOf(merged),
                effectiveCatalogProfile,
                localSpec.getParameterConstraints(),
                provider.getSpec() != null ? provider.getSpec().getParameterMappings() : null,
                localSpec.getParameterMappings(),
                supported);
    }

    @Nullable
    AdapterType resolveEffectiveAdapter(DiscoveredModel discovered, AiProviderType providerType) {
        if (discovered.adapterType() != null) {
            return discovered.adapterType();
        }
        return providerType.recommendAdapterType(discovered).orElse(null);
    }

    boolean isLanguageDomainManual(AiModel.AiModelSpec spec) {
        return effectiveLanguageSource(spec) == CapabilitySource.MANUAL;
    }

    boolean isImageDomainManual(AiModel.AiModelSpec spec) {
        return effectiveImageSource(spec) == CapabilitySource.MANUAL;
    }

    CapabilitySource effectiveLanguageSource(AiModel.AiModelSpec spec) {
        if (spec.getCapabilitySources() != null && spec.getCapabilitySources().getLanguage() != null) {
            var s = spec.getCapabilitySources().getLanguage();
            if (s != CapabilitySource.UNKNOWN) {
                return s;
            }
        }
        if (spec.getCapabilities() != null
                && spec.getCapabilities().getSources() != null
                && spec.getCapabilities().getSources().getLanguage() != null) {
            return spec.getCapabilities().getSources().getLanguage();
        }
        return CapabilitySource.UNKNOWN;
    }

    CapabilitySource effectiveImageSource(AiModel.AiModelSpec spec) {
        if (spec.getCapabilitySources() != null && spec.getCapabilitySources().getImageGeneration() != null) {
            var s = spec.getCapabilitySources().getImageGeneration();
            if (s != CapabilitySource.UNKNOWN) {
                return s;
            }
        }
        if (spec.getCapabilities() != null
                && spec.getCapabilities().getSources() != null
                && spec.getCapabilities().getSources().getImageGeneration() != null) {
            return spec.getCapabilities().getSources().getImageGeneration();
        }
        return CapabilitySource.UNKNOWN;
    }

    @Nullable
    LanguageCapability normalizeLanguageForComparison(
            @Nullable LanguageCapability discovered, @Nullable LanguageCapability local) {
        if (discovered == null) {
            return null;
        }
        var copy = copyLanguage(discovered);
        // reasoningHistory is administrator-configured tri-state; discovered never overwrites an existing choice.
        if (copy.getReasoningHistory() == null && local != null && local.getReasoningHistory() != null) {
            copy.setReasoningHistory(local.getReasoningHistory());
        }
        return copy;
    }

    boolean sameFeatureSet(@Nullable List<ModelFeature> a, @Nullable List<ModelFeature> b) {
        var setA = a == null ? Set.<ModelFeature>of() : Set.copyOf(a);
        var setB = b == null ? Set.<ModelFeature>of() : Set.copyOf(b);
        return setA.equals(setB);
    }

    private boolean mergeCapabilities(
            AiModel.AiModelSpec original,
            AiModel.AiModelSpec target,
            DiscoveredModel discovered,
            ModelType targetModelType,
            boolean languageManual,
            boolean imageManual,
            ProviderModelsSyncRequest.ModelSyncUpdateItem options) {
        if (discovered.capabilities() == null) {
            return false;
        }
        var currentCaps = original.getCapabilities();
        var nextLang = currentCaps != null ? copyLanguage(currentCaps.getLanguage()) : null;
        var nextImg = currentCaps != null ? copyImage(currentCaps.getImageGeneration()) : null;
        var nextLangSource = effectiveLanguageSource(original);
        var nextImgSource = effectiveImageSource(original);
        boolean changed = false;

        if (targetModelType == ModelType.LANGUAGE && discovered.capabilities().getLanguage() != null) {
            if (!languageManual || options.overwriteManualCapabilities()) {
                var desiredLang =
                        normalizeLanguageForComparison(discovered.capabilities().getLanguage(), nextLang);
                var discoveredLangSource = discovered.capabilitySources() != null
                        ? discovered.capabilitySources().getLanguage()
                        : CapabilitySource.UNKNOWN;
                if (!Objects.equals(nextLang, desiredLang) || nextLangSource != discoveredLangSource) {
                    nextLang = desiredLang;
                    nextLangSource = discoveredLangSource != null ? discoveredLangSource : CapabilitySource.UNKNOWN;
                    changed = true;
                }
            }
        }

        if (targetModelType == ModelType.IMAGE_GENERATION
                && discovered.capabilities().getImageGeneration() != null) {
            if (!imageManual || options.overwriteManualCapabilities()) {
                var desiredImg = copyImage(discovered.capabilities().getImageGeneration());
                var discoveredImgSource = discovered.capabilitySources() != null
                        ? discovered.capabilitySources().getImageGeneration()
                        : CapabilitySource.UNKNOWN;
                if (!Objects.equals(nextImg, desiredImg) || nextImgSource != discoveredImgSource) {
                    nextImg = desiredImg;
                    nextImgSource = discoveredImgSource != null ? discoveredImgSource : CapabilitySource.UNKNOWN;
                    changed = true;
                }
            }
        }

        if (changed) {
            var sources = ModelCapabilitySources.builder()
                    .language(nextLangSource)
                    .imageGeneration(nextImgSource)
                    .build();
            target.setCapabilitySources(sources);
            target.setCapabilities(ModelCapabilities.builder()
                    .decision(currentCaps != null ? currentCaps.getDecision() : null)
                    .language(nextLang)
                    .imageGeneration(nextImg)
                    .sources(sources)
                    .build());
        }
        return changed;
    }

    private void applyDiscoveredCapabilitiesForCreate(
            AiModel.AiModelSpec spec, DiscoveredModel discovered, ModelType modelType, @Nullable AdapterType adapter) {
        if (discovered.capabilities() == null && discovered.capabilitySources() == null) {
            return;
        }
        var lang = discovered.capabilities() != null
                ? copyLanguage(discovered.capabilities().getLanguage())
                : null;
        var img = discovered.capabilities() != null
                ? copyImage(discovered.capabilities().getImageGeneration())
                : null;
        var langSource = discovered.capabilitySources() != null
                ? discovered.capabilitySources().getLanguage()
                : CapabilitySource.UNKNOWN;
        var imgSource = discovered.capabilitySources() != null
                ? discovered.capabilitySources().getImageGeneration()
                : CapabilitySource.UNKNOWN;

        if (modelType == ModelType.LANGUAGE) {
            img = null;
            imgSource = CapabilitySource.UNKNOWN;
            boolean visionChanged = discovered.features().contains(ModelFeature.VISION)
                    != spec.getFeatures().contains(ModelFeature.VISION);
            boolean audioChanged = discovered.features().contains(ModelFeature.AUDIO_INPUT)
                    != spec.getFeatures().contains(ModelFeature.AUDIO_INPUT);
            if (visionChanged || audioChanged) {
                if (lang == null) {
                    lang = LanguageCapability.unknown();
                }
                if (visionChanged) {
                    boolean enabled = spec.getFeatures().contains(ModelFeature.VISION);
                    lang.setImageInput(enabled);
                    lang.setInputMediaTypes(updateMediaTypes(
                            lang.getInputMediaTypes(), "image/", enabled, List.of("image/png", "image/jpeg")));
                }
                if (audioChanged) {
                    boolean enabled = spec.getFeatures().contains(ModelFeature.AUDIO_INPUT);
                    lang.setInputMediaTypes(updateMediaTypes(
                            lang.getInputMediaTypes(), "audio/", enabled, List.of("audio/wav", "audio/mpeg")));
                    boolean hasOtherFile = lang.getInputMediaTypes() != null
                            && lang.getInputMediaTypes().stream()
                                    .anyMatch(t -> !t.startsWith("image/") && !t.startsWith("audio/"));
                    lang.setFileInput(enabled || hasOtherFile);
                }
                if ((spec.getFeatures().contains(ModelFeature.VISION)
                                || spec.getFeatures().contains(ModelFeature.AUDIO_INPUT))
                        && (lang.getInputSources() == null
                                || lang.getInputSources().isEmpty())) {
                    lang.setInputSources(List.of(InputSource.DATA));
                }
                langSource = CapabilitySource.MANUAL;
            }
            var sources = ModelCapabilitySources.builder()
                    .language(langSource)
                    .imageGeneration(CapabilitySource.UNKNOWN)
                    .build();
            spec.setCapabilitySources(sources);
            if (lang != null) {
                spec.setCapabilities(ModelCapabilities.builder()
                        .language(lang)
                        .sources(sources)
                        .build());
            }
        } else if (modelType == ModelType.IMAGE_GENERATION) {
            var sources = ModelCapabilitySources.builder()
                    .language(CapabilitySource.UNKNOWN)
                    .imageGeneration(imgSource)
                    .build();
            spec.setCapabilitySources(sources);
            if (img != null) {
                spec.setCapabilities(ModelCapabilities.builder()
                        .imageGeneration(img)
                        .sources(sources)
                        .build());
            }
        }
    }

    private ModelCatalogMatch reconcileCatalogMatchForCreate(
            AiModel.AiModelSpec spec, DiscoveredModel discovered, @Nullable AdapterType adapterType) {
        var match = discovered.catalogMatch();
        var fields = new ArrayList<String>();
        for (var field : match.fields()) {
            if ("adapterType".equals(field) && adapterType != discovered.adapterType()) {
                continue;
            }
            if ("parameters".equals(field) && spec.getCatalogParameters() == null) {
                continue;
            }
            if (field.startsWith("language.") && effectiveLanguageSource(spec) == CapabilitySource.MANUAL) {
                continue;
            }
            fields.add(field);
        }
        return new ModelCatalogMatch(match.providerId(), match.modelId(), match.fetchedAt(), List.copyOf(fields));
    }

    private ModelCatalogMatch filterCatalogMatchForMerge(
            ModelCatalogMatch match, AiModel.AiModelSpec spec, boolean preserveLanguage, boolean preserveImage) {
        var fields = new ArrayList<String>();
        for (var field : match.fields()) {
            if ("parameters".equals(field) && spec.getCatalogParameters() == null) {
                continue;
            }
            if (preserveLanguage && field.startsWith("language.")) {
                continue;
            }
            if (preserveImage && field.startsWith("imageGeneration.")) {
                continue;
            }
            fields.add(field);
        }
        return new ModelCatalogMatch(match.providerId(), match.modelId(), match.fetchedAt(), List.copyOf(fields));
    }

    private boolean catalogMatchEffectivelyEqual(@Nullable ModelCatalogMatch a, @Nullable ModelCatalogMatch b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return Objects.equals(a.providerId(), b.providerId())
                && Objects.equals(a.modelId(), b.modelId())
                && Objects.equals(a.fields(), b.fields());
    }

    @Nullable
    ModelParameterProfile compatibleCatalogParameters(
            @Nullable ModelParameterProfile profile,
            AiProvider provider,
            AiProviderType providerType,
            String modelId,
            ModelType modelType,
            @Nullable AdapterType adapterType) {
        if (profile == null || modelType == null || adapterType == null) {
            return null;
        }
        if (!matchesIdentity(profile, providerType.getProviderType(), modelId, adapterType)) {
            return null;
        }
        return profile;
    }

    private boolean matchesIdentity(
            ModelParameterProfile profile, String providerType, String modelId, @Nullable AdapterType adapterType) {
        return Objects.equals(profile.getModelId(), modelId)
                && Objects.equals(profile.getProviderType(), providerType)
                && profile.getAdapterType() == adapterType;
    }

    private List<ModelFeature> applyConstraintFeatures(
            List<ModelFeature> baseFeatures,
            @Nullable ModelParameterProfile catalogProfile,
            @Nullable ModelParameterConstraints manualConstraints,
            @Nullable run.halo.aifoundation.extension.ModelParameterMappings providerMappings,
            @Nullable run.halo.aifoundation.extension.ModelParameterMappings modelMappings,
            Set<ModelFeature> supportedFeatures) {
        var result = new LinkedHashSet<>(baseFeatures);
        var reasoningOverride = hasReasoningOverride(providerMappings) || hasReasoningOverride(modelMappings);
        var catalogConstraints = catalogProfile != null ? catalogProfile.getConstraints() : null;

        for (var feature : PARAMETER_FEATURES) {
            Boolean effective = featureSupport(feature, manualConstraints);
            if (effective == null && catalogConstraints != null) {
                if (feature != ModelFeature.REASONING || !reasoningOverride) {
                    effective = featureSupport(feature, catalogConstraints);
                }
            }
            if (Boolean.TRUE.equals(effective)) {
                result.add(feature);
            } else if (Boolean.FALSE.equals(effective)) {
                result.remove(feature);
            }
        }
        result.removeIf(f -> !supportedFeatures.contains(f));
        return List.copyOf(result);
    }

    private boolean hasReasoningOverride(@Nullable run.halo.aifoundation.extension.ModelParameterMappings mappings) {
        if (mappings == null
                || mappings.getLanguage() == null
                || mappings.getLanguage().getReasoning() == null) {
            return false;
        }
        var mode = mappings.getLanguage().getReasoning().getMode();
        return mode != null && mode != run.halo.aifoundation.extension.ModelParameterMappings.Mode.INHERIT;
    }

    private void preserveFeature(
            Set<ModelFeature> target,
            List<ModelFeature> localFeatures,
            ModelFeature feature,
            Set<ModelFeature> supported) {
        if (localFeatures.contains(feature) && supported.contains(feature)) {
            target.add(feature);
        } else {
            target.remove(feature);
        }
    }

    private Set<ModelFeature> supportedFeaturesFor(AiProviderType providerType, @Nullable AdapterType adapterType) {
        var list = adapterType != null
                ? providerType.getSupportedFeatures(adapterType)
                : providerType.getSupportedFeatures();
        return list == null ? Set.of() : Set.copyOf(list);
    }

    @Nullable
    private Boolean featureSupport(ModelFeature feature, @Nullable ModelParameterConstraints constraints) {
        if (constraints == null) {
            return null;
        }
        return switch (feature) {
            case TOOL_CALL -> constraints.getToolCalling();
            case STRUCTURED_OUTPUT -> constraints.getStructuredOutput();
            case REASONING ->
                constraints.getReasoning() != null ? constraints.getReasoning().getSupported() : null;
            default -> null;
        };
    }

    private ModelParameterConstraints withFeatureSupport(
            @Nullable ModelParameterConstraints existing, ModelFeature feature, boolean supported) {
        var result = existing != null ? copyConstraints(existing) : new ModelParameterConstraints();
        switch (feature) {
            case TOOL_CALL -> result.setToolCalling(supported);
            case STRUCTURED_OUTPUT -> result.setStructuredOutput(supported);
            case REASONING -> {
                var reasoning = result.getReasoning() != null
                        ? copyReasoning(result.getReasoning())
                        : new ModelParameterConstraints.Reasoning();
                reasoning.setSupported(supported);
                result.setReasoning(reasoning);
            }
            default -> {}
        }
        return result;
    }

    @Nullable
    private ModelParameterConstraints filterFeatureSupport(
            @Nullable ModelParameterConstraints constraints, Set<ModelFeature> supported) {
        if (constraints == null) {
            return null;
        }
        var copy = copyConstraints(constraints);
        if (!supported.contains(ModelFeature.TOOL_CALL)) {
            copy.setToolCalling(null);
        }
        if (!supported.contains(ModelFeature.STRUCTURED_OUTPUT)) {
            copy.setStructuredOutput(null);
        }
        if (!supported.contains(ModelFeature.REASONING) && copy.getReasoning() != null) {
            copy.getReasoning().setSupported(null);
            if (isReasoningEmpty(copy.getReasoning())) {
                copy.setReasoning(null);
            }
        }
        return isConstraintsEmpty(copy) ? null : copy;
    }

    private boolean isReasoningEmpty(ModelParameterConstraints.Reasoning r) {
        return r.getSupported() == null
                && r.getToggle() == null
                && r.getEfforts() == null
                && r.getBudgetMinimum() == null
                && r.getBudgetMaximum() == null;
    }

    private boolean isConstraintsEmpty(ModelParameterConstraints c) {
        return c.getTemperature() == null
                && c.getTopP() == null
                && c.getTopK() == null
                && c.getToolCalling() == null
                && c.getStructuredOutput() == null
                && c.getToolStrict() == null
                && c.getStore() == null
                && c.getStreamUsage() == null
                && c.getPromptCacheKey() == null
                && c.getContextTokens() == null
                && c.getInputTokens() == null
                && c.getOutputTokens() == null
                && c.getToolChoices() == null
                && c.getServiceTiers() == null
                && c.getReasoning() == null;
    }

    @Nullable
    private ModelParameterConstraints copyConstraints(@Nullable ModelParameterConstraints src) {
        if (src == null) {
            return null;
        }
        var copy = new ModelParameterConstraints();
        copy.setTemperature(src.getTemperature());
        copy.setTopP(src.getTopP());
        copy.setTopK(src.getTopK());
        copy.setToolCalling(src.getToolCalling());
        copy.setStructuredOutput(src.getStructuredOutput());
        copy.setToolStrict(src.getToolStrict());
        copy.setStore(src.getStore());
        copy.setStreamUsage(src.getStreamUsage());
        copy.setPromptCacheKey(src.getPromptCacheKey());
        copy.setContextTokens(src.getContextTokens());
        copy.setInputTokens(src.getInputTokens());
        copy.setOutputTokens(src.getOutputTokens());
        copy.setToolChoices(src.getToolChoices() == null ? null : List.copyOf(src.getToolChoices()));
        copy.setServiceTiers(src.getServiceTiers() == null ? null : List.copyOf(src.getServiceTiers()));
        copy.setReasoning(src.getReasoning() == null ? null : copyReasoning(src.getReasoning()));
        return copy;
    }

    private ModelParameterConstraints.Reasoning copyReasoning(ModelParameterConstraints.Reasoning src) {
        var copy = new ModelParameterConstraints.Reasoning();
        copy.setSupported(src.getSupported());
        copy.setToggle(src.getToggle());
        copy.setEfforts(src.getEfforts() == null ? null : List.copyOf(src.getEfforts()));
        copy.setBudgetMinimum(src.getBudgetMinimum());
        copy.setBudgetMaximum(src.getBudgetMaximum());
        return copy;
    }

    private AiModel.AiModelSpec copySpec(AiModel.AiModelSpec src) {
        var copy = new AiModel.AiModelSpec();
        copy.setProviderName(src.getProviderName());
        copy.setModelId(src.getModelId());
        copy.setDisplayName(src.getDisplayName());
        copy.setEnabled(src.isEnabled());
        copy.setModelType(src.getModelType());
        copy.setFeatures(src.getFeatures() == null ? List.of() : List.copyOf(src.getFeatures()));
        copy.setAdapterType(src.getAdapterType());
        copy.setDiscoverySource(src.getDiscoverySource());
        copy.setDiscoveryConfidence(src.getDiscoveryConfidence());
        copy.setCapabilities(src.getCapabilities());
        copy.setCapabilitySources(src.getCapabilitySources());
        copy.setCatalogMatch(src.getCatalogMatch());
        copy.setParameterMappings(src.getParameterMappings());
        copy.setCatalogParameters(src.getCatalogParameters());
        copy.setParameterConstraints(src.getParameterConstraints());
        copy.setNativeOptions(src.getNativeOptions() == null ? Map.of() : Map.copyOf(src.getNativeOptions()));
        return copy;
    }

    @Nullable
    private LanguageCapability copyLanguage(@Nullable LanguageCapability src) {
        if (src == null) {
            return null;
        }
        return LanguageCapability.builder()
                .imageInput(src.getImageInput())
                .fileInput(src.getFileInput())
                .reasoningHistory(src.getReasoningHistory())
                .inputMediaTypes(src.getInputMediaTypes() == null ? null : List.copyOf(src.getInputMediaTypes()))
                .inputSources(src.getInputSources() == null ? null : List.copyOf(src.getInputSources()))
                .build();
    }

    @Nullable
    private ImageGenerationCapability copyImage(@Nullable ImageGenerationCapability src) {
        if (src == null) {
            return null;
        }
        return ImageGenerationCapability.builder()
                .textToImage(src.getTextToImage())
                .imageToImage(src.getImageToImage())
                .maskInput(src.getMaskInput())
                .maxImagesPerCall(src.getMaxImagesPerCall())
                .sizes(src.getSizes() == null ? null : List.copyOf(src.getSizes()))
                .aspectRatios(src.getAspectRatios() == null ? null : List.copyOf(src.getAspectRatios()))
                .outputMediaTypes(src.getOutputMediaTypes() == null ? null : List.copyOf(src.getOutputMediaTypes()))
                .build();
    }

    private List<String> updateMediaTypes(
            @Nullable List<String> current, String prefix, boolean enabled, List<String> defaults) {
        var remaining = new ArrayList<String>();
        if (current != null) {
            for (var type : current) {
                if (!type.startsWith(prefix)) {
                    remaining.add(type);
                }
            }
        }
        if (enabled) {
            remaining.addAll(defaults);
        }
        return List.copyOf(remaining);
    }
}
