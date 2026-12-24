<script setup lang="ts">
import type { UsageExecutionRecord } from '@/api/generated'
import {
  formatDateTime,
  formatDuration,
  formatTokens,
  usageQualityLabel,
  usageStatusLabel,
  usageStatusTagProps,
  usageUnitKindLabel,
} from '@/utils/usage'
import { VButton, VLoading, VTag } from '@halo-dev/components'
import { utils } from '@halo-dev/ui-shared'

function attemptLabel(index?: number) {
  if (index == null) return '尝试次数未知'
  if (index === 0) return '首次请求'
  return `第 ${index} 次重试`
}
function executionDuration(startedAt?: string, completedAt?: string) {
  if (!startedAt) return '未知'
  if (!completedAt) return '未知'
  return formatDuration(utils.date.dayjs(completedAt).diff(startedAt))
}

defineProps<{
  executions?: UsageExecutionRecord[]
  loading?: boolean
  error?: boolean
}>()

const emit = defineEmits<{ (event: 'retry'): void }>()
</script>

<template>
  <section aria-label="执行记录">
    <div class=":uno: usage-executions-heading">
      <h4>执行过程</h4>
      <span>每次请求的实际消耗</span>
    </div>
    <VLoading v-if="loading" />
    <div v-else-if="error" class=":uno: usage-executions-message">
      执行详情加载失败 <VButton size="sm" @click="emit('retry')">重试</VButton>
    </div>
    <p v-else-if="!executions?.length" class=":uno: usage-executions-message">
      暂无执行记录。明细仅保留 30 天，较早或缓存命中的调用可能没有数据。
    </p>
    <div v-else class=":uno: usage-execution-list">
      <article
        v-for="execution in executions"
        :key="execution.id"
        class=":uno: usage-execution"
      >
        <div class=":uno: usage-execution-title">
          <strong
            >{{ usageUnitKindLabel(execution.unitKind)
            }}<template v-if="execution.unitIndex !== undefined">
              #{{ execution.unitIndex + 1 }}</template
            ></strong
          >
          <span class=":uno: usage-attempt">{{ attemptLabel(execution.attemptIndex) }}</span>
          <VTag size="sm" v-bind="usageStatusTagProps(execution.status)">{{
            usageStatusLabel(execution.status)
          }}</VTag>
        </div>
        <dl class=":uno: usage-execution-metrics">
          <div>
            <dt>输入 Token</dt>
            <dd>{{ formatTokens(execution.usage?.inputTokens) }}</dd>
          </div>
          <div>
            <dt>输出 Token</dt>
            <dd>{{ formatTokens(execution.usage?.outputTokens) }}</dd>
          </div>
          <div>
            <dt>合计 Token</dt>
            <dd>{{ formatTokens(execution.usage?.accountedTotalTokens) }}</dd>
          </div>
          <div>
            <dt>耗时</dt>
            <dd>
              {{ executionDuration(execution.startedAt, execution.completedAt) }}
            </dd>
          </div>
        </dl>
        <div class=":uno: usage-execution-footnote">
          <span>{{ usageQualityLabel(execution.usage?.quality) }}</span>
          <time :datetime="execution.startedAt">{{ formatDateTime(execution.startedAt) }}</time>
        </div>
        <p v-if="execution.error?.type" class=":uno: usage-execution-error">
          错误：{{ execution.error.type }}
        </p>
      </article>
    </div>
  </section>
</template>
<style scoped>
@layer halo-plugins.ai-foundation {
.usage-executions-heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 16px;
  margin-bottom: 12px;
}
.usage-executions-heading h4 {
  font-size: 13px;
  font-weight: 600;
  color: var(--ui-color-foreground);
}
.usage-executions-heading > span {
  font-size: 12px;
  color: var(--ui-color-foreground-subtle);
}
.usage-executions-message {
  font-size: 12px;
  line-height: 20px;
  color: var(--ui-color-foreground-muted);
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 0;
}
.usage-execution-list {
  display: grid;
  gap: 12px;
}
.usage-execution {
  padding: 14px 16px;
  border: 1px solid var(--ui-color-border);
  border-radius: 4px;
  background: var(--ui-color-surface);
}
.usage-execution-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
  font-size: 12px;
}
.usage-execution-title strong {
  color: var(--ui-color-foreground-secondary);
  font-size: 13px;
  font-weight: 600;
}
.usage-attempt {
  color: var(--ui-color-foreground-muted);
  margin-right: auto;
}
.usage-execution-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin: 14px 0;
}
.usage-execution-metrics dt {
  font-size: 11px;
  color: var(--ui-color-foreground-muted);
}
.usage-execution-metrics dd {
  margin-top: 4px;
  color: var(--ui-color-foreground);
  font-size: 16px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.usage-execution-footnote {
  display: flex;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 12px;
  font-size: 11px;
  color: var(--ui-color-foreground-subtle);
}
.usage-execution-error {
  color: var(--ui-color-danger-strong);
  font-size: 12px;
  line-height: 20px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--ui-color-danger-soft);
  overflow-wrap: anywhere;
}
@media (max-width: 639px) {
  .usage-execution-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
}
</style>
