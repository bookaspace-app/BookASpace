import { CalendarDateTime, fromDate, toZoned } from '@internationalized/date'
import { addDaysIn, type Slot } from './slots'

// Kept out of utils/ and composables/ for the reason given in slots.ts: those are auto-imported, and the timeline of the
// pages that are not organization-aware has names of its own in there.

export const HOUR_WIDTH = 48
export const DAY_WIDTH = HOUR_WIDTH * 24

/** The part of each day that is drawn, as hours of the wall clock, and how wide an hour of it is, in pixels */
export interface Scale {
  from: number
  to: number
  hourWidth: number
}

export const WHOLE_DAY: Scale = { from: 0, to: 24, hourWidth: HOUR_WIDTH }

/** When most facilities are used. The night is only drawn if something is booked in it. */
export const DAYTIME = { from: 7, to: 22 }

export interface TimelineFacility {
  id: string
  name: string
  category?: string | null
}

export interface TimelineBooking {
  id: string
  facilityId: string
  facilityName?: string | null
  startDateTime: Date
  endDateTime: Date
}

export interface TimelineBlock<B> {
  booking: B
  /** Pixels from the start of the window */
  left: number
  width: number
}

export interface TimelineRow<B> {
  facilityId: string
  name: string
  blocks: TimelineBlock<B>[]
}

export interface TimelineSection<B> {
  group: string
  rows: TimelineRow<B>[]
}

/** The time on the wall in the time zone, counted as if it were UTC, so that a day is 24 hours whatever the clocks did. */
function wallTime(date: Date, timeZone: string) {
  const z = fromDate(date, timeZone)
  return Date.UTC(z.year, z.month - 1, z.day, z.hour, z.minute, z.second, z.millisecond)
}

/**
 * How far along the timeline a moment is, in pixels. The timeline has a column for each day, and each is so many hours of
 * the wall clock: when the clocks go back a day is 25 hours long, but ten in the morning is still where ten is. A moment in
 * the part of a day that isn't drawn is at the edge of what is.
 */
export function positionOf(date: Date, from: Date, timeZone: string, scale = WHOLE_DAY) {
  const hours = (wallTime(date, timeZone) - wallTime(from, timeZone)) / 3_600_000
  const day = Math.floor(hours / 24)
  const hour = Math.min(Math.max(hours - day * 24, scale.from), scale.to)
  return (day * (scale.to - scale.from) + hour - scale.from) * scale.hourWidth
}

/** The slot that starts at or before a place on the timeline, which is how `positionOf` is undone. */
export function slotAt(position: number, from: Date, timeZone: string, scale: Scale, slotMinutes: number) {
  const hours = Math.max(position / scale.hourWidth, 0)
  const day = Math.floor(hours / (scale.to - scale.from))
  const minutes = (scale.from + hours - day * (scale.to - scale.from)) * 60
  // A little over, so that the start of a slot isn't taken for the end of the one before it
  const slot = Math.floor((minutes + 0.01) / slotMinutes) * slotMinutes
  const z = fromDate(addDaysIn(from, day, timeZone), timeZone)
  return toZoned(new CalendarDateTime(z.year, z.month, z.day).add({ minutes: slot }), timeZone).toDate()
}

/**
 * The hours of the day to draw: the daytime, and as much more as it takes to show when each booking starts and ends, and now.
 * A booking of the whole day and more is seen to be one without the night.
 */
export function hoursToDraw(bookings: Pick<TimelineBooking, 'startDateTime' | 'endDateTime'>[], timeZone: string, now?: Date) {
  let { from, to } = DAYTIME
  const include = (hour: number) => {
    from = Math.min(from, Math.floor(hour))
    to = Math.max(to, Math.ceil(hour))
  }

  for (const { startDateTime, endDateTime } of bookings) {
    const start = wallTime(startDateTime, timeZone) / 3_600_000
    const midnight = Math.floor(start / 24) * 24
    const [starts, ends] = [start - midnight, wallTime(endDateTime, timeZone) / 3_600_000 - midnight]
    if (starts <= DAYTIME.from && ends >= DAYTIME.to) {
      continue
    }

    include(starts)
    // Into another day: the night between the two is drawn, and where it ends
    if (ends > 24) {
      to = 24
      from = 0
    }
    else {
      include(ends)
    }
  }

  if (now) {
    const hour = fromDate(now, timeZone).hour
    include(hour)
    include(hour + 1)
  }
  return { from, to }
}

/** The moment each day of the window begins in. */
export function dayStarts(from: Date, days: number, timeZone: string) {
  return Array.from({ length: days }, (_, i) => addDaysIn(from, i, timeZone))
}

export interface TimelineInput<B> {
  bookings: B[]
  facilities: TimelineFacility[]
  /** The start of the first day */
  from: Date
  days: number
  now: Date
  timeZone: string
  /** All of each day, unless it is given */
  scale?: Scale
  /** Only these facilities, if there are any */
  only?: string[]
  onlyBooked?: boolean
}

/**
 * What the timeline draws: the facilities under the kind they are, each with the bookings that have not finished, as
 * far as the window shows of them. A facility that has gone can still have bookings, and is shown with them.
 */
export function layoutTimeline<B extends TimelineBooking>(input: TimelineInput<B>): TimelineSection<B>[] {
  const { bookings, facilities, from, days, now, timeZone, scale = WHOLE_DAY, only = [], onlyBooked = false } = input
  const to = addDaysIn(from, days, timeZone)
  const total = days * (scale.to - scale.from) * scale.hourWidth

  const rows = new Map<string, TimelineRow<B> & { group: string }>()
  for (const facility of facilities) {
    rows.set(facility.id, { facilityId: facility.id, name: facility.name, group: facility.category ?? 'Other', blocks: [] })
  }

  for (const booking of bookings) {
    const { startDateTime: start, endDateTime: end } = booking
    if (end <= now || end <= from || start >= to) {
      continue
    }

    let row = rows.get(booking.facilityId)
    if (!row) {
      row = { facilityId: booking.facilityId, name: booking.facilityName ?? 'A facility that is gone', group: 'Other', blocks: [] }
      rows.set(booking.facilityId, row)
    }

    const left = Math.max(positionOf(start, from, timeZone, scale), 0)
    const right = Math.min(positionOf(end, from, timeZone, scale), total)
    row.blocks.push({ booking, left, width: right - left })
  }

  const sections = new Map<string, TimelineRow<B>[]>()
  for (const row of rows.values()) {
    if ((only.length && !only.includes(row.facilityId)) || (onlyBooked && row.blocks.length === 0)) {
      continue
    }

    row.blocks.sort((a, b) => a.left - b.left)
    sections.set(row.group, [...(sections.get(row.group) ?? []), row])
  }

  return [...sections].map(([group, groupRows]) => ({ group, rows: groupRows }))
}

/** A booking as the list and the timeline show it, whichever API it is from */
export interface ScheduleEntry extends TimelineBooking {
  title: string
  /** Whether it is the caller's own */
  mine: boolean
  /** Whose it is */
  by?: string
  /** Who to ask about it */
  contact?: string
  /** The page about it */
  to: string
}

/** What is in the way of booking a facility: what it is booked for, and what is already in the list to be booked */
export function takenAt(facilityId: string, bookings: TimelineBooking[], queued: Slot[]) {
  return [
    ...bookings.filter(b => b.facilityId === facilityId).map(({ startDateTime, endDateTime }) => ({ startDateTime, endDateTime })),
    ...queued.filter(s => s.facilityId === facilityId).map(({ start, end }) => ({ startDateTime: start, endDateTime: end })),
  ]
}
