<script setup lang="ts">
import { getLocalTimeZone } from '@internationalized/date'
import { useGetBooking, useGetFacility } from '~/api'

definePageMeta({
  layout: 'app',
})

const router = useRouter()
const basket = useBookingBasket()
const timeZone = getLocalTimeZone()

const { data: facilities, isPending: facilitiesIsPending } = useGetFacility()
const { data: bookings, isPending: bookingsIsPending, error } = useGetBooking()

const entries = useLegacyEntries(bookings)
const places = computed(() => (facilities.value ?? []).flatMap(f => f.name ? [{ id: f.name, name: f.name, category: f.category ?? 'Other' }] : []))
const queued = computed(() => basket.slots.value.map(({ facilityName, ...slot }) => ({ ...slot, facilityId: facilityName })))

// alt+n for a new booking, as on the list
const keys = useMagicKeys()
whenever(() => !!keys['Alt_KeyN']?.value, async () => {
  await router.push('/booking/new')
})
</script>

<template>
  <ScheduleTimeline
    :tabs="legacyBookingPages"
    book-path="/booking/new"
    :bookings="entries"
    :facilities="places"
    :time-zone="timeZone"
    :slot-minutes="30"
    :queued="queued"
    :loading="bookingsIsPending || facilitiesIsPending"
    :unknown="[]"
    :error="error"
    empty="No facilities to book"
    @add="basket.add([{ facilityName: $event.facilityId, start: $event.start, end: $event.end }])"
    @next="router.push('/booking/new/confirm')"
  />
</template>
