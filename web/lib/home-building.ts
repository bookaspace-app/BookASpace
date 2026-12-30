// The building on the home page and a day of bookings in it. The drawing (components/home/building.vue) and the schedule under it
// (components/home/schedule.vue) are both of this day, and of the same moment in it.
import type { Box, Range } from './axonometric'

export interface HomeBooking {
  title: string
  /** Hours of the day, so 13.5 is half past one */
  from: number
  to: number
  /** The one somebody is picking, rather than one that is made */
  picking?: boolean
}

export interface HomeRoom {
  name: string
  kind: string
  /** Where it is in the building, to the middle of its walls */
  u: Range
  v: Range
  bookings: HomeBooking[]
}

/** What the day runs from and to, and when it is until somebody moves it */
export const DAY = { from: 8, to: 20, now: 14 }

export const rooms: HomeRoom[] = [
  {
    name: 'Room A',
    kind: 'Meeting room',
    u: [0, 4.8],
    v: [0, 5.4],
    bookings: [
      { title: 'Team stand-up', from: 9, to: 10.5 },
      { title: 'Client call', from: 13, to: 15.5 },
    ],
  },
  {
    name: 'Room B',
    kind: 'Meeting room',
    u: [4.8, 9.6],
    v: [0, 5.4],
    bookings: [
      { title: 'Interviews', from: 10, to: 12 },
      { title: 'Budget review', from: 15.5, to: 17 },
    ],
  },
  {
    name: 'Science Lab',
    kind: 'Lab',
    u: [9.6, 14.6],
    v: [0, 5.4],
    bookings: [
      { title: 'Workshop', from: 9.5, to: 11.5 },
      { title: 'New booking', from: 14, to: 16, picking: true },
    ],
  },
  {
    name: 'Main Hall',
    kind: 'Hall',
    u: [14.6, 21],
    v: [0, 7.4],
    bookings: [
      { title: 'Rehearsal', from: 8, to: 11 },
      { title: 'Town hall', from: 13, to: 17 },
    ],
  },
  {
    name: 'Court 1',
    kind: 'Sports court',
    u: [0, 9.6],
    v: [7.4, 13],
    bookings: [
      { title: 'Lunch game', from: 12, to: 13.5 },
      { title: 'Training', from: 16.5, to: 19 },
    ],
  },
  {
    name: 'Training Room',
    kind: 'Classroom',
    u: [9.6, 15.2],
    v: [7.4, 13],
    bookings: [
      { title: 'Onboarding', from: 10, to: 12 },
      { title: 'Briefing', from: 13, to: 15 },
    ],
  },
  {
    name: 'Studio',
    kind: 'Arts studio',
    u: [15.2, 21],
    v: [7.4, 13],
    bookings: [
      { title: 'Pottery', from: 9, to: 12 },
      { title: 'Dance class', from: 18, to: 19.5 },
    ],
  },
]

export const isOn = (booking: HomeBooking, hour: number) => hour >= booking.from && hour < booking.to

export const roomsFree = (hour: number) => rooms.filter(room => !room.bookings.some(booking => isOn(booking, hour)))

/** Whether a room is taken at an hour of the day, and until when that stays so */
export function roomAt(room: HomeRoom, hour: number) {
  const booking = room.bookings.find(booking => isOn(booking, hour))
  const next = room.bookings.find(booking => booking.from > hour)
  return { booking, until: booking?.to ?? next?.from ?? DAY.to }
}

/** 13.5 as 13:30 */
export function clock(hour: number) {
  const minutes = Math.round(hour * 60)
  return `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`
}

const WALL = 0.24
/** The walls are cut off low, and what fills a room is as high, whatever is booked */
export const HEIGHT = 0.7
const LENGTH = 21
const WIDTH = 13
const half = WALL / 2

// A wall along the building at `v`, or across it at `u`, in pieces between its doors
const along = (v: number, ...pieces: Range[]): Box[] => pieces.map(piece => ({ u: piece, v: [v - half, v + half], z: [0, HEIGHT] }))
const across = (u: number, ...pieces: Range[]): Box[] => pieces.map(piece => ({ u: [u - half, u + half], v: piece, z: [0, HEIGHT] }))

export const walls: Box[] = [
  // Outside, with the way in at the end of the corridor
  ...along(0, [-half, LENGTH + half]),
  ...along(WIDTH, [-half, LENGTH + half]),
  ...across(0, [half, 5.5], [7.3, WIDTH - half]),
  ...across(LENGTH, [half, WIDTH - half]),
  // Either side of the corridor
  ...along(5.4, [half, 1.8], [3, 6.6], [7.8, 11.5], [12.7, 14.6 - half]),
  ...along(7.4, [half, 4.2], [5.8, 11], [12.2, 17.5], [18.7, LENGTH - half]),
  // Between the rooms
  ...across(4.8, [half, 5.4 - half]),
  ...across(9.6, [half, 5.4 - half]),
  ...across(14.6, [half, 5.4 + half]),
  ...across(9.6, [7.4 + half, WIDTH - half]),
  ...across(15.2, [7.4 + half, WIDTH - half]),
]

/** What the building stands on */
export const slab: Box = { u: [-0.45, LENGTH + 0.45], v: [-0.45, WIDTH + 0.45], z: [-0.35, 0] }

/** What fills a room while it is taken: all of it, from wall to wall */
export const filling = (room: HomeRoom): Box => ({
  u: [room.u[0] + half, room.u[1] - half],
  v: [room.v[0] + half, room.v[1] - half],
  z: [0, HEIGHT],
})

/** The lines painted on the court, each as the corners it goes through */
export const court: Range[][] = [
  [[0.9, 8.2], [8.7, 8.2], [8.7, 12.2], [0.9, 12.2], [0.9, 8.2]],
  [[0.9, 9.3], [2.3, 9.3], [2.3, 11.1], [0.9, 11.1]],
  [[8.7, 9.3], [7.3, 9.3], [7.3, 11.1], [8.7, 11.1]],
]
