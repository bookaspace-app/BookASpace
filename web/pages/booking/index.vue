<script setup lang="ts">
import { h } from 'vue'
import { getLocalTimeZone, today, type DateValue } from '@internationalized/date'
import { getCoreRowModel, getFilteredRowModel, getSortedRowModel, useVueTable, type ColumnDef, type ColumnFiltersState, type ColumnSizingState, type FilterFn, type Row, type SortingState, type Updater } from '@tanstack/vue-table'
import { useGetBooking, useGetFacility, type BookingWithUser } from '~/api'
import DataTableHeader from '~/components/data-table-header.vue'

definePageMeta({
  layout: 'app',
})

type Booking = BookingWithUser

const router = useRouter()
const { df, tf } = useFormatter()

const { data: facilities } = useGetFacility()
const { data: bookings, isPending, error } = useGetBooking()
const now = useNow({ interval: 60_000 })

// Keyboard shortcuts: alt+n for a new booking, / to focus the keyword search
const activeElement = useActiveElement()
const notUsingInput = computed(() => {
  const el = activeElement.value
  return !(el?.tagName === 'INPUT' || el?.tagName === 'TEXTAREA' || el?.isContentEditable)
})

const keys = useMagicKeys({
  passive: false,
  onEventFired(e) {
    if (e.key === '/' && e.type === 'keydown' && notUsingInput.value) {
      e.preventDefault()
    }
  },
})

const keywordSearch = useTemplateRef('keywordSearch')

whenever(() => !!keys['Alt_KeyN']?.value, async () => {
  await router.push('/booking/new')
})

whenever(() => !!keys['slash']?.value && notUsingInput.value, () => {
  keywordSearch.value?.$el.focus()
})

// Filters
const globalFilter = ref('')
const columnFilters = ref<ColumnFiltersState>([])

const facilityOptions = computed(() => facilities.value?.map(f => f.name).filter((n): n is string => !!n) ?? [])

const facilityFilter = computed<string[]>({
  get: () => (columnFilters.value.find(f => f.id === 'facilityName')?.value as string[] | undefined) ?? [],
  set: value => setColumnFilter('facilityName', value.length ? value : undefined),
})

const startDateFilter = computed<DateValue | undefined>({
  get: () => columnFilters.value.find(f => f.id === 'startDateTime')?.value as DateValue | undefined,
  set: value => setColumnFilter('startDateTime', value),
})

const hasFilters = computed(() => !!globalFilter.value || columnFilters.value.length > 0)

function setColumnFilter(id: string, value: unknown) {
  const others = columnFilters.value.filter(f => f.id !== id)
  columnFilters.value = value === undefined ? others : [...others, { id, value }]
}

function clearFilters() {
  globalFilter.value = ''
  columnFilters.value = []
}

const globalFilterFields = ['id', 'title', 'facilityName', 'contactName', 'contactPhone'] as const

const globalFilterFn: FilterFn<Booking> = (row, _columnId, value: string) => {
  const query = value.toLowerCase()
  return globalFilterFields.some(field => String(row.original[field] ?? '').toLowerCase().includes(query))
}

const facilityFilterFn: FilterFn<Booking> = (row, columnId, value: string[]) => {
  return !value?.length || value.includes(row.getValue<string>(columnId))
}

const startDateFilterFn: FilterFn<Booking> = (row, columnId, value: DateValue) => {
  const date = row.getValue<Date | undefined>(columnId)
  if (!value || !date) return !value
  return date.getFullYear() === value.year && date.getMonth() + 1 === value.month && date.getDate() === value.day
}

// Columns
function durationInHours(booking: Booking) {
  if (!booking.startDateTime || !booking.endDateTime) return undefined
  return (booking.endDateTime.getTime() - booking.startDateTime.getTime()) / (1000 * 60 * 60)
}

function describeDuration(booking: Booking) {
  const hours = durationInHours(booking)
  return hours === undefined ? '' : `${hours} ${hours === 1 ? 'hour' : 'hours'}`
}

/** A column is resized from as wide as it is drawn, which isn't what the table thinks it is until then. */
function startResizing(id: string, event: Event) {
  const target = event.target as Element
  const width = target.closest('[role="separator"]') && target.closest('th')?.offsetWidth
  if (width) {
    columnSizing.value = { ...columnSizing.value, [id]: width }
  }
}

const column = (id: string, label: string, rest: Partial<ColumnDef<Booking>>): ColumnDef<Booking> => ({
  id,
  minSize: 96,
  header: ({ header }) => h(DataTableHeader, {
    header: header as never,
    label,
    onMousedownCapture: (event: Event) => startResizing(id, event),
    onTouchstartCapture: (event: Event) => startResizing(id, event),
  }),
  ...rest,
  meta: { label, ...rest.meta },
} as ColumnDef<Booking>)

const sorting = ref<SortingState>([])
const columnSizing = ref<ColumnSizingState>({})

function setTo<T>(state: Ref<T>) {
  return (change: Updater<T>) => {
    state.value = typeof change === 'function' ? (change as (old: T) => T)(state.value) : change
  }
}

const table = useVueTable({
  get data() { return bookings.value ?? [] },
  columns: [
    column('startDateTime', 'Start', { accessorFn: b => b.startDateTime, sortingFn: 'datetime', filterFn: startDateFilterFn, meta: { phone: 'max-sm:order-3 max-sm:flex max-sm:gap-2' } }),
    column('facilityName', 'Facility', { accessorFn: b => b.facilityName, filterFn: facilityFilterFn, meta: { phone: 'max-sm:order-2' } }),
    column('title', 'Title', { accessorFn: b => b.title, meta: { phone: 'max-sm:order-1 max-sm:text-base max-sm:font-semibold' } }),
    column('contact', 'Contact', { accessorFn: b => `${b.contactName} (${b.contactPhone})`, enableSorting: false, meta: { phone: 'max-sm:order-4 max-sm:flex max-sm:gap-2' } }),
    column('duration', 'Duration', { accessorFn: durationInHours, enableSorting: false, meta: { phone: 'max-sm:hidden' } }),
    column('id', 'ID', { accessorFn: b => b.id, enableSorting: false, meta: { phone: 'max-sm:hidden' } }),
  ],
  state: {
    get sorting() { return sorting.value },
    get globalFilter() { return globalFilter.value },
    get columnFilters() { return columnFilters.value },
    get columnSizing() { return columnSizing.value },
  },
  onSortingChange: setTo(sorting),
  onColumnSizingChange: setTo(columnSizing),
  enableColumnResizing: true,
  columnResizeMode: 'onChange',
  globalFilterFn,
  getRowId: b => b.id ?? '',
  getCoreRowModel: getCoreRowModel(),
  getFilteredRowModel: getFilteredRowModel(),
  getSortedRowModel: getSortedRowModel(),
})

function status(booking: Booking) {
  if (!booking.startDateTime || !booking.endDateTime || booking.startDateTime > now.value) {
    return undefined
  }

  return booking.endDateTime <= now.value ? 'Over' : 'Underway'
}

function open(row: Row<Booking>) {
  if (row.original.id) {
    router.push(`/booking/${row.original.id}`)
  }
}
</script>

<template>
  <AppPage
    title="Bookings"
    :count="bookings && table.getRowModel().rows.length"
  >
    <template #actions>
      <Button as-child>
        <NuxtLink to="/booking/new">
          <Icon name="lucide:plus" />
          New
          <KbdGroup class="max-sm:hidden">
            <Kbd>Alt</Kbd>
            <Kbd>N</Kbd>
          </KbdGroup>
        </NuxtLink>
      </Button>
    </template>

    <div class="flex flex-wrap items-center gap-3">
      <div class="relative w-full sm:w-72">
        <Icon
          name="lucide:search"
          class="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2"
        />
        <Input
          ref="keywordSearch"
          v-model="globalFilter"
          placeholder="Keyword search"
          aria-label="Keyword search"
          class="pl-9 sm:pr-10"
        />
        <Kbd class="absolute top-1/2 right-3 -translate-y-1/2 max-sm:hidden">
          /
        </Kbd>
      </div>

      <AppPicker
        v-model="facilityFilter"
        :items="facilityOptions"
        multiple
        icon="lucide:building-2"
        placeholder="Any facility"
        aria-label="Filter by facility"
        class="flex-1 sm:w-56 sm:flex-none"
      />

      <Popover v-slot="{ close }">
        <PopoverTrigger as-child>
          <Button
            variant="secondary"
            class="font-normal"
            aria-label="Filter by start date"
          >
            <Icon name="lucide:calendar" />
            {{ startDateFilter ? df.format(startDateFilter.toDate(getLocalTimeZone())) : 'Any date' }}
          </Button>
        </PopoverTrigger>
        <PopoverContent
          align="start"
          class="w-auto p-0"
        >
          <Calendar
            v-model="startDateFilter"
            initial-focus
            @update:model-value="close"
          />
          <div class="flex justify-between gap-2 border-t border-border p-2">
            <Button
              variant="ghost"
              size="sm"
              @click="startDateFilter = today(getLocalTimeZone()); close()"
            >
              Today
            </Button>
            <Button
              variant="ghost"
              size="sm"
              :disabled="!startDateFilter"
              @click="startDateFilter = undefined; close()"
            >
              Clear
            </Button>
          </div>
        </PopoverContent>
      </Popover>

      <Button
        variant="ghost"
        aria-label="Clear filters"
        :disabled="!hasFilters"
        @click="clearFilters"
      >
        <Icon name="lucide:funnel-x" />
        <span class="max-sm:hidden">Clear</span>
      </Button>
    </div>

    <Alert
      v-if="error"
      variant="destructive"
    >
      <Icon name="lucide:circle-alert" />
      <AlertTitle>Couldn't load the bookings</AlertTitle>
      <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try again.' }}</AlertDescription>
    </Alert>

    <DataTable
      :table="table"
      :loading="isPending"
      :empty="bookings?.length ? 'No bookings match.' : 'No bookings.'"
      :row-height="61"
      class="min-h-72"
      @select="open"
    >
      <template #cell-startDateTime="{ row }">
        <template v-if="row.original.startDateTime">
          <span class="block truncate font-semibold">{{ df.format(row.original.startDateTime) }}</span>
          <span class="block truncate text-muted-foreground tabular-nums">{{ tf.format(row.original.startDateTime) }}<template v-if="row.original.endDateTime"> – {{ tf.format(row.original.endDateTime) }}</template></span>
        </template>
      </template>

      <template #cell-title="{ row }">
        <span class="flex items-center gap-2">
          <!-- For the keyboard, and to open in a tab of its own: the rest of the row is only for a mouse -->
          <NuxtLink
            :to="`/booking/${row.original.id}`"
            class="min-w-0 truncate decoration-primary decoration-2 underline-offset-4 hover:underline"
            @click.stop
          >{{ row.original.title || 'Untitled' }}</NuxtLink>
          <Badge
            v-if="status(row.original)"
            :variant="status(row.original) === 'Underway' ? 'default' : 'outline'"
          >
            {{ status(row.original) }}
          </Badge>
        </span>
      </template>

      <template #cell-contact="{ row }">
        <span class="block truncate">{{ row.original.contactName }}</span>
        <span class="block truncate text-muted-foreground tabular-nums">{{ row.original.contactPhone }}</span>
      </template>

      <template #cell-duration="{ row }">
        <span class="whitespace-nowrap tabular-nums">{{ describeDuration(row.original) }}</span>
      </template>

      <template #cell-id="{ row }">
        <NuxtLink
          :to="`/booking/${row.original.id}`"
          class="underline decoration-primary decoration-2 underline-offset-4 tabular-nums hover:decoration-4"
          @click.stop
        >
          {{ row.original.id?.substring(0, 8) }}
        </NuxtLink>
      </template>
    </DataTable>
  </AppPage>
</template>
