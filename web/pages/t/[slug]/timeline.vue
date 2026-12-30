<script setup lang="ts">
import { useGetOrgBookings, useGetOrgFacilitiesBookable } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Timeline' })

const router = useRouter()
const { slug, org, isAdmin, timeZone, path } = useTenant()
const pages = useTenantPages()
const basket = useTenantBasket()
const { from, to } = useTimelineWindow(timeZone)

const { data: facilities, isPending: facilitiesIsPending } = useGetOrgFacilitiesBookable({ path: computed(() => ({ slug: slug.value })) })
const { data: bookings, isPending: bookingsIsPending, error } = useGetOrgBookings({
  path: computed(() => ({ slug: slug.value })),
  query: computed(() => ({ from: from.value, to: to.value, mine: false })),
})
const entries = useTenantEntries(bookings)
</script>

<template>
  <ScheduleTimeline
    :tabs="pages.bookings.value"
    :book-path="path('book')"
    :bookings="entries"
    :facilities="facilities ?? []"
    :time-zone="timeZone"
    :slot-minutes="org?.slotMinutes ?? 30"
    :queued="basket.slots.value"
    :loading="bookingsIsPending || facilitiesIsPending"
    :error="error"
    :empty="isAdmin ? 'There are no facilities yet.' : 'There are no facilities to book yet.'"
    @add="basket.add([$event])"
    @next="router.push(path('book', 'confirm'))"
  >
    <template
      v-if="isAdmin"
      #empty
    >
      <Button as-child>
        <NuxtLink :to="path('admin', 'facilities')">Add facilities</NuxtLink>
      </Button>
    </template>
  </ScheduleTimeline>
</template>
