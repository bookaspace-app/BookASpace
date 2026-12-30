// The building on the home page and a day of bookings in it. The drawing at the top of the page (components/home/building.vue) and the
// timeline further down (components/home/preview.vue) are both of this day.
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
  u: Range
  v: Range
  /** The part of its floor a booking stands on */
  stand: { u: Range, v: Range }
  /** What is in it, all of it where a booking stands, so that a room that is taken shows only that */
  furniture?: Box[]
  bookings: HomeBooking[]
}

const block = (u: number, v: number, length: number, width: number, height: number): Box => ({ u: [u, u + length], v: [v, v + width], z: [0, height] })

// A table with two chairs on each side of it
const meeting = (u: number) => [
  block(u, 1, 0.5, 0.4, 0.22),
  block(u + 0.9, 1, 0.5, 0.4, 0.22),
  block(u - 0.1, 1.6, 1.6, 1.3, 0.34),
  block(u, 3.1, 0.5, 0.4, 0.22),
  block(u + 0.9, 3.1, 0.5, 0.4, 0.22),
]

/** What the day runs from and to, and when it is until somebody moves it */
export const DAY = { from: 8, to: 20, now: 14 }

export const rooms: HomeRoom[] = [
  {
    name: 'Room A',
    kind: 'Meeting room',
    u: [0, 4.4],
    v: [0, 5.4],
    stand: { u: [0.9, 3.7], v: [0.8, 3.7] },
    furniture: meeting(1.6),
    bookings: [
      { title: 'Team stand-up', from: 9, to: 10.5 },
      { title: 'Client call', from: 13, to: 15.5 },
    ],
  },
  {
    name: 'Room B',
    kind: 'Meeting room',
    u: [4.4, 8.4],
    v: [0, 5.4],
    stand: { u: [5, 7.8], v: [0.8, 3.7] },
    furniture: meeting(5.7),
    bookings: [
      { title: 'Interviews', from: 10, to: 12 },
      { title: 'Budget review', from: 15.5, to: 17 },
    ],
  },
  {
    name: 'Science Lab',
    kind: 'Lab',
    u: [8.4, 13.6],
    v: [0, 5.4],
    stand: { u: [9.1, 13], v: [0.8, 3.7] },
    furniture: [9.4, 10.8, 12.2].map(u => block(u, 1, 0.6, 2.5, 0.42)),
    bookings: [
      { title: 'Workshop', from: 9.5, to: 11.5 },
      { title: 'New booking', from: 14, to: 16, picking: true },
    ],
  },
  {
    name: 'Main Hall',
    kind: 'Hall',
    u: [13.6, 21],
    v: [0, 7.4],
    stand: { u: [14.6, 20], v: [0.9, 5.5] },
    // Rows of seats, and a stage
    furniture: [...[14.8, 15.6, 16.4, 17.2].map(u => block(u, 1.4, 0.3, 3.6, 0.2)), block(18.4, 1.2, 1.4, 4, 0.3)],
    bookings: [
      { title: 'Rehearsal', from: 8, to: 11 },
      { title: 'Town hall', from: 13, to: 17 },
    ],
  },
  {
    name: 'Court 1',
    kind: 'Sports court',
    u: [0, 10],
    v: [7.4, 13],
    stand: { u: [1.2, 8.8], v: [8.1, 11.4] },
    bookings: [
      { title: 'Lunch game', from: 12, to: 13.5 },
      { title: 'Training', from: 16.5, to: 19 },
    ],
  },
  {
    name: 'Training Room',
    kind: 'Classroom',
    u: [10, 15.2],
    v: [7.4, 13],
    stand: { u: [10.8, 14.4], v: [8.2, 11.3] },
    furniture: [11, 12.2, 13.4].flatMap(u => [8.4, 9.5, 10.5].map(v => block(u, v, 0.5, 0.7, 0.3))),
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
    stand: { u: [16, 20.2], v: [8.2, 11.3] },
    furniture: [block(16.4, 8.6, 1.2, 2.3, 0.36), block(18.6, 8.6, 1.2, 2.3, 0.36)],
    bookings: [
      { title: 'Pottery', from: 9, to: 12 },
      { title: 'Dance class', from: 18, to: 19.5 },
    ],
  },
]

/** How much of the booking is still to come at an hour of the day: nothing before it starts, and then less and less. */
export function hoursLeft(booking: HomeBooking, hour: number) {
  return hour >= booking.from && hour < booking.to ? booking.to - hour : 0
}

export const roomsFree = (hour: number) => rooms.filter(room => room.bookings.every(booking => hoursLeft(booking, hour) === 0))

/** 13.5 as 13:30 */
export function clock(hour: number) {
  const minutes = Math.round(hour * 60)
  return `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`
}

const WALL = 0.28
const WALL_HEIGHT = 0.62
const LENGTH = 21
const WIDTH = 13
const half = WALL / 2

/** A piece of wall, or a window in one, which is drawn with glass in place of a solid top */
export interface Wall {
  box: Box
  window?: boolean
}

// A wall along the building at `v`, or across it at `u`, in pieces between its doors
const along = (v: number, ...pieces: [from: number, to: number, window?: boolean][]): Wall[] =>
  pieces.map(([from, to, window]) => ({ box: { u: [from, to], v: [v - half, v + half], z: [0, WALL_HEIGHT] }, window }))
const across = (u: number, ...pieces: [from: number, to: number, window?: boolean][]): Wall[] =>
  pieces.map(([from, to, window]) => ({ box: { u: [u - half, u + half], v: [from, to], z: [0, WALL_HEIGHT] }, window }))

export const walls: Wall[] = [
  // Outside, with the windows, and the way in at the end of the corridor
  ...along(0, [-half, 1], [1, 3.4, true], [3.4, 5.4], [5.4, 7.4, true], [7.4, 9.4], [9.4, 12.6, true], [12.6, 15.2], [15.2, 19.4, true], [19.4, LENGTH + half]),
  ...along(WIDTH, [-half, 1.6], [1.6, 4.2, true], [4.2, 5.8], [5.8, 8.4, true], [8.4, 11.2], [11.2, 14, true], [14, 16.4], [16.4, 19.8, true], [19.8, LENGTH + half]),
  ...across(0, [half, 1.4], [1.4, 4, true], [4, 5.6], [7.2, 9], [9, 11.4, true], [11.4, WIDTH - half]),
  ...across(LENGTH, [half, 2], [2, 5.4, true], [5.4, 9.2], [9.2, 11.4, true], [11.4, WIDTH - half]),
  // Either side of the corridor
  ...along(5.4, [half, 3], [4.1, 7], [8.1, 12.2], [13.3, 13.6 - half]),
  ...along(7.4, [half, 3.8], [5.8, 11], [12.1, 16.2], [17.3, LENGTH - half]),
  // Between the rooms
  ...across(4.4, [half, 5.4 - half]),
  ...across(8.4, [half, 5.4 - half]),
  ...across(13.6, [half, 5.4 + half], [7, 7.4 - half]),
  ...across(10, [7.4 + half, WIDTH - half]),
  ...across(15.2, [7.4 + half, WIDTH - half]),
]

/** What the building stands on */
export const slab: Box = { u: [-0.7, LENGTH + 0.7], v: [-0.7, WIDTH + 0.7], z: [-0.4, 0] }

/** A door swings from its hinge, along the wall and into the room */
export interface Door {
  hinge: Range
  /** Where it is when it is shut, and when it is open, from the hinge */
  shut: Range
  open: Range
}

export const doors: Door[] = [
  { hinge: [4.1, 5.4], shut: [-1.1, 0], open: [0, -1.1] },
  { hinge: [8.1, 5.4], shut: [-1.1, 0], open: [0, -1.1] },
  { hinge: [13.3, 5.4], shut: [-1.1, 0], open: [0, -1.1] },
  { hinge: [3.8, 7.4], shut: [1, 0], open: [0, 1] },
  { hinge: [5.8, 7.4], shut: [-1, 0], open: [0, 1] },
  { hinge: [11, 7.4], shut: [1.1, 0], open: [0, 1.1] },
  { hinge: [16.2, 7.4], shut: [1.1, 0], open: [0, 1.1] },
]

const circle = (u: number, v: number, radius: number, from: number, to: number): Range[] => {
  // The points of a circle, by turning a little at a time rather than with Math.sin (see axonometric.ts)
  const steps = 24
  const [cos, sin] = [0.965925826, 0.258819045]
  const points: Range[] = []
  let [x, y] = [radius, 0]
  for (let i = 0; i <= steps; i++) {
    if (i >= from && i <= to) {
      points.push([u + x, v + y])
    }
    [x, y] = [x * cos - y * sin, x * sin + y * cos]
  }
  return points
}

/** The lines painted on the court, each as the corners it goes through */
export const court: Range[][] = [
  [[1.2, 8.1], [8.8, 8.1], [8.8, 11.5], [1.2, 11.5], [1.2, 8.1]],
  [[5, 8.1], [5, 11.5]],
  circle(5, 9.8, 0.6, 0, 24),
  [[1.2, 9.2], [2.7, 9.2], [2.7, 10.4], [1.2, 10.4]],
  [[8.8, 9.2], [7.3, 9.2], [7.3, 10.4], [8.8, 10.4]],
  circle(2.7, 9.8, 0.6, 18, 24).concat(circle(2.7, 9.8, 0.6, 1, 6)),
  circle(7.3, 9.8, 0.6, 6, 18),
]
