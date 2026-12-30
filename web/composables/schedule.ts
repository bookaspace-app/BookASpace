import { CalendarDate, parseDate } from '@internationalized/date'
import { dayOf } from '~/lib/slots'

/** How many days the timeline can fit on the page */
export const TIMELINE_DAYS = [1, 3, 7, 14, 30]

/**
 * Where the timeline has been scrolled to, in a time zone, and how many days fit on the page. They are in the address, so a timeline can be
 * bookmarked and shared, and so that the page that fetches the bookings and the timeline that draws them have the same.
 */
export function useTimelineWindow(timeZone: MaybeRefOrGetter<string>) {
  const daysQuery = useRouteQuery<string | string[] | null | undefined, number>('days', '1', {
    transform: {
      get: (value) => {
        const days = Number(Array.isArray(value) ? value[0] : value)
        return TIMELINE_DAYS.includes(days) ? days : 1
      },
      set: value => String(value),
    },
  })
  const dateQuery = useRouteQuery<string | undefined>('date')
  const now = useNow({ interval: 60_000 })
  const today = computed(() => dayOf(now.value, toValue(timeZone)))

  /** The day at the left edge. It isn't in the address when it is today, so that a bookmark of today is still of today tomorrow. */
  const firstDay = computed<CalendarDate>({
    get: () => {
      try {
        return parseDate(dateQuery.value ?? '')
      }
      catch {
        return today.value
      }
    },
    set: (day) => { dateQuery.value = day.compare(today.value) === 0 ? undefined : new CalendarDate(day.year, day.month, day.day).toString() },
  })

  return { now, days: daysQuery, today, firstDay }
}

/** Dates and times as the list and the timeline write them, in a time zone */
export function useScheduleFormatter(timeZone: MaybeRefOrGetter<string>) {
  const format = (options: Intl.DateTimeFormatOptions) =>
    computed(() => new Intl.DateTimeFormat('en-SG', { ...options, timeZone: toValue(timeZone) }))

  return {
    df: format({ dateStyle: 'medium' }),
    tf: format({ timeStyle: 'short' }),
    /** Thu, 31 Dec */
    weekday: format({ weekday: 'short', day: 'numeric', month: 'short' }),
    weekdayOfYear: format({ weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' }),
    /** Thu */
    weekdayName: format({ weekday: 'short' }),
    /** Dec */
    month: format({ month: 'short' }),
    /** Thursday, 31 December */
    longDay: format({ weekday: 'long', day: 'numeric', month: 'long' }),
    longDayOfYear: format({ weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' }),
    year: format({ year: 'numeric' }),
  }
}
