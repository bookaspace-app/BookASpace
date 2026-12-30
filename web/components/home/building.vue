<script setup lang="ts">
import { aboveGround, backToFront, edges, faces, line, project, type Box } from '~/lib/axonometric'
import { HEIGHT, clock, court, filling, isOn, roomAt, rooms, slab, walls } from '~/lib/home-building'

// A sketch of a small building with its roof off, at an hour of the day. A room that is taken is full, and one that is free is empty. The
// sums are in lib/axonometric.ts, and what there is to draw is in lib/home-building.ts. It is all in the HTML, and what moves is CSS, so it
// needs no JavaScript to be seen. The schedule under it says the same to those who can't see it.
const props = defineProps<{
  /** 13.5 is half past one */
  hour: number
}>()

/** The name of the room that is pointed at, here or on the schedule */
const pointed = defineModel<string>('pointed')

const id = useId()
const VIEW = { x: -34, y: -430, width: 1128, height: 700 }

// All but the hour is worked out once: where things are doesn't change, only which rooms are filled
const scene = backToFront<{ box: Box, wall?: boolean, room?: typeof rooms[number] }>([
  ...walls.map(box => ({ box, wall: true })),
  ...rooms.map(room => ({ box: filling(room), room })),
]).map(({ box, wall, room }) => ({ wall, room, faces: faces(box), lines: edges(box, wall ? 0 : 1), ground: aboveGround(box), floor: faces({ ...box, z: [0, 0] }).top }))

const ground = { faces: faces(slab), lines: edges(slab, 6) }
const courtLines = court.map(points => points.slice(1).map(([u, v], i) => line(project(...points[i]!), project(u, v), 0)).join('')).join('')

// The names are HTML over the drawing, so that they are as large as other text however small it is drawn
const signs = computed(() => rooms.map((room) => {
  const { booking, until } = roomAt(room, props.hour)
  // In the middle of what can be seen of its floor, which the walls in front of it cover some of
  const { x, y } = project((room.u[0] + room.u[1]) / 2, (room.v[0] + room.v[1]) / 2, booking ? HEIGHT : HEIGHT * 0.45)
  return {
    // Only two words of a name are put on two lines, where there isn't the room for one: never "Room" and "A"
    name: room.name.replace(/ (?=\w$)/, '\u00A0'),
    picking: booking?.picking,
    state: booking ? 'Taken' : 'Free',
    until: clock(until),
    place: { left: `${(x - VIEW.x) / VIEW.width * 100}%`, top: `${(y - VIEW.y) / VIEW.height * 100}%` },
  }
}))
</script>

<template>
  <div
    class="building relative"
    aria-hidden="true"
    @pointerleave="pointed = undefined"
  >
    <svg
      :viewBox="`${VIEW.x} ${VIEW.y} ${VIEW.width} ${VIEW.height}`"
      class="block w-full"
    >
      <!-- What it stands on -->
      <polygon
        :points="ground.faces.left"
        class="face-under"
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
        class="ink"
      />

      <template
        v-for="(thing, index) in scene"
        :key="index"
      >
        <g v-if="thing.wall">
          <polygon
            :points="thing.faces.left"
            class="face-paper"
          />
          <polygon
            :points="thing.faces.right"
            class="face-paper"
          />
          <polygon
            :points="thing.faces.top"
            class="face-cut"
          />
          <path
            :d="thing.lines.upper + thing.lines.base"
            class="ink fine"
          />
        </g>

        <g
          v-else-if="thing.room"
          :class="{ pointed: pointed === thing.room.name }"
          @pointerenter="pointed = thing.room.name"
        >
          <polygon
            :points="thing.floor"
            class="floor"
          />
          <path
            v-if="thing.room.name === 'Court 1'"
            :d="courtLines"
            class="paint"
          />

          <clipPath :id="`${id}-${index}`">
            <polygon :points="thing.ground" />
          </clipPath>
          <g
            v-for="booking in thing.room.bookings"
            :key="booking.title"
            class="booking"
            :class="{ picking: booking.picking, on: isOn(booking, hour) }"
            :clip-path="`url(#${id}-${index})`"
          >
            <g class="rises">
              <polygon
                :points="thing.faces.left"
                class="face-under"
              />
              <polygon
                :points="thing.faces.right"
                class="face-side"
              />
              <polygon
                :points="thing.faces.top"
                class="face-top"
              />
              <path
                :d="thing.lines.upper"
                class="ink fine"
              />
            </g>
          </g>
        </g>
      </template>
    </svg>

    <p
      v-for="sign in signs"
      :key="sign.name"
      class="sign"
      :class="{ 'text-primary-foreground': sign.picking }"
      :style="sign.place"
    >
      <span class="block font-bold">{{ sign.name }}</span>
      <span
        v-if="sign.picking"
        class="until"
      >New booking</span>
      <span
        v-else
        class="until"
      ><span class="state">{{ sign.state }}&nbsp;</span>until {{ sign.until }}</span>
    </p>
  </div>
</template>

<style scoped>
.ink {
  fill: none;
  stroke: var(--ink);
  stroke-width: 2.4;
  stroke-linecap: round;
}

.fine {
  stroke-width: 1.6;
}

/* The lines on the floor of the court, which its name is written over */
.paint {
  fill: none;
  stroke: var(--border);
  stroke-width: 2;
}

.face-paper,
.floor {
  fill: var(--card);
}

/* What the saw went through is solid ink, as it is on a plan */
.face-cut {
  fill: var(--ink);
}

.face-top {
  fill: var(--taken);
}

.face-side {
  fill: var(--side);
}

.face-under {
  fill: var(--under);
}

.picking {
  .face-top {
    fill: var(--primary);
  }

  .face-side {
    fill: var(--primary-side);
  }

  .face-under {
    fill: var(--primary-under);
  }
}

.pointed .floor {
  fill: var(--muted);
}

.pointed .face-top {
  fill: color-mix(in oklab, var(--taken), var(--ink) 18%);
}

.pointed .picking .face-top {
  fill: color-mix(in oklab, var(--primary), var(--ink) 12%);
}

.building {
  container-type: inline-size;
}

.sign {
  position: absolute;
  translate: -50% -50%;
  text-align: center;
  font-size: 0.8125rem;
  line-height: 1.25;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  pointer-events: none;
  transition: top 260ms cubic-bezier(0.2, 0.8, 0.3, 1);
}

@media (width < 40rem) {
  .ink {
    stroke-width: 3.4;
  }

  .fine {
    stroke-width: 2.6;
  }
}

.until {
  display: block;
}

/* As much on the signs as the rooms are wide enough for: the schedule has all of it */
@container (width < 38rem) {
  .state {
    display: none;
  }
}

@container (width < 30rem) {
  .until {
    display: none;
  }

  .sign {
    width: min-content;
    font-size: 0.6875rem;
    line-height: 1.1;
    white-space: normal;
  }
}

/* What isn't on is wholly in the floor, and comes up out of it */
.booking {
  visibility: hidden;
  transition: visibility 0ms 260ms;
}

.booking.on {
  visibility: visible;
  transition-delay: 0ms;
}

.rises {
  transform: translateY(30px);
  transition: transform 260ms cubic-bezier(0.2, 0.8, 0.3, 1);
}

.on .rises {
  transform: none;
}

@media (forced-colors: active) {
  svg {
    forced-color-adjust: none;
  }
}
</style>
