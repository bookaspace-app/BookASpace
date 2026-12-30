import type { BookingWithUser } from '~/api'
import { useGetAuthMe } from '~/api'
import type { PageTab } from '~/components/app/tabs.vue'
import type { ScheduleEntry } from '~/lib/timeline'

/** The same bookings, by day and by facility */
export const legacyBookingPages: PageTab[] = [
  { label: 'Bookings', to: '/booking' },
  { label: 'Timeline', to: '/booking/timeline' },
]

/** Bookings as the list and the timeline show them. Here a facility is known by its name, and a person by their phone number. */
export function useLegacyEntries(bookings: Ref<BookingWithUser[] | undefined>) {
  const { data: me } = useGetAuthMe()

  return computed<ScheduleEntry[]>(() => (bookings.value ?? []).flatMap(b => b.id && b.facilityName && b.startDateTime && b.endDateTime
    ? [{
        id: b.id,
        facilityId: b.facilityName,
        facilityName: b.facilityName,
        startDateTime: b.startDateTime,
        endDateTime: b.endDateTime,
        title: b.title || 'Untitled',
        mine: !!me.value && b.user?.phone === me.value.phone,
        by: b.user?.name ?? undefined,
        contact: [b.contactName, b.contactPhone && `(${b.contactPhone})`].filter(Boolean).join(' '),
        to: `/booking/${b.id}`,
      }]
    : []))
}
