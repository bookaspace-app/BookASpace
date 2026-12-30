import { describe, expect, test } from 'vitest'
import { backToFront, line, project, type Box } from '~/lib/axonometric'
import { DAY, clock, filling, roomAt, rooms, roomsFree, walls } from '~/lib/home-building'

describe('the building on the home page', () => {
  test('a room is taken from when a booking starts until it ends, and is free until the next', () => {
    const room = { ...rooms[0]!, bookings: [{ title: 'Briefing', from: 13, to: 15 }, { title: 'Review', from: 17, to: 18 }] }
    const at = (hour: number) => {
      const { booking, until } = roomAt(room, hour)
      return [booking?.title, until]
    }

    expect([12.75, 13, 14.75, 15, 18].map(at)).toEqual([[undefined, 13], ['Briefing', 15], ['Briefing', 15], [undefined, 17], [undefined, DAY.to]])
  })

  test('is shown with some rooms taken, some free, and one being picked', () => {
    expect(roomsFree(DAY.now).map(room => room.name)).toEqual(['Room B', 'Court 1', 'Studio'])
    expect(rooms.filter(room => roomAt(room, DAY.now).booking?.picking)).toHaveLength(1)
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
  })

  test('a room that is taken is filled from wall to wall, all of them as high as the walls', () => {
    const overlap = (a: Box, b: Box) => a.u[0] < b.u[1] - 0.001 && b.u[0] < a.u[1] - 0.001 && a.v[0] < b.v[1] - 0.001 && b.v[0] < a.v[1] - 0.001

    for (const room of rooms) {
      expect(filling(room).z).toEqual(walls[0]!.z)
      expect(walls.filter(wall => overlap(wall, filling(room))), room.name).toEqual([])
    }
  })

  test('the pen trembles the same way each time, as the page is drawn twice', () => {
    const [from, to] = [project(0, 0), project(3, 0)]

    expect(line(from, to)).toBe(line(from, to))
    expect(line(from, to)).not.toMatch(/NaN/)
  })
})
