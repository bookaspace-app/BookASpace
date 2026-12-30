<script setup lang="ts" generic="T">
import { FlexRender, type Column, type Row, type Table } from '@tanstack/vue-table'
import { useVirtualizer } from '@tanstack/vue-virtual'

// Draws a table that a page has made with TanStack Table (`useVueTable`): only the rows that are on show are drawn, as there can be
// thousands. A row can be pressed, or gone to with Tab and opened with Enter. A column is drawn by the slot `cell-<its id>` if there is one.
const props = defineProps<{
  table: Table<T>
  loading?: boolean
  /** What to say when there are no rows */
  empty: string
  /** About how tall a row is, until it has been drawn and measured */
  rowHeight: number
}>()

/** On a phone a row is a block with its cells under each other, in the order and look that a column's `meta.phone` says */
const onPhone = (column: Column<T>) => (column.columnDef.meta as { phone?: string } | undefined)?.phone

const emit = defineEmits<{ select: [row: Row<T>] }>()
defineSlots<Record<`cell-${string}`, (props: { row: Row<T> }) => unknown>>()

const scroller = useTemplateRef<HTMLElement>('scroller')
const rows = computed(() => props.table.getRowModel().rows)
const columnCount = computed(() => props.table.getVisibleLeafColumns().length)

const virtualizer = useVirtualizer(computed(() => ({
  count: rows.value.length,
  getScrollElement: () => scroller.value,
  estimateSize: () => props.rowHeight,
  getItemKey: (index: number) => rows.value[index]?.id ?? index,
  overscan: 12,
})))
const drawn = computed(() => virtualizer.value.getVirtualItems().flatMap((item) => {
  const row = rows.value[item.index]
  return row ? [{ row, item }] : []
}))
// The rows that aren't drawn are the room above and below those that are
const above = computed(() => drawn.value[0]?.item.start ?? 0)
const below = computed(() => virtualizer.value.getTotalSize() - (drawn.value.at(-1)?.item.end ?? 0))

// Where columns can be resized (`enableColumnResizing`), they are as wide as what is in them, but one that has been resized is as wide as it
// was made: the others make up for it, and what no longer fits in it is cut off. Otherwise a column's `size` is about how wide it is.
const isResized = (column: Column<T>) => !!props.table.options.enableColumnResizing && column.id in props.table.getState().columnSizing

function headerStyle(column: Column<T>) {
  return props.table.options.enableColumnResizing ? cellStyle(column) : { width: `${column.getSize()}px` }
}

function cellStyle(column: Column<T>) {
  const width = `${column.getSize()}px`
  return isResized(column) ? { width, minWidth: width, maxWidth: width } : undefined
}

function measure(element: unknown) {
  if (element instanceof HTMLElement) {
    virtualizer.value.measureElement(element)
  }
}
</script>

<template>
  <div
    ref="scroller"
    class="min-h-0 flex-1 overflow-auto border-2 border-ink bg-card"
    :class="!loading && !rows.length && 'hatched'"
    :aria-busy="loading"
  >
    <table class="w-full border-separate border-spacing-0 text-sm max-sm:block">
      <thead class="sticky top-0 z-10 bg-muted max-sm:hidden">
        <tr
          v-for="group in table.getHeaderGroups()"
          :key="group.id"
        >
          <th
            v-for="header in group.headers"
            :key="header.id"
            :aria-sort="header.column.getIsSorted() === 'asc' ? 'ascending' : header.column.getIsSorted() === 'desc' ? 'descending' : undefined"
            :style="headerStyle(header.column)"
            class="relative h-11 border-b-2 border-ink px-3 text-left font-semibold whitespace-nowrap"
          >
            <FlexRender
              v-if="!header.isPlaceholder"
              :render="header.column.columnDef.header"
              :props="header.getContext()"
            />
          </th>
        </tr>
      </thead>

      <tbody class="max-sm:block">
        <template v-if="loading && !rows.length">
          <tr
            v-for="n in 6"
            :key="n"
          >
            <td
              v-for="column in columnCount"
              :key="column"
              class="border-b border-border px-3 py-4"
            >
              <Skeleton class="h-4 w-3/4" />
            </td>
          </tr>
        </template>

        <tr v-else-if="!rows.length">
          <td
            :colspan="columnCount"
            class="px-3 py-16 text-center max-sm:block"
          >
            <span class="border-2 border-ink bg-card px-3 py-1.5 font-semibold">{{ empty }}</span>
          </td>
        </tr>

        <template v-else>
          <tr
            v-if="above"
            aria-hidden="true"
            class="max-sm:block"
          >
            <td
              class="max-sm:block"
              :colspan="columnCount"
              :style="{ height: `${above}px` }"
            />
          </tr>
          <tr
            v-for="{ row, item } in drawn"
            :key="row.id"
            :ref="measure"
            :data-index="item.index"
            tabindex="0"
            class="cursor-pointer -outline-offset-2 hover:bg-accent/60 max-sm:flex max-sm:flex-col max-sm:border-b max-sm:border-border max-sm:px-4 max-sm:py-3"
            @click="emit('select', row)"
            @keydown.enter.self="emit('select', row)"
          >
            <td
              v-for="cell in row.getVisibleCells()"
              :key="cell.id"
              :style="cellStyle(cell.column)"
              class="border-b border-border px-3 py-2.5 align-middle max-sm:w-auto! max-sm:max-w-none! max-sm:min-w-0! max-sm:border-0 max-sm:p-0"
              :class="[isResized(cell.column) && 'truncate', onPhone(cell.column)]"
            >
              <slot
                :name="`cell-${cell.column.id}`"
                :row="row"
              >
                <FlexRender
                  :render="cell.column.columnDef.cell"
                  :props="cell.getContext()"
                />
              </slot>
            </td>
          </tr>
          <tr
            v-if="below > 0"
            aria-hidden="true"
            class="max-sm:block"
          >
            <td
              class="max-sm:block"
              :colspan="columnCount"
              :style="{ height: `${below}px` }"
            />
          </tr>
        </template>
      </tbody>
    </table>
  </div>
</template>
