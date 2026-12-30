import type { OrgBookingsBookingResponse } from '~/api'
import type { PageTab } from '~/components/app/tabs.vue'
import type { ScheduleEntry } from '~/lib/timeline'

/** The parts of an organization that are more than one page, each with its pages in the order they are used in. */
export function useTenantPages() {
  const { path } = useTenant()

  return {
    /** The same bookings, by day and by facility */
    bookings: computed<PageTab[]>(() => [
      { label: 'Bookings', to: path() },
      { label: 'Timeline', to: path('timeline') },
    ]),
    people: computed<PageTab[]>(() => [
      { label: 'People', to: path('admin', 'members') },
      { label: 'Teams', to: path('admin', 'teams') },
      { label: 'Invite links', to: path('admin', 'invites') },
    ]),
    settings: computed<PageTab[]>(() => [
      { label: 'Settings', to: path('admin', 'settings') },
      { label: 'History', to: path('admin', 'audit') },
    ]),
  }
}

/** The organization's bookings as the list and the timeline show them */
export function useTenantEntries(bookings: Ref<OrgBookingsBookingResponse[] | undefined>) {
  const { org, path } = useTenant()

  return computed<ScheduleEntry[]>(() => (bookings.value ?? []).map(b => ({
    id: b.id,
    facilityId: b.facilityId,
    facilityName: b.facilityName,
    startDateTime: b.startDateTime,
    endDateTime: b.endDateTime,
    title: b.title,
    mine: b.bookedBy.memberId === org.value?.me.memberId,
    by: b.bookedBy.displayName,
    contact: [b.contactName, b.contactPhone && `(${b.contactPhone})`].filter(Boolean).join(' '),
    to: path('bookings', b.id),
  })))
}
