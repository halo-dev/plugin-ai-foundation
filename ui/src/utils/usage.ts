import type { AiModel, AiProvider, CallerPluginInfo } from '@/api/generated'
import { utils } from '@halo-dev/ui-shared'
import { fromDate, toCalendarDate } from '@internationalized/date'

const UNKNOWN_TEXT = '未知'
export type UsageTrendResolution = 'HOUR' | 'DAY'
export const USAGE_FAILED_STATUS_VALUE = 'FAILED,TIMED_OUT,CANCELLED,ABANDONED'

export function normalizeUsageTrendResolution(value: unknown): UsageTrendResolution {
  return value === 'HOUR' ? 'HOUR' : 'DAY'
}

export const USAGE_STATUS_OPTIONS = [
  { label: '成功', value: 'SUCCEEDED' },
  { label: '失败', value: USAGE_FAILED_STATUS_VALUE },
  { label: '超时', value: 'TIMED_OUT' },
  { label: '已取消', value: 'CANCELLED' },
  { label: '已废弃', value: 'ABANDONED' },
  { label: '进行中', value: 'IN_PROGRESS' },
] as const

export const USAGE_QUALITY_OPTIONS = [
  { label: '供应商分项报告', value: 'REPORTED_COMPONENTS' },
  { label: '供应商报告总量', value: 'REPORTED_TOTAL' },
  { label: '部分用量', value: 'PARTIAL' },
  { label: '用量缺失', value: 'MISSING' },
] as const

// 用量统计的 modelType 过滤值与后端 ModelType.name() 存储值一致，
// 与 AiModel.spec.modelType 的 kebab 形式不同。
export const USAGE_MODEL_TYPE_OPTIONS = [
  { label: '决策模型', value: 'DECISION' },
  { label: '语言模型', value: 'LANGUAGE' },
  { label: 'Embedding', value: 'EMBEDDING' },
  { label: 'Rerank', value: 'RERANK' },
  { label: '图像生成', value: 'IMAGE_GENERATION' },
] as const

export const USAGE_OPERATION_OPTIONS = [
  { label: '决策判断', value: 'decision.decide' },
  { label: '文本生成', value: 'language.generateText' },
  { label: '流式文本生成', value: 'language.streamText' },
  { label: '文本嵌入', value: 'embedding.embed' },
  { label: '查询嵌入', value: 'embedding.embedQuery' },
  { label: '重排序', value: 'rerank.rerank' },
  { label: '图像生成', value: 'image.generateImage' },
] as const

const STATUS_LABELS: Record<string, string> = {
  SUCCEEDED: '成功',
  FAILED: '失败',
  TIMED_OUT: '超时',
  CANCELLED: '已取消',
  ABANDONED: '已废弃',
  IN_PROGRESS: '进行中',
}
const QUALITY_LABELS = toLabelMap(USAGE_QUALITY_OPTIONS)
const OPERATION_LABELS = toLabelMap(USAGE_OPERATION_OPTIONS)

const UNIT_KIND_LABELS: Record<string, string> = {
  DECISION: '决策判断',
  GENERATION_STEP: '生成步骤',
  EMBEDDING_BATCH: '嵌入批次',
  RERANK: '重排序',
  IMAGE_BATCH: '图像批次',
}

export type UsageStatusColor = 'success' | 'danger' | 'warning' | 'neutral'
type UsageStatusTagProps = {
  color: 'primary' | 'danger' | 'neutral'
  variant?: 'solid'
}

const STATUS_TAG_PROPS: Record<string, UsageStatusTagProps> = {
  SUCCEEDED: { color: 'primary' },
  FAILED: { color: 'danger' },
  TIMED_OUT: { color: 'neutral', variant: 'solid' },
  CANCELLED: { color: 'neutral' },
  ABANDONED: { color: 'neutral' },
  IN_PROGRESS: { color: 'neutral', variant: 'solid' },
}

const INTEGER_FORMATTER = new Intl.NumberFormat('en-US', {
  maximumFractionDigits: 0,
})
const DECIMAL_FORMATTER = new Intl.NumberFormat('en-US', {
  maximumFractionDigits: 1,
})
const PERCENT_FORMATTER = new Intl.NumberFormat('en-US', {
  style: 'percent',
  maximumFractionDigits: 1,
})

function toLabelMap(options: readonly { label: string; value: string }[]) {
  return Object.fromEntries(options.map((item) => [item.value, item.label]))
}

function labelOf(labels: Record<string, string>, value?: string | null) {
  if (!value) {
    return UNKNOWN_TEXT
  }
  return labels[value] || value
}

export function usageStatusLabel(value?: string | null) {
  return labelOf(STATUS_LABELS, value)
}

export function usageQualityLabel(value?: string | null) {
  return labelOf(QUALITY_LABELS, value)
}

export function usageOperationLabel(value?: string | null) {
  return labelOf(OPERATION_LABELS, value)
}

export function usageUnitKindLabel(value?: string | null) {
  return labelOf(UNIT_KIND_LABELS, value)
}

export function usageStatusColor(value?: string): UsageStatusColor {
  switch (value) {
    case 'SUCCEEDED':
      return 'success'
    case 'FAILED':
      return 'danger'
    case 'TIMED_OUT':
    case 'ABANDONED':
      return 'warning'
    default:
      return 'neutral'
  }
}

export function usageStatusTagProps(value?: string | null): UsageStatusTagProps {
  return STATUS_TAG_PROPS[value || ''] || { color: 'neutral' }
}

/** 计数值展示：null/undefined 一律显示「未知」，绝不显示 0。 */
export function formatTokens(value?: number | null) {
  if (value == null) {
    return UNKNOWN_TEXT
  }
  return INTEGER_FORMATTER.format(value)
}

/** 覆盖率截断：部分覆盖（0~1）绝不能四舍五入成误导性的 100%。 */
export function cappedUsageCoverage(value?: number | null) {
  if (value == null) return undefined
  if (value >= 1) return 1
  if (value >= 0.9995) return 0.999
  return value
}

/** 用量覆盖率（0~1）展示为百分比，缺失时显示「未知」。 */
export function formatCoverage(value?: number | null) {
  const capped = cappedUsageCoverage(value)
  if (capped == null) {
    return UNKNOWN_TEXT
  }
  return PERCENT_FORMATTER.format(capped)
}

export function formatDuration(millis?: number | null) {
  if (millis == null) {
    return UNKNOWN_TEXT
  }
  if (millis < 1000) {
    return `${INTEGER_FORMATTER.format(millis)} ms`
  }
  const seconds = millis / 1000
  const formatter = seconds >= 100 ? INTEGER_FORMATTER : DECIMAL_FORMATTER
  return `${formatter.format(seconds)} s`
}

/** ISO instant 转本地时间字符串，缺失时显示「未知」。 */
export function formatDateTime(iso?: string | null) {
  if (!iso) {
    return UNKNOWN_TEXT
  }
  if (!utils.date.dayjs(iso).isValid()) {
    return UNKNOWN_TEXT
  }
  return utils.date.format(iso, 'YYYY-MM-DD HH:mm:ss')
}

/** Bucket instants use the query time zone; the offset distinguishes repeated DST hours. */
export function formatBucketStart(
  iso: string | undefined,
  resolution?: UsageTrendResolution | null,
  timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone,
) {
  if (!iso || !Number.isFinite(Date.parse(iso))) return UNKNOWN_TEXT
  const date = fromDate(new Date(iso), timeZone)
  const day = toCalendarDate(date).toString()
  if (resolution === 'DAY') return day
  const pad = (value: number) => String(value).padStart(2, '0')
  const offsetMinutes = Math.abs(date.offset / 60000)
  const offset = `${date.offset < 0 ? '-' : '+'}${pad(Math.floor(offsetMinutes / 60))}:${pad(offsetMinutes % 60)}`
  return `${day} ${pad(date.hour)}:${pad(date.minute)}:${pad(date.second)} GMT${offset}`
}

export type UsageMetric = 'tokens' | 'calls'

/** 维度拆分（模型/供应商/调用插件）排行与趋势的指标取值。 */
export function usageMetricValue(
  item: { accountedTotalTokens?: number | null; callCount?: number | null },
  metric: UsageMetric,
) {
  return metric === 'tokens' ? (item.accountedTotalTokens ?? undefined) : (item.callCount ?? 0)
}

export function formatUsageMetric(value: number | undefined | null, metric: UsageMetric) {
  return metric === 'tokens' ? formatTokens(value) : (value ?? 0).toLocaleString()
}

export type UsageDimension = 'model' | 'provider' | 'callerPlugin'

/** 维度值（metadata.name / pluginName）到展示名的映射。 */
export function usageDisplayNames(
  dimension: UsageDimension,
  lists: { models?: AiModel[]; providers?: AiProvider[]; callers?: CallerPluginInfo[] },
): Map<string, string | undefined> {
  const names = new Map<string, string | undefined>()
  const entries: [string | undefined, string | undefined][] =
    dimension === 'model'
      ? lists.models?.map((model) => [model.metadata.name, model.spec.displayName]) || []
      : dimension === 'provider'
        ? lists.providers?.map((provider) => [provider.metadata.name, provider.spec.displayName]) ||
          []
        : lists.callers?.map((caller) => [caller.pluginName, caller.displayName]) || []
  for (const [key, name] of entries) {
    if (key) names.set(key, name)
  }
  return names
}

/** 维度值展示名；空值显示「未知」，未知名称回退为原始标识。 */
export function usageDimensionLabel(names: Map<string, string | undefined>, key?: string | null) {
  if (!key) return UNKNOWN_TEXT
  return names.get(key) || key
}
