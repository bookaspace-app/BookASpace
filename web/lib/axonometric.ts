// Drawing in isometric projection, for the building on the home page: from where things are in it to the points and paths of an SVG.
//
// `u` runs along the building (up and to the right on the page), `v` across it (down and to the right), and `z` is up. All three are to
// the same scale, so a length along any of them can be measured off the drawing.
//
// The pen isn't quite steady, but it is the same each time: the page is drawn once when the app is built and again in the browser, and the
// two have to match. So there is no Math.random, and nothing that could round differently in another browser, such as Math.sin.

export type Range = readonly [from: number, to: number]

export interface Point {
  x: number
  y: number
}

export interface Box {
  u: Range
  v: Range
  z: Range
}

/** How many units of the SVG one unit of the building is */
export const SCALE = 36

const COS = 0.866
const SIN = 0.5

const round = (n: number) => Math.round(n * 10) / 10

export function project(u: number, v: number, z = 0): Point {
  return { x: round((u + v) * COS * SCALE), y: round((v - u) * SIN * SCALE - z * SCALE) }
}

export const polygon = (...points: Point[]) => points.map(p => `${p.x},${p.y}`).join(' ')

/** For an SVG `transform`: lays what is drawn (letters, mostly) on a face, starting at a point of the building */
export function onFloor(u: number, v: number, z = 0) {
  const { x, y } = project(u, v, z)
  return `matrix(${COS} ${-SIN} ${COS} ${SIN} ${x} ${y})`
}

/** Between -1 and 1, and always the same for the same numbers */
function tremble(...seeds: number[]) {
  let hash = 0x9E3779B9
  for (const seed of seeds) {
    hash = Math.imul(hash ^ Math.round(seed * 10), 0x5BD1E995)
    hash ^= hash >>> 15
  }
  return ((hash >>> 0) / 0xFFFFFFFF) * 2 - 1
}

/** A line as a draughtsman rules it: a little past the corner at each end, and not perfectly straight. */
export function line(from: Point, to: Point, overshoot = 4) {
  const length = Math.hypot(to.x - from.x, to.y - from.y) || 1
  const along = { x: (to.x - from.x) / length, y: (to.y - from.y) / length }
  const past = (which: number) => overshoot * (1 + 0.6 * tremble(from.x, from.y, to.x, to.y, which))
  const bow = Math.min(length / 90, 1.6) * tremble(to.x, to.y, from.x, from.y)

  const start = { x: from.x - along.x * past(1), y: from.y - along.y * past(1) }
  const end = { x: to.x + along.x * past(2), y: to.y + along.y * past(2) }
  const middle = { x: (from.x + to.x) / 2 - along.y * bow, y: (from.y + to.y) / 2 + along.x * bow }

  return `M${round(start.x)} ${round(start.y)}Q${round(middle.x)} ${round(middle.y)} ${round(end.x)} ${round(end.y)}`
}

/** The corners of the box in the drawing. Its left, front and right corners are at the top and at the bottom; the back one is only seen at the top. */
function corners({ u, v, z }: Box) {
  const at = (height: number) => ({
    left: project(u[0], v[0], height),
    back: project(u[1], v[0], height),
    right: project(u[1], v[1], height),
    front: project(u[0], v[1], height),
  })
  return { top: at(z[1]), base: at(z[0]) }
}

/** The three faces that can be seen, as the `points` of a polygon */
export function faces(box: Box) {
  const { top, base } = corners(box)
  return {
    top: polygon(top.left, top.back, top.right, top.front),
    left: polygon(top.left, top.front, base.front, base.left),
    right: polygon(top.front, top.right, base.right, base.front),
  }
}

/** The outlines of the faces that can be seen, as the `d` of paths: those that go up and down with the top, and those on the ground */
export function edges(box: Box, overshoot = 4) {
  const { top, base } = corners(box)
  const rule = (from: Point, to: Point) => line(from, to, overshoot)
  return {
    upper: [
      rule(top.left, top.back), rule(top.back, top.right), rule(top.right, top.front), rule(top.front, top.left),
      rule(top.left, base.left), rule(top.front, base.front), rule(top.right, base.right),
    ].join(''),
    base: rule(base.left, base.front) + rule(base.front, base.right),
  }
}

/**
 * Everything that can be above the ground a box stands on, however tall it is: what is outside it is in the ground. A box moved down
 * inside it sinks into the floor. There is a little to spare at the sides, for the lines that go past the corners.
 */
export function aboveGround(box: Box) {
  const { left, front, right } = corners(box).base
  const spare = 10
  const slope = SIN / COS
  return polygon(
    { x: round(left.x - spare), y: -2000 },
    { x: round(right.x + spare), y: -2000 },
    { x: round(right.x + spare), y: round(right.y - spare * slope) },
    front,
    { x: round(left.x - spare), y: round(left.y - spare * slope) },
  )
}

/** Whether `a` is wholly behind `b`, looked at from the front corner and above */
function isBehind(a: Box, b: Box) {
  return a.v[1] <= b.v[0] || a.u[0] >= b.u[1] || a.z[1] <= b.z[0]
}

/** In the order to draw them, so that what is in front covers what is behind. The boxes can touch, but not be in each other. */
export function backToFront<T extends { box: Box }>(things: readonly T[]): T[] {
  const left = [...things]
  const drawn: T[] = []
  while (left.length) {
    // Behind all the others that are left, or beside them. There always is one, but for boxes that go round each other in a ring.
    const next = left.findIndex(thing => left.every(other => other === thing || isBehind(thing.box, other.box) || !isBehind(other.box, thing.box)))
    drawn.push(...left.splice(Math.max(next, 0), 1))
  }
  return drawn
}
