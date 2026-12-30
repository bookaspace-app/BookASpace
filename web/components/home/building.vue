<script setup lang="ts">
import { SCALE, aboveGround, backToFront, edges, faces, line, onFloor, project, type Box } from '~/lib/axonometric'
import { clock, court, doors, hoursLeft, rooms, slab, walls, type HomeBooking, type HomeRoom } from '~/lib/home-building'

// A sketch of a small building with its roof off, at an hour of the day. What is booked is a solid standing in its room, as tall as the
// time that is left of it, which sinks into the floor as the day goes on. The sums are in lib/axonometric.ts, and what there is to draw
// is in lib/home-building.ts. It is all in the HTML, and what moves when the page opens is CSS, so it needs no JavaScript to be seen.
const props = defineProps<{
  /** 13.5 is half past one */
  hour: number
}>()

const id = useId()

/** How tall an hour is */
const HOUR = 0.86

const path = (points: readonly (readonly [number, number])[]) => points.map(([u, v], i) => {
  const { x, y } = project(u, v)
  return `${i ? 'L' : 'M'}${x} ${y}`
}).join('')

function asWall({ box, window }: typeof walls[number]) {
  const { u: [u0, u1], v: [v0, v1], z: [, top] } = box
  // The glass is a line down the middle of the opening
  const glass = u1 - u0 > v1 - v0
    ? line(project(u0, (v0 + v1) / 2, top), project(u1, (v0 + v1) / 2, top), 0)
    : line(project((u0 + u1) / 2, v0, top), project((u0 + u1) / 2, v1, top), 0)
  const { upper, base } = edges(box, 1.5)
  return { window, faces: faces(box), lines: upper + base + (window ? glass : '') }
}

function asSolid(room: HomeRoom, booking: HomeBooking) {
  const box: Box = { ...room.stand, z: [0, (booking.to - booking.from) * HOUR] }
  const [across, front] = [room.stand.u[1] - room.stand.u[0], room.stand.v[1]]
  // The letters are as large as fits along it: the title, or the hours, which are smaller and about as long as nine letters
  const widest = Math.max(booking.title.length * 0.6, 5.6)
  const size = Math.round(Math.min((across - 0.5) * SCALE / widest, 28))
  return {
    booking,
    faces: faces(box),
    lines: edges(box),
    ground: aboveGround(box),
    size,
    title: onFloor(room.stand.u[0] + 0.25, room.stand.v[0] + 0.25, box.z[1]),
    // Along the top of its front
    side: `matrix(0.866 -0.5 0 1 ${project(room.stand.u[0] + 0.25, front, box.z[1]).x} ${project(room.stand.u[0] + 0.25, front, box.z[1]).y})`,
  }
}

// All but the hour is worked out once: where things are doesn't change, only how far each solid is down in the floor
const scene = backToFront<{ box: Box, wall?: ReturnType<typeof asWall>, room?: HomeRoom, furniture?: { faces: ReturnType<typeof faces>, lines: string }[], solids?: ReturnType<typeof asSolid>[] }>([
  ...walls.map(wall => ({ box: wall.box, wall: asWall(wall) })),
  ...rooms.map(room => ({
    box: { ...room.stand, z: [0, 1] } satisfies Box,
    room,
    furniture: backToFront((room.furniture ?? []).map(box => ({ box }))).map(({ box }) => ({ faces: faces(box), lines: edges(box, 1).upper })),
    solids: room.bookings.map(booking => asSolid(room, booking)),
  })),
])

const ground = { faces: faces(slab), lines: edges(slab, 10) }
const courtLines = court.map(path).join('')
const doorLines = doors.map(({ hinge: [u, v], shut, open }) => {
  // The leaf, and the quarter of an ellipse it swings through
  const at = (along: number, out: number) => project(u + shut[0] * along + open[0] * out, v + shut[1] * along + open[1] * out)
  const [hinge, leaf, shutAt] = [at(0, 0), at(0, 1), at(1, 0)]
  const [bend, bendBack] = [at(0.55, 1), at(1, 0.55)]
  return `${line(hinge, leaf, 0)}M${leaf.x} ${leaf.y}C${bend.x} ${bend.y} ${bendBack.x} ${bendBack.y} ${shutAt.x} ${shutAt.y}`
}).join('')

// What the drawing was set out with: the edges, going on past the corners
const setOut = ([[21.7, -0.7, 0, -1], [21.7, -0.7, 1, 0], [21.7, 13.7, 1, 0], [21.7, 13.7, 0, 1]] as const)
  .map(([u, v, du, dv]) => line(project(u + du * 0.6, v + dv * 0.6), project(u + du * 2.6, v + dv * 2.6), 0)).join('')

const labels = rooms.map(room => ({ name: room.name, at: onFloor(room.u[0] + 0.85, room.v[1] - 0.98) }))

function left(booking: HomeBooking) {
  const minutes = Math.round(hoursLeft(booking, props.hour) * 60)
  const [hours, rest] = [Math.floor(minutes / 60), minutes % 60]
  return [hours && `${hours} h`, rest && `${rest} min`].filter(Boolean).join(' ')
}

const sunk = (booking: HomeBooking) => `${Math.round((booking.to - booking.from - hoursLeft(booking, props.hour)) * HOUR * SCALE)}px`
</script>

<template>
  <svg
    class="building"
    viewBox="-50 -400 1108 700"
    aria-hidden="true"
  >
    <defs>
      <pattern
        :id="`${id}-hatch`"
        width="6"
        height="6"
        patternUnits="userSpaceOnUse"
        patternTransform="rotate(-62)"
      >
        <path
          d="M0 3H6"
          class="hatching"
        />
      </pattern>
    </defs>

    <path
      :d="setOut"
      class="pencil drawn"
      pathLength="1"
    />

    <!-- The slab it stands on, and what is on the floor -->
    <polygon
      :points="ground.faces.left"
      class="face-side"
    />
    <polygon
      :points="ground.faces.left"
      :fill="`url(#${id}-hatch)`"
    />
    <polygon
      :points="ground.faces.right"
      class="face-side"
    />
    <polygon
      :points="ground.faces.top"
      class="face-paper"
    />
    <path
      :d="ground.lines.upper + ground.lines.base"
      class="ink drawn"
      pathLength="1"
    />
    <path
      :d="courtLines"
      class="ink fine drawn"
      pathLength="1"
    />
    <path
      :d="doorLines"
      class="ink fine drawn"
      pathLength="1"
    />
    <text
      v-for="label in labels"
      :key="label.name"
      :transform="label.at"
      class="room"
    >{{ label.name }}</text>

    <template
      v-for="(thing, index) in scene"
      :key="index"
    >
      <g v-if="thing.wall">
        <polygon
          :points="thing.wall.faces.left"
          class="face-paper"
        />
        <polygon
          :points="thing.wall.faces.right"
          class="face-paper"
        />
        <polygon
          :points="thing.wall.faces.top"
          :class="thing.wall.window ? 'face-paper' : 'face-cut'"
        />
        <path
          :d="thing.wall.lines"
          class="ink fine drawn"
          pathLength="1"
        />
      </g>

      <g v-else>
        <g
          v-for="(piece, i) in thing.furniture"
          :key="i"
        >
          <polygon
            v-for="(points, face) in piece.faces"
            :key="face"
            :points="points"
            class="face-paper"
          />
          <path
            :d="piece.lines"
            class="ink fine drawn"
            pathLength="1"
          />
        </g>

        <g
          v-for="solid in thing.solids"
          :key="solid.booking.title"
          class="booking"
          :class="{ picking: solid.booking.picking, there: hoursLeft(solid.booking, hour) }"
          :style="{ '--sunk': sunk(solid.booking), '--all': `${Math.round((solid.booking.to - solid.booking.from) * HOUR * SCALE)}px`, '--order': index }"
        >
          <clipPath :id="`${id}-${index}-${solid.booking.from}`">
            <polygon :points="solid.ground" />
          </clipPath>
          <g :clip-path="`url(#${id}-${index}-${solid.booking.from})`">
            <g class="rises">
              <polygon
                :points="solid.faces.left"
                class="face-under"
              />
              <polygon
                :points="solid.faces.left"
                :fill="`url(#${id}-hatch)`"
              />
              <polygon
                :points="solid.faces.right"
                class="face-side"
              />
              <polygon
                :points="solid.faces.top"
                class="face-top"
              />
              <path
                :d="solid.lines.upper"
                class="ink"
              />
              <text
                :transform="solid.title"
                class="title"
                :style="{ fontSize: `${solid.size}px` }"
              >
                <tspan
                  x="0"
                  dy="0.8em"
                >{{ solid.booking.title }}</tspan>
                <tspan
                  x="0"
                  dy="1.15em"
                  class="time"
                >{{ clock(solid.booking.from) }} to {{ clock(solid.booking.to) }}</tspan>
              </text>
              <text
                :transform="solid.side"
                y="22"
                class="left"
                :class="{ gone: hoursLeft(solid.booking, hour) < 0.75 }"
              >{{ left(solid.booking) }}</text>
            </g>
          </g>
          <path
            :d="solid.lines.base"
            class="ink"
          />
        </g>
      </g>
    </template>
  </svg>
</template>

<style scoped>
.building {
  overflow: visible;
  --stroke: 2;
}

.ink,
.pencil {
  fill: none;
  stroke: var(--ink);
  stroke-width: var(--stroke);
  stroke-linecap: round;
}

.fine {
  stroke-width: calc(var(--stroke) * 0.6);
}

.pencil {
  stroke: var(--muted-foreground);
  stroke-width: 1;
}

.hatching {
  stroke: var(--ink);
  stroke-width: 1;
  opacity: 0.55;
}

.face-paper {
  fill: var(--card);
}

/* What the saw went through is solid ink, as it is on a plan */
.face-cut {
  fill: var(--ink);
}

.face-top {
  fill: var(--secondary);
}

.face-side {
  fill: var(--side);
}

.face-under {
  fill: var(--under);
}

.room {
  fill: var(--foreground);
  font-size: 17px;
  font-weight: 600;
}

.title,
.left {
  fill: var(--foreground);
  font-weight: 700;
}

.time {
  font-size: 0.8em;
  font-weight: 500;
}

.left {
  font-size: 17px;
  font-variant-numeric: tabular-nums;
}

/* Not enough above the floor to write it on */
.gone {
  opacity: 0;
}

.picking {
  .face-top {
    fill: var(--primary);
  }

  .face-side {
    fill: color-mix(in oklab, var(--primary-side), var(--primary) 35%);
  }

  .face-under {
    fill: var(--primary-under);
  }

  .title,
  .left {
    fill: var(--primary-foreground);
  }
}

/* Smaller than about half, only the larger letters can be read, and the lines need more weight */
@media (width < 40rem) {
  .building {
    --stroke: 3.2;
  }

  .hatching {
    stroke-width: 1.6;
  }

  .pencil,
  .time,
  .left {
    display: none;
  }

  .room {
    font-size: 22px;
  }
}

/* A booking that isn't on is wholly in the floor */
.booking {
  opacity: 0;
  transition: opacity 80ms 280ms;
}

.booking.there {
  opacity: 1;
  transition-delay: 0ms;
}

.rises {
  transform: translateY(var(--sunk));
  transition: transform 360ms cubic-bezier(0.2, 0.8, 0.3, 1);
}

/* Once, when the page opens: the lines are drawn, and then what is booked rises out of the floor */
@media (prefers-reduced-motion: no-preference) {
  .drawn {
    animation: draw 900ms ease-in-out backwards;
  }

  .face-cut,
  .room {
    animation: appear 200ms 650ms backwards;
  }

  .rises {
    animation: rise 700ms cubic-bezier(0.2, 0.9, 0.25, 1) calc(750ms + var(--order) * 9ms) backwards;
  }

  /* All of them, whether or not they are on: one that got this later, when the time is moved, would start it again */
  .booking {
    animation: appear 60ms calc(750ms + var(--order) * 9ms) backwards;
  }
}

@keyframes draw {
  from {
    stroke-dasharray: 1;
    stroke-dashoffset: 1;
  }

  to {
    stroke-dasharray: 1;
    stroke-dashoffset: 0;
  }
}

@keyframes appear {
  from {
    opacity: 0;
  }
}

@keyframes rise {
  from {
    transform: translateY(var(--all));
  }
}
</style>
