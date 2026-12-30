<script setup lang="ts">
import { assistantsFor } from '~/lib/ai-assistants'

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
    title: 'Timeline',
    description: 'Every facility on one page. Scroll sideways to any day, and press a free time to book it.',
    icon: 'lucide:chart-gantt',
    to: path(),
  },
  {
    title: 'List',
    description: 'Upcoming bookings, day by day. Use "Only mine" to see yours, and "Past" to see earlier ones.',
    icon: 'lucide:calendar-days',
    to: path('list'),
  },
  {
    title: 'Edit or cancel',
    description: 'Open a booking from the timeline, the list or the calendar. You can edit or cancel your own and your team\'s.',
    icon: 'lucide:pencil',
    to: path(),
  },
  {
    title: 'Telegram',
    description: 'Connect Telegram on your account page to receive booking notifications.',
    icon: 'simple-icons:telegram',
    to: '/account',
  },
])

// Somebody who is signed in doesn't see the home page, which says this too
const { mcpUrl } = useRuntimeConfig().public
const assistants = mcpUrl ? assistantsFor(mcpUrl) : []

// How many times the drawing of a drag has been asked for again
const plays = ref(0)
</script>

<template>
  <AppPage title="How to book">
    <div class="w-full max-w-3xl space-y-10 pb-2">
      <section>
        <p class="max-w-prose text-lg text-pretty">
          To book a facility{{ org ? ` at ${org.name}` : '' }}, pick a time on the calendar, add the details and confirm. Nothing is booked until you confirm, so you can try it out first.
        </p>
        <div class="mt-5 flex flex-wrap gap-4">
          <Button as-child>
            <NuxtLink :to="walkthrough">
              <Icon name="lucide:route" />
              Take the tour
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
        class="divide-y divide-border border-y border-border"
        aria-label="How to book"
      >
        <li class="step">
          <span class="step__number">1</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Choose a facility type
            </h3>
            <p class="step__text">
              Press <strong>Book a space</strong>, then choose a type at the top. Each facility of that type has its own column on the calendar.
            </p>
          </div>
        </li>

        <li class="step">
          <span class="step__number">2</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Choose a day
            </h3>
            <p class="step__text">
              Use the arrows above the calendar to change the day, or press <strong>Week</strong> to see seven days. All times are in
              {{ timeZone }}, the time zone of {{ org?.name ?? 'your organization' }}.
            </p>
          </div>
        </li>

        <li class="step">
          <span class="step__number">3</span>
          <div class="step__body flex flex-col gap-x-8 gap-y-5 sm:flex-row">
            <div class="min-w-0 flex-1">
              <h3 class="type-title text-lg">
                Drag to pick a time
              </h3>
              <p
                v-if="touch"
                class="step__text"
              >
                In a facility's column, touch the start time and <strong>hold for half a second</strong>. Then drag down to the end time and let
                go. A quick swipe scrolls the calendar, and a tap doesn't pick a time.
              </p>
              <p
                v-else
                class="step__text"
              >
                In a facility's column, press on the start time, <strong>keep the button down</strong>, and drag down to the end time. A click
                doesn't pick a time.
              </p>
              <p class="step__text">
                To choose times from a list instead, use <strong>Book multiple</strong>.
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
                Play again
              </Button>
            </div>
          </div>
        </li>

        <li class="step">
          <span class="step__number">4</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Adjust the time
            </h3>
            <p class="step__text">
              {{ touch ? 'Hold your pick for a moment, then drag to move it.' : 'Drag your pick to move it.' }} Drag the bar at the bottom to change the end time.
              <strong>All day</strong> extends it from midnight to midnight.
            </p>
          </div>
        </li>

        <li class="step">
          <span class="step__number">5</span>
          <div class="step__body">
            <h3 class="type-title text-lg">
              Add more slots if you need them
            </h3>
            <p class="step__text">
              Press <strong>Add to list</strong> to save your pick and choose another. To pick several facilities or days at once, use <strong>Book multiple</strong>. All the slots are booked together with one title and one point of contact.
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
              Enter a title and a point of contact, then press <strong>Confirm</strong>. If a slot conflicts with an existing booking, remove it first.
            </p>
          </div>
        </li>
      </ol>

      <section aria-labelledby="guide-afterwards">
        <h2
          id="guide-afterwards"
          class="type-title text-xl"
        >
          After you book
        </h2>
        <ul class="mt-3 -mx-(--gutter) divide-y divide-border border-y border-border">
          <li
            v-for="item in afterwards"
            :key="item.title"
          >
            <NuxtLink
              :to="item.to"
              class="flex items-center gap-4 px-(--gutter) py-3 -outline-offset-2 hover:bg-accent"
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

      <section
        v-if="mcpUrl"
        aria-labelledby="guide-assistant"
      >
        <h2
          id="guide-assistant"
          class="type-title text-xl"
        >
          Book from an AI assistant
        </h2>
        <p class="mt-1.5 max-w-prose text-sm text-pretty text-muted-foreground">
          Connect your assistant to your account, then ask it what is free, or to make, change or cancel a booking. It can only do what you can do yourself. Check what it is about to do before you approve it.
        </p>
        <Accordion
          type="single"
          collapsible
          class="mt-3 border-t border-border"
        >
          <AccordionItem
            v-for="assistant in assistants"
            :key="assistant.name"
            :value="assistant.name"
            class="border-b border-border"
          >
            <AccordionTrigger class="py-3 font-semibold hover:underline hover:decoration-primary hover:decoration-2 hover:underline-offset-4">
              {{ assistant.name }}
            </AccordionTrigger>
            <AccordionContent class="max-w-prose text-muted-foreground">
              <AssistantSteps
                :steps="assistant.steps"
                :note="assistant.note"
              />
            </AccordionContent>
          </AccordionItem>
        </Accordion>
      </section>

      <div class="flex flex-wrap items-center justify-between gap-4">
        <p class="text-sm text-muted-foreground">
          The tour shows you each step on the calendar.
        </p>
        <Button
          variant="outline"
          class="me-1"
          as-child
        >
          <NuxtLink :to="walkthrough">
            <Icon name="lucide:route" />
            Take the tour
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

/* Steps are done in this order, so each has its number in a column of its own */
.step__number {
  padding-block: 1rem;
  font-size: 1.75rem;
  font-stretch: 120%;
  font-weight: 800;
  line-height: 1.5rem;
}

.step__body {
  padding-block: 1rem 1.25rem;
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
}
</style>
