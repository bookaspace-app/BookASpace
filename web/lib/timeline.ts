import { CalendarDateTime, fromDate, toZoned, type CalendarDate } from '@internationalized/date'
import { addDaysIn, type Slot } from './slots'

// Kept out of utils/ and composables/ for the reason given in slots.ts: those are auto-imported, and the timeline of the
// pages that are not organization-aware has names of its own in there.

/** How wide an hour is, in pixels, unless it is given */
export const HOUR_WIDTH = 48
export const DAY_WIDTH = HOUR_WIDTH * 24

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
 * How far along the timeline a moment is, in pixels. The timeline has a column for each day, and each is 24 hours of the wall
 * clock: when the clocks go back a day is 25 hours long, but ten in the morning is still where ten is.
 */
export function positionOf(date: Date, from: Date, timeZone: string, hourWidth = HOUR_WIDTH) {
  return (wallTime(date, timeZone) - wallTime(from, timeZone)) / 3_600_000 * hourWidth
}

/** The slot that starts at or before a place on the timeline, which is how `positionOf` is undone. */
export function slotAt(position: number, from: Date, timeZone: string, hourWidth: number, slotMinutes: number) {
  const hours = Math.max(position / hourWidth, 0)
  const day = Math.floor(hours / 24)
  const minutes = (hours - day * 24) * 60
  // A little over, so that the start of a slot isn't taken for the end of the one before it
  const slot = Math.floor((minutes + 0.01) / slotMinutes) * slotMinutes
  const z = fromDate(addDaysIn(from, day, timeZone), timeZone)
  return toZoned(new CalendarDateTime(z.year, z.month, z.day).add({ minutes: slot }), timeZone).toDate()
}

/** How many days of bookings are asked for at a time */
export const STRETCH_DAYS = 14

/**
 * The stretches of days that cover some days, each by the day it starts on. They are the same stretches wherever the timeline has been
 * scrolled to, so that each is only asked for once.
 */
export function stretchesOver(first: CalendarDate, days: number): CalendarDate[] {
  const into = first.calendar.toJulianDay(first) % STRETCH_DAYS
  return Array.from({ length: Math.ceil((into + days) / STRETCH_DAYS) }, (_, i) => first.add({ days: i * STRETCH_DAYS - into }))
}

/** From one moment to another */
export interface Span {
  from: Date
  to: Date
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
  timeZone: string
  hourWidth?: number
  /** Only these facilities, if there are any */
  only?: string[]
  /** Only the facilities with something booked in this, if it is given */
  bookedIn?: Span
}

/**
 * What the timeline draws: the facilities under the kind they are, each with its bookings, as
 * far as the window shows of them. A facility that has gone can still have bookings, and is shown with them.
 */
export function layoutTimeline<B extends TimelineBooking>(input: TimelineInput<B>): TimelineSection<B>[] {
  const { bookings, facilities, from, days, timeZone, hourWidth = HOUR_WIDTH, only = [], bookedIn } = input
  const to = addDaysIn(from, days, timeZone)
  const total = days * 24 * hourWidth

  const rows = new Map<string, TimelineRow<B> & { group: string }>()
  for (const facility of facilities) {
    rows.set(facility.id, { facilityId: facility.id, name: facility.name, group: facility.category ?? 'Other', blocks: [] })
  }

  for (const booking of bookings) {
    const { startDateTime: start, endDateTime: end } = booking
    if (end <= from || start >= to) {
      continue
    }

    let row = rows.get(booking.facilityId)
    if (!row) {
      row = { facilityId: booking.facilityId, name: booking.facilityName ?? 'Deleted facility', group: 'Other', blocks: [] }
      rows.set(booking.facilityId, row)
    }

    const left = Math.max(positionOf(start, from, timeZone, hourWidth), 0)
    const right = Math.min(positionOf(end, from, timeZone, hourWidth), total)
    row.blocks.push({ booking, left, width: right - left })
  }

  const sections = new Map<string, TimelineRow<B>[]>()
  for (const row of rows.values()) {
    if ((only.length && !only.includes(row.facilityId)) || (bookedIn && !row.blocks.some(({ booking: b }) => b.startDateTime < bookedIn.to && b.endDateTime > bookedIn.from))) {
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
