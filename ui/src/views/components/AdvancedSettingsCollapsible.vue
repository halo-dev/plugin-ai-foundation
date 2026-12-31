<script setup lang="ts">
import { VAccordion, VAccordionItem } from '@halo-dev/components'

withDefaults(
  defineProps<{
    title?: string
    sourceLabel?: string
  }>(),
  { title: '高级设置' },
)
</script>

<template>
  <div>
    <VAccordion type="single" collapsible variant="bordered" chevron-position="left">
      <VAccordionItem value="content" header-as="div">
        <template #trigger>
          <span class=":uno: flex gap-3 w-full items-center justify-between">
            <span class=":uno: font-medium">{{ title }}</span>
            <span v-if="sourceLabel" class=":uno: text-xs text-foreground-muted font-normal">
              来源：{{ sourceLabel }}
            </span>
          </span>
        </template>
        <div class=":uno: pt-3 space-y-4">
          <slot />
        </div>
      </VAccordionItem>
    </VAccordion>
  </div>
</template>
