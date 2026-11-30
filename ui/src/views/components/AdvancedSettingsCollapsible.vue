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
  <VAccordion
    class=":uno: mt-4"
    type="single"
    collapsible
    variant="bordered"
    chevron-position="left"
  >
    <VAccordionItem value="content" header-as="div">
      <template #trigger>
        <span class=":uno: w-full flex items-center justify-between gap-3">
          <span>{{ title }}</span>
          <span v-if="sourceLabel" class=":uno: text-xs text-gray-500 font-normal">
            来源：{{ sourceLabel }}
          </span>
        </span>
      </template>
      <div class=":uno: pt-3 space-y-4">
        <slot />
      </div>
    </VAccordionItem>
  </VAccordion>
</template>
