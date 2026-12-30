<script setup lang="ts">
import type { Column, Header } from '@tanstack/vue-table'

// Column header for a DataTable, with click-to-sort (shift+click for multi-sort) and drag-to-resize.
type SortableResizableHeader = Pick<Header<unknown, unknown>, 'getResizeHandler'> & {
  column: Pick<Column<unknown, unknown>, 'getIsSorted' | 'getCanSort' | 'getToggleSortingHandler' | 'getCanResize' | 'getIsResizing' | 'resetSize'>
}

const props = defineProps<{
  header: SortableResizableHeader
  label: string
}>()

const sorted = computed(() => props.header.column.getIsSorted())
const sortIcon = computed(() => {
  if (sorted.value === 'asc') return 'lucide:arrow-up-narrow-wide'
  if (sorted.value === 'desc') return 'lucide:arrow-down-wide-narrow'
  return 'lucide:arrow-up-down'
})

function onResizeStart(e: MouseEvent | TouchEvent) {
  props.header.getResizeHandler()(e)
}
</script>

<template>
  <div class="flex items-center">
    <button
      v-if="header.column.getCanSort()"
      type="button"
      :aria-label="`Sort by ${label}`"
      class="-mx-1.5 inline-flex h-8 items-center gap-2 px-1.5 hover:bg-accent"
      @click="header.column.getToggleSortingHandler()?.($event)"
    >
      {{ label }}
      <Icon
        :name="sortIcon"
        class="size-4"
        :class="!sorted && 'text-muted-foreground'"
      />
    </button>
    <span v-else>{{ label }}</span>

    <div
      v-if="header.column.getCanResize()"
      role="separator"
      aria-orientation="vertical"
      :aria-label="`Resize ${label} column`"
      class="absolute inset-y-0 -end-1 z-[2] w-2 cursor-col-resize touch-none select-none after:absolute after:inset-y-2.5 after:start-1/2 after:w-px after:bg-border hover:after:w-0.5 hover:after:bg-ink"
      :class="{ 'after:w-0.5 after:bg-ink': header.column.getIsResizing() }"
      @mousedown="onResizeStart"
      @touchstart="onResizeStart"
      @dblclick="header.column.resetSize()"
    />
  </div>
</template>
