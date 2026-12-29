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
import run.halo.aifoundation.extension.ModelParameterMappings;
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

    record FeatureMergeContext(
            AiModel.AiModelSpec localSpec,
            DiscoveredModel discovered,
            AiProvider provider,
            AiProviderType providerType,
            ModelType targetModelType,
            @Nullable AdapterType targetAdapterType,
            @Nullable ModelParameterProfile effectiveCatalogProfile,
            boolean overwriteManualCapabilities) {}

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

        var discoveredEffectiveAdapter = discovered != null ? resolveEffectiveAdapter(discovered, providerType) : null;
        var adapterType = item.adapterType();
        if (adapterType == null && discovered != null && discovered.modelType() == modelType) {
            adapterType = discoveredEffectiveAdapter;
        }
        if (adapterType == null) {
            adapterType = providerType.recommendAdapterType(modelType).orElse(null);
        }
        spec.setAdapterType(adapterType);

        boolean structureMatchesDiscovered =
                discovered != null && isStructureCompatible(modelType, adapterType, discovered, providerType);

        var supportedFeatures = supportedFeaturesFor(providerType, adapterType);
        var requestedFeatures = item.features() != null
                ? new ArrayList<>(item.features())
                : (structureMatchesDiscovered ? new ArrayList<>(discovered.features()) : new ArrayList<ModelFeature>());

        var manualConstraints = copyConstraints(item.parameterConstraints());
        if (modelType == ModelType.LANGUAGE && structureMatchesDiscovered) {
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

        var discoveredProfile = structureMatchesDiscovered ? discovered.catalogParameters() : null;
        if (discoveredProfile != null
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
            if (structureMatchesDiscovered) {
                applyDiscoveredCapabilitiesForCreate(spec, discovered, modelType);
                if (discovered.catalogMatch() != null) {
                    spec.setCatalogMatch(reconcileCatalogMatchForCreate(spec, discovered, adapterType));
                }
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
        boolean businessChanged = false;

        var originalModelType = originalSpec.getModelType();
        var originalAdapterType = originalSpec.getAdapterType();
        var discoveredAdapter = resolveEffectiveAdapter(discovered, providerType);
        var targetModelType = originalModelType;
        var targetAdapterType = originalAdapterType;

        if (options.syncStructure()) {
            if (discovered.modelType() != null && targetModelType != discovered.modelType()) {
                mergedSpec.setModelType(discovered.modelType());
                targetModelType = discovered.modelType();
                businessChanged = true;
            }
            if (discoveredAdapter != null && targetAdapterType != discoveredAdapter) {
                mergedSpec.setAdapterType(discoveredAdapter);
                targetAdapterType = discoveredAdapter;
                businessChanged = true;
            }
        }

        boolean structureChanged = targetModelType != originalModelType || targetAdapterType != originalAdapterType;
        boolean structureCompatible =
                isStructureCompatible(targetModelType, targetAdapterType, discovered, providerType);

        if (options.syncDisplayName()
                && discovered.displayName() != null
                && !discovered.displayName().isBlank()
                && !Objects.equals(originalSpec.getDisplayName(), discovered.displayName())) {
            mergedSpec.setDisplayName(discovered.displayName());
            businessChanged = true;
        }

        var languageManual = isLanguageDomainManual(originalSpec);
        var imageManual = isImageDomainManual(originalSpec);

        // Only merge structure-dependent fields when target structure aligns with discovered structure.
        if (structureCompatible) {
            if (mergeCapabilities(
                    originalSpec, mergedSpec, discovered, targetModelType, languageManual, imageManual, options)) {
                businessChanged = true;
            }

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
                    businessChanged = true;
                }
            } else if (structureChanged
                    && originalSpec.getCatalogParameters() != null
                    && !matchesIdentity(
                            originalSpec.getCatalogParameters(),
                            providerType.getProviderType(),
                            mergedSpec.getModelId(),
                            targetAdapterType)) {
                mergedSpec.setCatalogParameters(null);
                businessChanged = true;
            }

            var featureCtx = new FeatureMergeContext(
                    originalSpec,
                    discovered,
                    provider,
                    providerType,
                    targetModelType,
                    targetAdapterType,
                    desiredCatalogParameters != null ? desiredCatalogParameters : mergedSpec.getCatalogParameters(),
                    options.overwriteManualCapabilities());
            var desiredFeatures = computeMergedFeatures(featureCtx);
            if (!sameFeatureSet(originalSpec.getFeatures(), desiredFeatures)) {
                mergedSpec.setFeatures(desiredFeatures);
                businessChanged = true;
            }
        }

        // Clear stale capabilities/catalog metadata when structure switched away from previous modelType/adapterType.
        if (structureChanged) {
            clearIncompatibleCapabilitiesOnStructureChange(mergedSpec, targetModelType);
            if (originalSpec.getCatalogParameters() != null
                    && !matchesIdentity(
                            mergedSpec.getCatalogParameters(),
                            providerType.getProviderType(),
                            mergedSpec.getModelId(),
                            targetAdapterType)) {
                mergedSpec.setCatalogParameters(null);
            }
        }

        // Update provenance fields only alongside actual business changes so planner and merger stay aligned.
        if (businessChanged) {
            var existingSource = originalSpec.getDiscoverySource();
            if (existingSource != DiscoverySource.MANUAL || options.overwriteManualCapabilities()) {
                if (discovered.source() != null) {
                    mergedSpec.setDiscoverySource(discovered.source());
                }
                if (discovered.confidence() != null) {
                    mergedSpec.setDiscoveryConfidence(discovered.confidence());
                }
            }

            if (structureCompatible && discovered.catalogMatch() != null) {
                mergedSpec.setCatalogMatch(filterCatalogMatchForMerge(
                        discovered.catalogMatch(),
                        mergedSpec,
                        languageManual && !options.overwriteManualCapabilities(),
                        imageManual && !options.overwriteManualCapabilities()));
            } else if (structureChanged && originalSpec.getCatalogMatch() != null) {
                mergedSpec.setCatalogMatch(null);
            }
        }

        var merged = new AiModel();
        merged.setMetadata(existing.getMetadata());
        merged.setSpec(mergedSpec);
        return new MergeResult(merged, businessChanged);
    }

    boolean isStructureCompatible(
            @Nullable ModelType targetModelType,
            @Nullable AdapterType targetAdapterType,
            DiscoveredModel discovered,
            AiProviderType providerType) {
        if (discovered.modelType() != null && targetModelType != discovered.modelType()) {
            return false;
        }
        var discoveredAdapter = resolveEffectiveAdapter(discovered, providerType);
        return discoveredAdapter == null || targetAdapterType == null || targetAdapterType == discoveredAdapter;
    }

    boolean isStreamingProtected(
            AiModel.AiModelSpec localSpec,
            DiscoveredModel discovered,
            AiProviderType providerType,
            @Nullable AdapterType targetAdapterType) {
        if (localSpec.getModelType() != ModelType.LANGUAGE) {
            return false;
        }
        var localFeatures = localSpec.getFeatures() != null ? localSpec.getFeatures() : List.<ModelFeature>of();
        if (localFeatures.contains(ModelFeature.STREAMING)) {
            return false;
        }
        var supported = supportedFeaturesFor(providerType, targetAdapterType);
        return discovered.features().contains(ModelFeature.STREAMING) && supported.contains(ModelFeature.STREAMING);
    }

    List<ModelFeature> computeMergedFeatures(FeatureMergeContext ctx) {
        var supported = supportedFeaturesFor(ctx.providerType(), ctx.targetAdapterType());
        if (ctx.targetModelType() != ModelType.LANGUAGE) {
            var result = new LinkedHashSet<ModelFeature>();
            for (var f : ctx.discovered().features()) {
                if (supported.contains(f)) {
                    result.add(f);
                }
            }
            return List.copyOf(result);
        }

        var localFeatures =
                ctx.localSpec().getFeatures() != null ? ctx.localSpec().getFeatures() : List.<ModelFeature>of();
        var merged = new LinkedHashSet<ModelFeature>();
        for (var f : ctx.discovered().features()) {
            if (supported.contains(f)) {
                merged.add(f);
            }
        }

        if (!ctx.overwriteManualCapabilities()) {
            // Preserve administrator's disabled streaming choice unless explicitly opted in.
            if (!localFeatures.contains(ModelFeature.STREAMING)) {
                merged.remove(ModelFeature.STREAMING);
            }
            if (isLanguageDomainManual(ctx.localSpec())) {
                preserveFeature(merged, localFeatures, ModelFeature.VISION, supported);
                preserveFeature(merged, localFeatures, ModelFeature.AUDIO_INPUT, supported);
            }
        }

        return applyConstraintFeatures(
                List.copyOf(merged),
                ctx.effectiveCatalogProfile(),
                ctx.localSpec().getParameterConstraints(),
                ctx.provider().getSpec() != null ? ctx.provider().getSpec().getParameterMappings() : null,
                ctx.localSpec().getParameterMappings(),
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

    private void clearIncompatibleCapabilitiesOnStructureChange(AiModel.AiModelSpec spec, ModelType targetModelType) {
        if (spec.getCapabilities() == null && spec.getCapabilitySources() == null) {
            return;
        }
        var currentCaps = spec.getCapabilities();
        var lang = targetModelType == ModelType.LANGUAGE && currentCaps != null ? currentCaps.getLanguage() : null;
        var img = targetModelType == ModelType.IMAGE_GENERATION && currentCaps != null
                ? currentCaps.getImageGeneration()
                : null;
        var langSource =
                targetModelType == ModelType.LANGUAGE ? effectiveLanguageSource(spec) : CapabilitySource.UNKNOWN;
        var imgSource =
                targetModelType == ModelType.IMAGE_GENERATION ? effectiveImageSource(spec) : CapabilitySource.UNKNOWN;
        var sources = ModelCapabilitySources.builder()
                .language(langSource)
                .imageGeneration(imgSource)
                .build();
        spec.setCapabilitySources(sources);
        if (lang == null && img == null) {
            spec.setCapabilities(null);
        } else {
            spec.setCapabilities(ModelCapabilities.builder()
                    .decision(currentCaps != null ? currentCaps.getDecision() : null)
                    .language(lang)
                    .imageGeneration(img)
                    .sources(sources)
                    .build());
        }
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
                boolean contentChanged = !Objects.equals(nextLang, desiredLang);
                boolean releasingManual = languageManual && options.overwriteManualCapabilities();
                if (contentChanged || releasingManual) {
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
                boolean contentChanged = !Objects.equals(nextImg, desiredImg);
                boolean releasingManual = imageManual && options.overwriteManualCapabilities();
                if (contentChanged || releasingManual) {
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
            AiModel.AiModelSpec spec, DiscoveredModel discovered, ModelType modelType) {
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
            @Nullable ModelParameterProfile profile,
            String providerType,
            String modelId,
            @Nullable AdapterType adapterType) {
        if (profile == null) {
            return false;
        }
        return Objects.equals(profile.getModelId(), modelId)
                && Objects.equals(profile.getProviderType(), providerType)
                && profile.getAdapterType() == adapterType;
    }

    private List<ModelFeature> applyConstraintFeatures(
            List<ModelFeature> baseFeatures,
            @Nullable ModelParameterProfile catalogProfile,
            @Nullable ModelParameterConstraints manualConstraints,
            @Nullable ModelParameterMappings providerMappings,
            @Nullable ModelParameterMappings modelMappings,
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

    private boolean hasReasoningOverride(@Nullable ModelParameterMappings mappings) {
        if (mappings == null
                || mappings.getLanguage() == null
                || mappings.getLanguage().getReasoning() == null) {
            return false;
        }
        var mode = mappings.getLanguage().getReasoning().getMode();
        return mode != null && mode != ModelParameterMappings.Mode.INHERIT;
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
