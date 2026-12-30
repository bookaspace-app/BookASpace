<script setup lang="ts">
import { h } from 'vue'
import { getCoreRowModel, getSortedRowModel, useVueTable, type ColumnDef, type Row, type SortingState } from '@tanstack/vue-table'
import { useGetOrgBookings, useGetOrgFacilitiesBookable, type OrgBookingsBookingResponse } from '~/api'
import DataTableHeader from '~/components/data-table-header.vue'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Bookings' })

type Booking = OrgBookingsBookingResponse

const router = useRouter()
const { slug, org, isAdmin, path } = useTenant()
const { df, tf } = useTenantFormatter()

// Every booking of the organization, as the old list did. A window of days is what the timeline asks for.
const mine = useRouteQuery<string, boolean>('mine', '', { transform: { get: v => v === '1', set: v => v ? '1' : '' } })
const now = useNow({ interval: 60_000 })

const { data: bookings, isPending, error } = useGetOrgBookings({
  path: computed(() => ({ slug: slug.value })),
  query: computed(() => ({ mine: mine.value })),
})
const { data: bookable } = useGetOrgFacilitiesBookable({ path: computed(() => ({ slug: slug.value })) })

const globalFilter = ref('')
const facilityFilter = ref<string[]>([])
const facilityOptions = computed(() => bookable.value?.map(f => f.name) ?? [])

const rows = computed(() => {
  const words = globalFilter.value.trim().toLowerCase()
  return (bookings.value ?? []).filter((b) => {
    if (facilityFilter.value.length && !facilityFilter.value.includes(b.facilityName ?? '')) {
      return false
    }

    return !words || [b.title, b.facilityName, b.description, b.contactName, b.contactPhone, b.bookedBy.displayName].some(v => (v ?? '').toLowerCase().includes(words))
  }).sort((a, b) => b.startDateTime.getTime() - a.startDateTime.getTime())
})

const column = (id: string, label: string, accessorFn: (booking: Booking) => unknown, size: number, phone: string): ColumnDef<Booking> => ({
  id,
  accessorFn,
  size,
  sortingFn: id === 'startDateTime' ? 'datetime' : 'alphanumeric',
  enableResizing: false,
  meta: { label, phone },
  header: ({ header }) => h(DataTableHeader, { header: header as never, label }),
})

const sorting = ref<SortingState>([])
const table = useVueTable({
  get data() { return rows.value },
  columns: [
    column('startDateTime', 'When', b => b.startDateTime, 200, 'max-sm:order-3 max-sm:flex max-sm:gap-2'),
    column('facilityName', 'Facility', b => b.facilityName, 200, 'max-sm:order-2'),
    column('title', 'Title', b => b.title, 280, 'max-sm:order-1 max-sm:text-base max-sm:font-semibold'),
    column('bookedBy', 'Booked by', b => b.bookedBy.displayName, 180, 'max-sm:order-4 max-sm:text-muted-foreground'),
  ],
  state: { get sorting() { return sorting.value } },
  onSortingChange: (change) => { sorting.value = typeof change === 'function' ? change(sorting.value) : change },
  getRowId: b => b.id,
  getCoreRowModel: getCoreRowModel(),
  getSortedRowModel: getSortedRowModel(),
})

function status(booking: Booking) {
  if (booking.endDateTime <= now.value) {
    return 'Over'
  }

  return booking.startDateTime <= now.value ? 'Underway' : undefined
}

function open(row: Row<Booking>) {
  router.push(path('bookings', row.original.id))
}

const empty = computed(() => !isPending.value && !error.value && (bookings.value?.length ?? 0) === 0)
const noFacilities = computed(() => bookable.value !== undefined && bookable.value.length === 0)
</script>

<template>
  <AppPage
    title="Bookings"
    :count="bookings && rows.length"
  >
    <template #actions>
      <Button as-child>
        <NuxtLink :to="path('book')">
          <Icon name="lucide:plus" />
          New
        </NuxtLink>
      </Button>
    </template>

    <TenantSetupChecklist v-if="isAdmin" />
    <TenantWelcome v-else-if="bookable?.length" />

    <Alert
      v-if="noFacilities && !isAdmin"
      variant="warning"
    >
      <Icon name="lucide:info" />
      <AlertTitle>You can't book anything yet</AlertTitle>
      <AlertDescription>An admin has to add facilities, or open some up for your team.</AlertDescription>
    </Alert>

    <div class="flex flex-wrap items-center gap-3">
      <div class="relative w-full sm:w-64">
        <Icon
          name="lucide:search"
          class="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2"
        />
        <Input
          v-model="globalFilter"
          placeholder="Keyword search"
          aria-label="Keyword search"
          class="pl-9"
        />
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

      <AppSwitchField
        v-model="mine"
        label="Only mine"
      />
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
      :empty="empty ? (mine ? 'You have no bookings.' : `Nothing is booked${org ? ` at ${org.name}` : ''}.`) : 'No bookings match.'"
      :row-height="61"
      class="min-h-72"
      @select="open"
    >
      <template #cell-startDateTime="{ row }">
        <span class="block font-semibold whitespace-nowrap">{{ df.format(row.original.startDateTime) }}</span>
        <span class="block whitespace-nowrap text-muted-foreground tabular-nums">{{ tf.format(row.original.startDateTime) }} – {{ tf.format(row.original.endDateTime) }}</span>
      </template>

      <template #cell-title="{ row }">
        <span class="flex items-center gap-2">
          <!-- For the keyboard, and to open in a tab of its own: the rest of the row is only for a mouse -->
          <NuxtLink
            :to="path('bookings', row.original.id)"
            class="decoration-primary decoration-2 underline-offset-4 hover:underline"
            @click.stop
          >{{ row.original.title }}</NuxtLink>
          <Badge
            v-if="status(row.original)"
            :variant="status(row.original) === 'Underway' ? 'default' : 'outline'"
          >
            {{ status(row.original) }}
          </Badge>
        </span>
      </template>
    </DataTable>
  </AppPage>
</template>
