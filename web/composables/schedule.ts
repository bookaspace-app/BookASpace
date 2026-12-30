import { CalendarDate, parseDate } from '@internationalized/date'
import { addDaysIn, dayOf, startOfDayIn } from '~/lib/slots'

/** How far ahead the timeline can be asked to show */
export const TIMELINE_DAYS = [1, 3, 7, 14, 30]

/**
 * The days that the timeline shows, in a time zone. They are in the address, so a timeline can be bookmarked and shared, and so that the
 * page that fetches the bookings and the timeline that draws them have the same.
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

  // Today, or a day after it that has been gone to. What has been is in the list.
  const firstDay = computed<CalendarDate>({
    get: () => {
      try {
        const asked = parseDate(dateQuery.value ?? '')
        return asked.compare(today.value) > 0 ? asked : today.value
      }
      catch {
        return today.value
      }
    },
    set: (day) => { dateQuery.value = day.compare(today.value) > 0 ? new CalendarDate(day.year, day.month, day.day).toString() : undefined },
  })
  // By their number, so that the same day is the same however often the clock is read
  const start = computed(() => startOfDayIn(firstDay.value.toDate(toValue(timeZone)), toValue(timeZone)).getTime())
  const from = computed(() => new Date(start.value))
  const to = computed(() => addDaysIn(from.value, daysQuery.value, toValue(timeZone)))
  const isToday = computed(() => firstDay.value.compare(today.value) === 0)

  return { now, days: daysQuery, today, firstDay, from, to, isToday }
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
    /** Thursday, 31 December */
    longDay: format({ weekday: 'long', day: 'numeric', month: 'long' }),
    longDayOfYear: format({ weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' }),
    year: format({ year: 'numeric' }),
  }
}
