import type { CalendarDate } from '@internationalized/date'
import { useQueries } from '@tanstack/vue-query'
import { getOrgBookings, getOrgBookingsQueryKey, type OrgBookingsBookingResponse } from '~/api'
import { dayOf, type Slot } from '~/lib/slots'
import { STRETCH_DAYS, stretchesOver } from '~/lib/timeline'

/**
 * What is booked around where the timeline has been scrolled to, a stretch of days at a time, and around the time that is picked, wherever
 * that is. `unknown` is what hasn't been answered yet.
 */
export function useTenantBookingsAround(firstDay: Ref<CalendarDate>, days: Ref<number>, picked: Ref<Slot | undefined>) {
  const { slug, timeZone } = useTenant()

  const stretches = computed(() => {
    // As much again on both sides, to be there before it is scrolled to
    const margin = Math.max(days.value, 3)
    const starts = [
      ...stretchesOver(firstDay.value.subtract({ days: margin }), days.value + margin * 2),
      ...(picked.value ? stretchesOver(dayOf(picked.value.start, timeZone.value), 1) : []),
    ]
    return [...new Map(starts.map(start => [start.toString(), {
      from: start.toDate(timeZone.value),
      to: start.add({ days: STRETCH_DAYS }).toDate(timeZone.value),
    }])).values()]
  })

  const results = useQueries({
    queries: computed(() => stretches.value.map(({ from, to }) => {
      const request = { path: { slug: slug.value }, query: { from, to, mine: false } }
      return {
        queryKey: getOrgBookingsQueryKey(request),
        queryFn: ({ signal }: { signal: AbortSignal }) => getOrgBookings({ ...request, signal, throwOnError: true }).unwrap(),
        // vue-query 5.90 can't track what is read of the answers while the number of stretches changes, and throws
        notifyOnChangeProps: 'all' as const,
        // With which stretch it is of, as the answers are a moment behind what is asked for
        select: (bookings: OrgBookingsBookingResponse[]) => ({ from, bookings }),
      }
    })),
  })
  const answers = computed(() => results.value.flatMap(result => result.data ? [result.data] : []))

  return {
    // One that goes from one stretch to the next is in both
    bookings: computed(() => [...new Map(answers.value.flatMap(answer => answer.bookings).map(booking => [booking.id, booking])).values()]),
    unknown: computed(() => stretches.value.filter(({ from }) => !answers.value.some(answer => answer.from.getTime() === from.getTime()))),
    error: computed(() => results.value.find(result => result.error)?.error),
  }
}
