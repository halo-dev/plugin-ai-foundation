<script lang="ts" setup>
import { aiConsoleApiClient } from '@/api'
import type {
  AiModel,
  AiModelSpecAdapterTypeEnum,
  AiProvider,
  MissingLocalModelItem,
} from '@/api/generated'
import { useDiscoveredModelProfiles } from '@/composables/use-discovered-model-profiles'
import {
  useDiscoverModelsFetch,
  useModelCatalogStatusFetch,
  type DiscoveredModel,
} from '@/composables/use-models-fetch'
import { useProviderModelSync } from '@/composables/use-provider-model-sync'
import { useProviderTypesFetch } from '@/composables/use-provider-types-fetch'
import { discoverySourceLabel, modelTypeLabel } from '@/types'
import {
  capabilityDomainSource,
  capabilitySourceLabel,
  capabilitySummaryLabels,
} from '@/utils/capabilities'
import { setFocus } from '@/utils/focus'
import { groupDiscoveredModels, modelTypeOptionsForProviderType } from '@/utils/model'
import {
  classifyDiscoveryModel,
  formatDefaultSlotLabel,
  formatRecommendedActionLabel,
  hasBreakingChange,
  matchesDiscoveredModelKeyword,
  matchesMissingModelKeyword,
  type DiscoverySyncTab,
  type MissingModelAction,
} from '@/utils/model-sync'
import {
  IconInformation,
  Toast,
  VButton,
  VEmpty,
  VEntity,
  VEntityContainer,
  VEntityField,
  VLoading,
  VModal,
  VSegmentedControl,
  VSpace,
  VTag,
} from '@halo-dev/components'
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import ModelCatalogProvenance from './ModelCatalogProvenance.vue'
import ModelCatalogStatus from './ModelCatalogStatus.vue'
import ModelSyncDiffPanel from './ModelSyncDiffPanel.vue'

const props = defineProps<{
  provider: AiProvider
}>()

const emit = defineEmits<{
  (event: 'close'): void
}>()

const modal = ref<InstanceType<typeof VModal> | null>(null)
const providerName = computed(() => props.provider.metadata.name || '')

const {
  data: discoveryData,
  isLoading,
  refetch: refetchModels,
} = useDiscoverModelsFetch(providerName)
const isRefreshingCatalog = shallowRef(false)
const { data: catalogStatus, refetch: refetchCatalogStatus } = useModelCatalogStatusFetch()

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
const expandedDiffIds = ref(new Set<string>())

const allModels = computed(() => discoveryData.value?.models || [])
const missingModels = computed<MissingLocalModelItem[]>(
  () => discoveryData.value?.missingModels || [],
)

const newModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'new'),
)
const changedModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'changed'),
)
const disabledModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'disabled'),
)
const upToDateModels = computed(() =>
  allModels.value.filter((model) => classifyDiscoveryModel(model) === 'upToDate'),
)

const {
  profileFor,
  featureOptionsFor,
  adapterOptionsFor,
  setModelType,
  setAdapterType,
  isFeatureEnabled,
  toggleFeature,
  manualFeatureConstraints,
} = useDiscoveredModelProfiles({ selectedProviderType, allModels })

const {
  activeTab,
  tabs,
  isSelected,
  setSelected,
  toggleSelected,
  setModelsSelected,
  isAlsoSync,
  setAlsoSync,
  updateOptionsFor,
  setUpdateOptions,
  missingActionFor,
  setMissingAction,
  disableNonManualUnreferencedMissing,
  ignoreAllMissing,
  plannedCreateCount,
  plannedUpdateCount,
  plannedEnableCount,
  plannedDisableItems,
  plannedDeleteItems,
  totalPlannedActions,
  selectedCreatesNeedAdapter,
  isSyncing,
  submitSync,
} = useProviderModelSync({
  providerName,
  newModels,
  changedModels,
  disabledModels,
  upToDateModels,
  missingModels,
  keyword,
  profileFor,
  manualConstraintsFor: manualFeatureConstraints,
  isLoading,
  refetchModels,
  onSyncCompleted: () => modal.value?.close(),
})

const filteredDiscovered = computed(() =>
  allModels.value.filter((model) => matchesDiscoveredModelKeyword(model, keyword.value)),
)

const currentKind = computed(() => (activeTab.value === 'missing' ? 'upToDate' : activeTab.value))

const currentTabModels = computed(() =>
  activeTab.value === 'missing'
    ? []
    : filteredDiscovered.value.filter(
        (model) => classifyDiscoveryModel(model) === currentKind.value,
      ),
)

const filteredMissingModels = computed(() =>
  missingModels.value.filter((item) => matchesMissingModelKeyword(item, keyword.value)),
)

const sortedMissingModels = computed(() =>
  [...filteredMissingModels.value].sort((a, b) => Number(a.likelyManual) - Number(b.likelyManual)),
)

const adjustedMissingCount = computed(
  () => missingModels.value.filter((item) => missingActionFor(item.name) !== 'ignore').length,
)

const currentTabFilteredCount = computed(() =>
  activeTab.value === 'missing'
    ? filteredMissingModels.value.length
    : currentTabModels.value.length,
)

const currentSelectedCount = computed(
  () => currentTabModels.value.filter((model) => isSelected(model)).length,
)
const allCurrentSelected = computed(
  () =>
    currentTabModels.value.length > 0 &&
    currentSelectedCount.value === currentTabModels.value.length,
)
const currentNewGroups = computed(() => groupDiscoveredModels(currentTabModels.value))
const modelTypeOptions = computed(() => modelTypeOptionsForProviderType(selectedProviderType.value))

const tabSegmentOptions = computed(() =>
  tabs.value.map((tab) => ({ value: tab.key, label: tab.label, badge: tab.count })),
)

const otherMatchingTabs = computed(() =>
  keyword.value.trim() && currentTabFilteredCount.value === 0
    ? tabs.value.filter((tab) => tab.key !== activeTab.value && tab.count > 0)
    : [],
)

const TAB_HINTS: Record<Exclude<DiscoverySyncTab, 'missing'>, string> = {
  new: '默认勾选可直接导入的模型',
  changed: '手动修改的字段默认保留',
  disabled: '勾选后重新启用，可同时同步差异',
  upToDate: '与远端及目录一致，无需操作',
}

const missingSegmentOptions: { value: MissingModelAction; label: string }[] = [
  { value: 'ignore', label: '忽略' },
  { value: 'disable', label: '禁用' },
  { value: 'delete', label: '删除' },
]

const hasAnyData = computed(() => allModels.value.length > 0 || missingModels.value.length > 0)

function onTabChange(value: string | number) {
  activeTab.value = String(value) as DiscoverySyncTab
}

function onModelTypeChange(model: DiscoveredModel, event: Event) {
  setModelType(model, (event.target as HTMLSelectElement).value as AiModel['spec']['modelType'])
}

function onAdapterTypeChange(model: DiscoveredModel, event: Event) {
  setAdapterType(model, (event.target as HTMLSelectElement).value as AiModelSpecAdapterTypeEnum)
}

function newModelDescription(model: DiscoveredModel) {
  const source = discoverySourceLabel(model.source)
  const idPart = model.displayName && model.displayName !== model.modelId ? model.modelId : ''
  return [idPart, source].filter(Boolean).join(' · ')
}

function localModelDescription(model: DiscoveredModel) {
  return `${model.modelId} · 内部 ID: ${model.localModel?.name || ''}`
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

function toggleDiff(modelId: string) {
  const next = new Set(expandedDiffIds.value)
  if (next.has(modelId)) next.delete(modelId)
  else next.add(modelId)
  expandedDiffIds.value = next
}

async function refreshCatalog() {
  if (isRefreshingCatalog.value || isSyncing.value) return
  isRefreshingCatalog.value = true
  try {
    const { data } = await aiConsoleApiClient.provider.refreshModelCatalog()
    await refetchCatalogStatus()
    if (data.error) {
      Toast.warning(data.error)
    } else {
      Toast.success('能力目录已刷新')
    }
    await refetchModels()
  } catch {
    Toast.warning('能力目录刷新失败，仍可使用当前模型列表')
  } finally {
    isRefreshingCatalog.value = false
  }
}

watch([() => catalogStatus.value?.fetchedAt, isLoading], ([fetchedAt, loading]) => {
  if (
    fetchedAt &&
    fetchedAt !== discoveryData.value?.catalog?.fetchedAt &&
    !loading &&
    !isRefreshingCatalog.value &&
    !isSyncing.value
  ) {
    void refetchModels()
  }
})

onMounted(() => {
  setFocus('model-discovery-search-input')
})
</script>

<template>
  <VModal
    :title="
      selectedProviderType?.displayName
        ? `从供应商同步模型 · ${selectedProviderType.displayName}`
        : '从供应商同步模型'
    "
    ref="modal"
    :width="1040"
    mount-to-body
    :centered="false"
    :body-class="['!p-0']"
    @close="emit('close')"
  >
    <div
      class=":uno: bg-white flex flex-col max-h-[calc(100vh-10rem)] min-h-0"
      data-discovery-modal
    >
      <!-- Compact toolbar: tabs + search + catalog status on one row -->
      <div
        class=":uno: px-4 py-2 border-b border-gray-100 flex flex-none flex-wrap gap-2 items-center justify-between"
      >
        <div class=":uno: sync-tab-scroll :uno: max-w-full w-full overflow-x-auto sm:w-auto">
          <VSegmentedControl
            :model-value="activeTab"
            :options="tabSegmentOptions"
            size="sm"
            aria-label="同步状态分组"
            @update:model-value="onTabChange"
          />
        </div>
        <div
          class=":uno: flex gap-2 w-full items-center justify-between sm:flex-none sm:w-auto sm:justify-end"
        >
          <div class=":uno: flex-1 sm:flex-none sm:w-56">
            <SearchInput
              id="model-discovery-search-input"
              sync
              v-model="keyword"
              placeholder="搜索模型名称或 ID"
            />
          </div>
          <ModelCatalogStatus
            compact
            :status="catalogStatus"
            :refreshing="isRefreshingCatalog"
            :disabled="isSyncing"
            @refresh="refreshCatalog"
          />
        </div>
      </div>

      <!-- Slim contextual selection bar -->
      <div
        v-if="!isLoading && !isLoadingProviderTypes && selectedProviderType && hasAnyData"
        class=":uno: text-xs text-gray-600 px-4 border-b border-gray-100 bg-gray-50 flex flex-none flex-nowrap gap-2 h-10 items-center justify-between overflow-hidden"
      >
        <template v-if="activeTab !== 'missing'">
          <div class=":uno: flex flex-none gap-2 items-center">
            <input
              v-if="activeTab !== 'upToDate'"
              type="checkbox"
              aria-label="全选当前分组"
              :checked="allCurrentSelected"
              :indeterminate.prop="
                currentSelectedCount > 0 && currentSelectedCount < currentTabModels.length
              "
              :disabled="currentTabModels.length === 0"
              @change="
                setModelsSelected(currentTabModels, ($event.target as HTMLInputElement).checked)
              "
            />
            <span v-if="activeTab !== 'upToDate'" class=":uno: tabular-nums">
              已选 {{ currentSelectedCount }} / {{ currentTabModels.length }}
            </span>
            <span v-else>共 {{ currentTabModels.length }} 项</span>
            <VButton
              v-if="activeTab !== 'upToDate'"
              size="sm"
              variant="ghost"
              class=":uno: text-xs !px-1 !py-0 !h-auto"
              :class="currentSelectedCount === 0 ? ':uno: invisible' : ''"
              :disabled="currentSelectedCount === 0"
              :tabindex="currentSelectedCount === 0 ? -1 : undefined"
              @click="setModelsSelected(currentTabModels, false)"
            >
              清空
            </VButton>
          </div>
          <span class=":uno: text-gray-500 hidden truncate sm:inline">{{
            TAB_HINTS[currentKind]
          }}</span>
        </template>

        <template v-else>
          <span>
            默认全部忽略 · {{ missingModels.length }} 个未返回
            <template v-if="adjustedMissingCount > 0">
              · 已调整 {{ adjustedMissingCount }} 项</template
            >
          </span>
          <div class=":uno: flex gap-2 items-center">
            <VButton
              size="sm"
              variant="ghost"
              v-tooltip="'仅禁用非手动添加且未被默认模型引用的模型'"
              :disabled="filteredMissingModels.length === 0"
              @click="disableNonManualUnreferencedMissing(filteredMissingModels)"
            >
              禁用未引用项
            </VButton>
            <VButton
              size="sm"
              variant="ghost"
              :disabled="filteredMissingModels.length === 0"
              @click="ignoreAllMissing(filteredMissingModels)"
            >
              全部忽略
            </VButton>
          </div>
        </template>
      </div>

      <div class=":uno: bg-white flex-1 min-h-0 overflow-y-auto">
        <VLoading v-if="isLoading || isLoadingProviderTypes" />
        <div
          v-else-if="isProviderTypesError || !selectedProviderType"
          class=":uno: text-sm text-gray-500 px-4 py-12 flex flex-col gap-3 items-center"
        >
          <span>无法加载供应商接口信息</span>
          <VButton size="sm" @click="refetchProviderTypes()">重试</VButton>
        </div>
        <VEmpty v-else-if="!hasAnyData" title="无数据" message="无法获取到模型列表" />
        <VEmpty
          v-else-if="currentTabFilteredCount === 0"
          :title="keyword.trim() ? '当前分组无匹配' : '当前分组暂无模型'"
          :message="
            keyword.trim()
              ? otherMatchingTabs.length
                ? '以下分组有匹配模型'
                : '未找到匹配的模型'
              : '可以切换到其他分组查看'
          "
        >
          <template v-if="otherMatchingTabs.length" #actions>
            <div class=":uno: flex flex-wrap gap-2 justify-center">
              <VButton
                v-for="tab in otherMatchingTabs"
                :key="tab.key"
                size="sm"
                @click="activeTab = tab.key"
              >
                {{ tab.label }}（{{ tab.count }}）
              </VButton>
            </div>
          </template>
        </VEmpty>

        <!-- NEW TAB -->
        <div v-else-if="activeTab === 'new'">
          <section v-for="group in currentNewGroups" :key="group.key">
            <div
              class=":uno: text-xs text-gray-600 font-medium px-4 py-1.5 border-b border-gray-100 bg-gray-50/95 flex items-center top-0 justify-between sticky z-1"
            >
              <span>{{ group.label }}</span>
              <span>{{ group.models.length }} 个</span>
            </div>
            <VEntityContainer>
              <VEntity
                v-for="model in group.models"
                :key="model.modelId"
                :is-selected="isSelected(model)"
                class=":uno: discovery-row cursor-pointer"
                @click="toggleSelected(model)"
              >
                <template #checkbox>
                  <input
                    type="checkbox"
                    :aria-label="`选择 ${model.displayName || model.modelId}`"
                    :checked="isSelected(model)"
                    @click.stop
                    @change="setSelected(model, ($event.target as HTMLInputElement).checked)"
                  />
                </template>
                <template #start>
                  <div class=":uno: min-w-0">
                    <VEntityField
                      :title="model.displayName || model.modelId"
                      :description="newModelDescription(model)"
                      :max-width="460"
                    />
                    <div
                      v-if="
                        capabilitySummaryLabels(model.capabilities).length || model.catalogMatch
                      "
                      class=":uno: text-xs text-gray-500 mt-1 flex flex-wrap gap-x-2 items-center"
                    >
                      <span
                        v-if="capabilitySummaryLabels(model.capabilities).length"
                        :title="capabilitySourceLabels(model).join('；')"
                      >
                        {{ capabilitySummaryLabels(model.capabilities).join(' · ') }}
                      </span>
                      <ModelCatalogProvenance
                        v-if="model.catalogMatch"
                        :match="model.catalogMatch"
                      />
                    </div>
                  </div>
                </template>
                <template #end>
                  <div
                    class=":uno: flex flex-wrap gap-2 max-w-full items-center justify-end"
                    @click.stop
                  >
                    <select
                      :value="profileFor(model).modelType"
                      aria-label="模型类型"
                      class=":uno: sync-select select-default min-w-24"
                      @change="onModelTypeChange(model, $event)"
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
                      class=":uno: sync-select select-default max-w-44 min-w-32"
                      @change="onAdapterTypeChange(model, $event)"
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
                    <div class=":uno: flex flex-wrap gap-1.5 items-center justify-end">
                      <VTag
                        v-for="item in featureOptionsFor(model)"
                        :key="item.value"
                        checkable
                        :color="isFeatureEnabled(model, item.value) ? 'primary' : 'neutral'"
                        variant="outline"
                        :checked="isFeatureEnabled(model, item.value)"
                        @update:checked="toggleFeature(model, item.value)"
                        @click.stop
                      >
                        {{ item.label }}
                      </VTag>
                    </div>
                  </div>
                </template>
              </VEntity>
            </VEntityContainer>
          </section>
        </div>

        <!-- CHANGED & DISABLED TABS -->
        <div v-else-if="activeTab === 'changed' || activeTab === 'disabled'">
          <VEntityContainer>
            <VEntity
              v-for="model in currentTabModels"
              :key="model.modelId"
              :is-selected="isSelected(model)"
              class=":uno: discovery-row cursor-pointer"
              @click="toggleSelected(model)"
            >
              <template #checkbox>
                <input
                  type="checkbox"
                  :checked="isSelected(model)"
                  :aria-label="`选择 ${model.localModel?.displayName || model.displayName || model.modelId}`"
                  @click.stop
                  @change="setSelected(model, ($event.target as HTMLInputElement).checked)"
                />
              </template>
              <template #start>
                <div class=":uno: min-w-0">
                  <VEntityField
                    :title="model.localModel?.displayName || model.displayName || model.modelId"
                    :description="localModelDescription(model)"
                    :max-width="540"
                  />
                  <label
                    v-if="
                      activeTab === 'disabled' &&
                      isSelected(model) &&
                      (model.changes?.length || 0) > 0
                    "
                    class=":uno: text-xs text-gray-600 mt-1.5 inline-flex gap-1.5 cursor-pointer items-center"
                    @click.stop
                  >
                    <input
                      type="checkbox"
                      :checked="isAlsoSync(model.modelId)"
                      @change="
                        setAlsoSync(model.modelId, ($event.target as HTMLInputElement).checked)
                      "
                    />
                    <span>启用时一并同步 {{ model.changes?.length }} 项差异</span>
                  </label>
                </div>
              </template>
              <template #end>
                <div class=":uno: flex flex-wrap gap-2 items-center justify-end" @click.stop>
                  <span
                    v-if="formatRecommendedActionLabel(model.recommendedAction)"
                    class=":uno: text-xs text-gray-500"
                  >
                    {{ formatRecommendedActionLabel(model.recommendedAction) }}
                  </span>
                  <VTag
                    v-if="(model.changes?.length || 0) > 0"
                    size="sm"
                    variant="soft"
                    color="warning"
                  >
                    {{ model.changes?.length }} 项差异
                  </VTag>
                  <VTag
                    v-if="hasBreakingChange(model.changes)"
                    size="sm"
                    variant="soft"
                    color="danger"
                  >
                    含结构变更
                  </VTag>
                  <VButton
                    v-if="(model.changes?.length || 0) > 0"
                    size="sm"
                    variant="ghost"
                    :aria-expanded="expandedDiffIds.has(model.modelId)"
                    @click="toggleDiff(model.modelId)"
                  >
                    {{ expandedDiffIds.has(model.modelId) ? '收起差异' : '查看差异' }}
                  </VButton>
                </div>
              </template>
              <template v-if="expandedDiffIds.has(model.modelId) && model.changes?.length" #footer>
                <div class=":uno: p-3 border-b border-gray-100 bg-gray-50">
                  <ModelSyncDiffPanel
                    :changes="model.changes"
                    :options="updateOptionsFor(model.modelId)"
                    :provider-type="selectedProviderType"
                    @update:options="setUpdateOptions(model.modelId, $event)"
                  />
                </div>
              </template>
            </VEntity>
          </VEntityContainer>
        </div>

        <!-- UP-TO-DATE TAB -->
        <div v-else-if="activeTab === 'upToDate'">
          <VEntityContainer>
            <VEntity
              v-for="model in currentTabModels"
              :key="model.modelId"
              class=":uno: discovery-row"
            >
              <template #start>
                <VEntityField
                  :title="model.localModel?.displayName || model.displayName || model.modelId"
                  :description="localModelDescription(model)"
                  :max-width="540"
                />
              </template>
              <template #end>
                <div class=":uno: flex gap-2 items-center">
                  <VTag size="sm">{{ modelTypeLabel(model.modelType) }}</VTag>
                  <span class=":uno: text-xs text-gray-500">无变化</span>
                </div>
              </template>
            </VEntity>
          </VEntityContainer>
        </div>

        <!-- MISSING TAB -->
        <div v-else-if="activeTab === 'missing'">
          <div
            class=":uno: text-xs text-gray-600 px-4 py-2 border-b border-gray-100 bg-gray-50 flex gap-2 items-center"
          >
            <IconInformation class=":uno: text-gray-500 flex-none size-3.5" />
            <span>
              远端本次未返回以下模型（可能为手动接入或接口未完整返回），系统不会自动删除。
            </span>
          </div>
          <VEntityContainer>
            <VEntity
              v-for="item in sortedMissingModels"
              :key="item.name"
              class=":uno: discovery-row"
            >
              <template #start>
                <VEntityField :title="item.displayName || item.modelId" :max-width="520">
                  <template #description>
                    <div
                      class=":uno: text-xs text-gray-500 flex flex-wrap gap-x-2 gap-y-1 items-center"
                    >
                      <span>{{ item.modelId }}</span>
                      <span v-if="item.enabled === false">· 已禁用</span>
                      <span
                        v-if="item.referencedDefaultSlots?.length"
                        class=":uno: text-orange-600"
                      >
                        正被
                        {{
                          (item.referencedDefaultSlots || []).map(formatDefaultSlotLabel).join('、')
                        }}
                        引用
                      </span>
                    </div>
                  </template>
                  <template #extra>
                    <VTag size="sm">{{ modelTypeLabel(item.modelType) }}</VTag>
                    <VTag v-if="item.likelyManual" size="sm" variant="soft">手动添加</VTag>
                  </template>
                </VEntityField>
              </template>
              <template #end>
                <VSegmentedControl
                  :model-value="missingActionFor(item.name)"
                  :options="missingSegmentOptions"
                  size="sm"
                  :aria-label="`${item.displayName || item.modelId} 处理方式`"
                  @update:model-value="setMissingAction(item.name, $event as MissingModelAction)"
                />
              </template>
            </VEntity>
          </VEntityContainer>
        </div>
      </div>
    </div>

    <template #footer>
      <div class=":uno: flex flex-col gap-3 w-full sm:flex-row sm:items-center sm:justify-between">
        <div class=":uno: text-xs text-gray-500 flex flex-wrap gap-1.5 items-center">
          <template v-if="totalPlannedActions > 0">
            <span>待执行</span>
            <button
              v-if="plannedCreateCount > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'new'"
            >
              <VTag size="sm" color="primary" variant="soft">新增 {{ plannedCreateCount }}</VTag>
            </button>
            <button
              v-if="plannedUpdateCount > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'changed'"
            >
              <VTag size="sm" color="warning" variant="soft">更新 {{ plannedUpdateCount }}</VTag>
            </button>
            <button
              v-if="plannedEnableCount > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'disabled'"
            >
              <VTag size="sm" color="primary" variant="soft">启用 {{ plannedEnableCount }}</VTag>
            </button>
            <button
              v-if="plannedDisableItems.length > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'missing'"
            >
              <VTag size="sm" color="warning" variant="soft">
                禁用 {{ plannedDisableItems.length }}
              </VTag>
            </button>
            <button
              v-if="plannedDeleteItems.length > 0"
              type="button"
              class=":uno: cursor-pointer"
              @click="activeTab = 'missing'"
            >
              <VTag size="sm" color="danger" variant="soft"
                >删除 {{ plannedDeleteItems.length }}</VTag
              >
            </button>
          </template>
          <span v-else>暂未选择同步操作</span>
          <span v-if="selectedCreatesNeedAdapter" class=":uno: text-orange-600">
            · 请为新增模型选择调用接口
          </span>
        </div>
        <VSpace>
          <VButton @click="modal?.close()">取消</VButton>
          <VButton
            color="neutral"
            variant="solid"
            :loading="isSyncing"
            :disabled="
              totalPlannedActions === 0 ||
              selectedCreatesNeedAdapter ||
              isSyncing ||
              isRefreshingCatalog
            "
            @click="submitSync"
          >
            {{ totalPlannedActions > 0 ? `执行同步 (${totalPlannedActions})` : '执行同步' }}
          </VButton>
        </VSpace>
      </div>
    </template>
  </VModal>
</template>

<style>
.sync-tab-scroll {
  scrollbar-width: none;
}

.sync-tab-scroll::-webkit-scrollbar {
  display: none;
}

.sync-select:focus {
  border-color: var(--ui-color-ring) !important;
  box-shadow: 0 0 0 2px color-mix(in oklab, var(--ui-color-ring) 30%, transparent) !important;
  outline: none;
}

@media (max-width: 640px) {
  [data-discovery-modal] .discovery-row {
    display: block;
  }

  [data-discovery-modal] .discovery-row .entity-start-wrapper,
  [data-discovery-modal] .discovery-row .entity-end-wrapper {
    display: block;
    width: 100%;
  }

  [data-discovery-modal] .discovery-row .entity-end-wrapper {
    padding-top: 0;
  }

  [data-discovery-modal] .discovery-row .entity-end {
    justify-content: flex-start;
  }

  [data-discovery-modal] .discovery-row .segmented-control {
    width: 100%;
  }

  [data-discovery-modal] .discovery-row .segmented-control .segmented-control-item {
    flex: 1;
  }
}
</style>
