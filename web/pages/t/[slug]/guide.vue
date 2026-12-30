<script setup lang="ts">
definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'How to book' })

// How the organization's pages are used, for whoever is new to them, with the walkthrough of the booking page a press away
const { org, timeZone, path } = useTenant()

// Shown for what they are on, and either can be looked at
const touch = ref(useMediaQuery('(pointer: coarse)').value)
function showFor(finger: boolean) {
  touch.value = finger
}
const walkthrough = computed(() => ({ path: path('book'), state: { tour: true } }))

const afterwards = computed(() => [
  {
    title: 'Bookings',
    description: 'What is booked from now on, day by day. "Only mine" shows just yours, and Past what has been.',
    icon: 'lucide:calendar-days',
    to: path(),
  },
  {
    title: 'Timeline',
    description: 'Every facility on one day, side by side. Press a free time to book it.',
    icon: 'lucide:chart-gantt',
    to: path('timeline'),
  },
  {
    title: 'Changing or cancelling',
    description: 'Open any booking from the list or calendar to view, update, or cancel it.',
    icon: 'lucide:pencil',
    to: path(),
  },
  {
    title: 'Telegram',
    description: 'Get booking alerts on Telegram by connecting your account.',
    icon: 'simple-icons:telegram',
    to: '/account',
  },
])

// How many times the drawing of a drag has been asked for again
const plays = ref(0)
</script>

<template>
  <AppPage title="How to book">
    <div class="w-full max-w-3xl space-y-10 pb-2">
      <section>
        <p class="max-w-prose text-lg text-pretty">
          Reserve a facility{{ org ? ` at ${org.name}` : '' }} in a couple of clicks. Nothing is confirmed until you submit, so feel free to test it out.
        </p>
        <div class="mt-5 flex flex-wrap gap-4">
          <Button as-child>
            <NuxtLink :to="walkthrough">
              <Icon name="lucide:route" />
              Walk me through it
            </NuxtLink>
          </Button>
          <Button
            variant="outline"
            as-child
          >
            <NuxtLink :to="path('book')">Make a booking</NuxtLink>
          </Button>
        </div>
      </section>

      <ol
        class="divide-y-2 divide-ink border-2 border-ink bg-card"
        aria-label="How to book"
      >
        <li class="step">
          <span class="step__number">1</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Pick a facility type
            </h3>
            <p class="step__text">
              Press <strong>Book a space</strong> and choose a type at the top. Each facility of that type gets a column on the calendar.
            </p>
          </div>
        </li>

        <li class="step">
          <span class="step__number">2</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Go to the day
            </h3>
            <p class="step__text">
              Use the arrows above the calendar, or <strong>Week</strong> to see seven days at once. Times are in {{ timeZone }}, where
              {{ org?.name ?? 'the organization' }} is.
            </p>
          </div>
        </li>

        <li class="step">
          <span class="step__number">3</span>
          <div class="step__body flex flex-col gap-x-8 gap-y-5 sm:flex-row">
            <div class="min-w-0 flex-1">
              <h3 class="type-title text-lg">
                Drag out the time
              </h3>
              <p
                v-if="touch"
                class="step__text"
              >
                Touch where it starts, in the facility's column, and <strong>hold for half a second</strong>. Then drag down to where it ends,
                and let go. A quick swipe scrolls the calendar instead, and a tap on its own doesn't pick anything.
              </p>
              <p
                v-else
                class="step__text"
              >
                Press where it starts, in the facility's column, <strong>keep the button down</strong>, and drag down to where it ends. A click
                on its own doesn't pick anything.
              </p>
              <p class="step__text">
                Can't drag? <strong>Book multiple</strong> lets you choose the times from a list instead.
              </p>
            </div>

            <div class="w-full max-w-64 shrink-0">
              <div class="flex">
                <Button
                  variant="secondary"
                  size="sm"
                  class="flex-1 aria-pressed:bg-ink aria-pressed:text-background"
                  :aria-pressed="!touch"
                  @click="showFor(false)"
                >
                  <Icon name="lucide:mouse" />
                  Mouse
                </Button>
                <Button
                  variant="secondary"
                  size="sm"
                  class="flex-1 border-s-0 aria-pressed:bg-ink aria-pressed:text-background"
                  :aria-pressed="touch"
                  @click="showFor(true)"
                >
                  <Icon name="lucide:smartphone" />
                  Touch screen
                </Button>
              </div>
              <BookingHelpDemo
                :key="`${touch}-${plays}`"
                :touch="touch"
                class="border-t-0"
              />
              <Button
                variant="link"
                size="sm"
                class="mt-2 motion-reduce:hidden"
                @click="plays++"
              >
                <Icon name="lucide:rotate-ccw" />
                Play it again
              </Button>
            </div>
          </div>
        </li>

        <li class="step">
          <span class="step__number">4</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Adjust it
            </h3>
            <p class="step__text">
              Drag the time to move it{{ touch ? ', after holding it for a moment' : '' }}. Drag the bar along its bottom to change when it ends.
              <strong>All day</strong> stretches it from midnight to midnight.
            </p>
          </div>
        </li>

        <li class="step">
          <span class="step__number">5</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Booking multiple slots? Add to list
            </h3>
            <p class="step__text">
              Click <strong>Add to list</strong> to save the time slot you picked and choose another. You can also use <strong>Book multiple</strong> to pick several facilities or dates at once. All slots are submitted together under the same event name and point of contact.
            </p>
          </div>
        </li>

        <li class="step">
          <span class="step__number">6</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Confirm
            </h3>
            <p class="step__text">
              Fill in the event name and point of contact, then click <strong>Confirm</strong>. If any slot clashes with an existing booking, remove it before confirming.
            </p>
          </div>
        </li>
      </ol>

      <section aria-labelledby="guide-afterwards">
        <h2
          id="guide-afterwards"
          class="type-title text-xl"
        >
          Once you've booked
        </h2>
        <ul class="mt-4 divide-y divide-border border-2 border-ink bg-card">
          <li
            v-for="item in afterwards"
            :key="item.title"
          >
            <NuxtLink
              :to="item.to"
              class="flex items-center gap-4 p-4 -outline-offset-2 hover:bg-accent sm:px-5"
            >
              <Icon
                :name="item.icon"
                class="size-5 shrink-0"
              />
              <span class="min-w-0 flex-1">
                <span class="block font-semibold">{{ item.title }}</span>
                <span class="mt-0.5 block text-sm text-muted-foreground">{{ item.description }}</span>
              </span>
              <Icon
                name="lucide:chevron-right"
                class="size-4 shrink-0"
              />
            </NuxtLink>
          </li>
        </ul>
      </section>

      <div class="flex flex-wrap items-center justify-between gap-4">
        <p class="text-sm text-muted-foreground">
          Ready to start? Take a guided walkthrough on the calendar.
        </p>
        <Button
          variant="outline"
          class="me-1"
          as-child
        >
          <NuxtLink :to="walkthrough">
            <Icon name="lucide:route" />
            Walk me through it
          </NuxtLink>
        </Button>
      </div>
    </div>
  </AppPage>
</template>

<style scoped>
.step {
  display: grid;
  grid-template-columns: 3.5rem minmax(0, 1fr);
}

/* Steps are done in this order, so each has its number in a column ruled off for it */
.step__number {
  border-inline-end: 2px solid var(--ink);
  padding-block: 1rem;
  text-align: center;
  font-size: 1.75rem;
  font-stretch: 120%;
  font-weight: 800;
  line-height: 1.5rem;
}

.step__body {
  padding: 1rem 1.25rem 1.25rem;
}

.step__text {
  margin-top: 0.375rem;
  max-width: 65ch;
  color: var(--muted-foreground);
  font-size: 0.875rem;
  line-height: 1.6;
}

.step__text strong {
  color: var(--foreground);
}

@media (max-width: 639px) {
  .step {
    grid-template-columns: 2.75rem minmax(0, 1fr);
  }

  .step__number {
    font-size: 1.375rem;
  }

  .step__body {
    padding-inline: 1rem;
  }
}
</style>
