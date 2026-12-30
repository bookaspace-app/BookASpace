import { describe, expect, test } from 'vitest'
import { backToFront, line, project, type Box } from '~/lib/axonometric'
import { DAY, clock, hoursLeft, rooms, roomsFree, walls } from '~/lib/home-building'

describe('the building on the home page', () => {
  test('a booking is as tall as what is left of it, and is gone once it ends', () => {
    const booking = { title: 'Briefing', from: 13, to: 15 }

    expect([12.75, 13, 14.5, 15].map(hour => hoursLeft(booking, hour))).toEqual([0, 2, 0.5, 0])
  })

  test('is shown with some rooms taken, some free, and one being picked', () => {
    expect(roomsFree(DAY.now).map(room => room.name)).toEqual(['Room B', 'Court 1', 'Studio'])
    expect(rooms.flatMap(room => room.bookings).filter(booking => booking.picking && hoursLeft(booking, DAY.now))).toHaveLength(1)
  })

  test('nothing is booked twice for the same time', () => {
    for (const { bookings } of rooms) {
      bookings.slice(1).forEach((booking, i) => expect(booking.from).toBeGreaterThanOrEqual(bookings[i]!.to))
    }
  })

  test('says the time as a clock does', () => {
    expect([8, 13.5, 19.75].map(clock)).toEqual(['08:00', '13:30', '19:45'])
  })
})

describe('drawing it', () => {
  test('what is in front is drawn after what is behind', () => {
    const box = (u: number, v: number): Box => ({ u: [u, u + 1], v: [v, v + 1], z: [0, 1] })
    const [front, middle, back] = [box(0, 2), box(1, 1), box(2, 0)]

    expect(backToFront([{ box: front }, { box: back }, { box: middle }]).map(({ box }) => box)).toEqual([back, middle, front])
    expect(backToFront(walls)).toHaveLength(walls.length)
  })

  test('the pen trembles the same way each time, as the page is drawn twice', () => {
    const [from, to] = [project(0, 0), project(3, 0)]

    expect(line(from, to)).toBe(line(from, to))
    expect(line(from, to)).not.toMatch(/NaN/)
  })
})
