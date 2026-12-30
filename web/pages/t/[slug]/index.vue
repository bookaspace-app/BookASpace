<script setup lang="ts">
import { useGetOrgBookings, useGetOrgFacilitiesBookable } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Bookings' })

const { slug, org, isAdmin, timeZone, path } = useTenant()
const pages = useTenantPages()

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

// What is to come, from now on, or what has been, back from now
const when = useRouteQuery<'upcoming' | 'past'>('when', 'upcoming')
const whenOptions = [
  { label: 'Upcoming', value: 'upcoming' as const },
  { label: 'Past', value: 'past' as const },
]

const rows = computed(() => {
  const words = globalFilter.value.trim().toLowerCase()
  const past = when.value === 'past'
  return (bookings.value ?? []).filter((b) => {
    if ((b.endDateTime <= now.value) !== past) {
      return false
    }

    if (facilityFilter.value.length && !facilityFilter.value.includes(b.facilityName ?? '')) {
      return false
    }

    return !words || [b.title, b.facilityName, b.description, b.contactName, b.contactPhone, b.bookedBy.displayName].some(v => (v ?? '').toLowerCase().includes(words))
  }).sort((a, b) => (a.startDateTime.getTime() - b.startDateTime.getTime()) * (past ? -1 : 1))
})

const entries = useTenantEntries(rows)

const filtered = computed(() => !!globalFilter.value.trim() || facilityFilter.value.length > 0)
const nothing = computed(() => {
  if (filtered.value) {
    return 'No bookings match.'
  }

  if (when.value === 'past') {
    return mine.value ? 'You have no past bookings.' : 'There are no past bookings.'
  }

  return mine.value ? 'You have no upcoming bookings.' : `Nothing is booked${org.value ? ` at ${org.value.name}` : ''}.`
})
const noFacilities = computed(() => bookable.value !== undefined && bookable.value.length === 0)
</script>

<template>
  <AppPage
    :tabs="pages.bookings.value"
    :count="bookings && rows.length"
  >
    <!-- The menu has it too, but that is put away on a phone -->
    <template #actions>
      <Button
        as-child
        class="md:hidden"
      >
        <NuxtLink :to="path('book')">Book</NuxtLink>
      </Button>
    </template>

    <template #tools>
      <AppSegments
        v-model="when"
        :options="whenOptions"
        label="When"
      />

      <div class="relative min-w-40 flex-1 @5xl:max-w-64">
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
        class="min-w-36 flex-1 @5xl:max-w-56"
      />

      <AppSwitchField
        v-model="mine"
        label="Only mine"
      />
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

    <Alert
      v-if="error"
      variant="destructive"
    >
      <Icon name="lucide:circle-alert" />
      <AlertTitle>Couldn't load the bookings</AlertTitle>
      <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try again.' }}</AlertDescription>
    </Alert>

    <ScheduleAgenda
      :bookings="entries"
      :time-zone="timeZone"
      :now="now"
      :loading="isPending"
      :empty="nothing"
    />
  </AppPage>
</template>
