<script setup lang="ts">
import { DAY, clock, rooms, type HomeBooking } from '~/lib/home-building'

// A picture of the timeline (pages/t/[slug]/timeline.vue), drawn with HTML so it is sharp at any size and costs no download. It is of the
// same day as the building at the top of the page.
const length = DAY.to - DAY.from
const hours = Array.from({ length }, (_, i) => DAY.from + i)
const bookingCount = rooms.reduce((sum, room) => sum + room.bookings.length, 0)

const along = (hour: number) => `${((hour - DAY.from) / length) * 100}%`
const place = ({ from, to }: HomeBooking) => ({ left: along(from), width: `${((to - from) / length) * 100}%` })

// A line at each hour, behind the bookings
const hourLines = {
  backgroundImage: 'linear-gradient(to right, var(--border) 1px, transparent 1px)',
  backgroundSize: `${100 / length}% 100%`,
}
</script>

<template>
  <div
    class="border-2 border-ink bg-card"
    role="img"
    aria-label="The Book A Space timeline: a day of bookings across meeting rooms, a lab, a hall, a sports court and a classroom, with a new booking being picked out"
  >
    <div class="flex items-center gap-2.5 border-b-2 border-ink px-4 py-3">
      <p class="type-title text-lg">
        Timeline
      </p>
      <Badge variant="secondary">
        {{ bookingCount }}
      </Badge>
      <span class="ms-auto text-sm font-semibold">Thursday</span>
    </div>

    <div class="grid grid-cols-[7rem_1fr] sm:grid-cols-[11rem_1fr]">
      <!-- The hours along the top -->
      <div class="border-r-2 border-b-2 border-ink" />
      <div class="flex border-b-2 border-ink pe-4">
        <span
          v-for="(hour, i) in hours"
          :key="hour"
          class="flex-1 py-1.5 ps-1 text-xs text-muted-foreground tabular-nums"
        ><span :class="i % 3 && 'max-sm:hidden'">{{ String(hour).padStart(2, '0') }}</span></span>
      </div>

      <template
        v-for="(room, row) in rooms"
        :key="room.name"
      >
        <div
          class="flex min-w-0 flex-col justify-center border-r-2 border-ink px-3 sm:px-4"
          :class="row && 'border-t border-t-border'"
        >
          <span class="truncate text-xs font-semibold sm:text-sm">{{ room.name }}</span>
          <span class="truncate text-xs text-muted-foreground max-sm:hidden">{{ room.kind }}</span>
        </div>
        <div
          class="min-w-0 pe-4"
          :class="row && 'border-t border-border'"
        >
          <div
            class="relative h-13"
            :style="hourLines"
          >
            <!-- Now, behind the bookings -->
            <div
              class="absolute inset-y-0 w-0.5 bg-destructive"
              :style="{ left: along(DAY.now) }"
            />
            <div
              v-for="booking in room.bookings"
              :key="booking.title"
              class="solid absolute top-2 bottom-3.5 flex items-center text-xs font-semibold"
              :class="booking.picking ? 'solid-primary bg-primary text-primary-foreground' : 'bg-secondary'"
              :style="place(booking)"
            >
              <span class="block truncate px-2 max-sm:hidden">{{ booking.title }}</span>
              <span
                v-if="booking.picking"
                class="absolute top-full left-full z-10 max-sm:hidden -mt-3 ms-4 bg-foreground px-1.5 py-0.5 whitespace-nowrap text-background tabular-nums"
              >{{ clock(booking.from) }} to {{ clock(booking.to) }}</span>
              <svg
                v-if="booking.picking"
                viewBox="0 0 16 20"
                class="absolute -right-3 -bottom-4 z-10 w-4 fill-card stroke-ink stroke-2"
              >
                <path d="M2 2v14l3.6-3.4L8 18l2.8-1.2L8.4 11.5H13z" />
              </svg>
            </div>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>
