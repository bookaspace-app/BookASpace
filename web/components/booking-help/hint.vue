<script setup lang="ts">
import type { BookingHint } from '~/composables/booking-help'

// Help offered on the booking page to somebody who looks stuck picking a time (see useBookingStruggle): how it is done, a way to be shown on
// the calendar itself, and a way to choose the times from a list instead, for whoever can't drag.
const props = defineProps<{
  hint: BookingHint
  touch: boolean
}>()

const emit = defineEmits<{
  tour: []
  list: []
  close: []
}>()

const titles: Record<BookingHint, string> = {
  tap: 'Picking a time?',
  hold: 'Almost there',
  drag: 'Nothing was picked',
  idle: 'Need a hand?',
}
</script>

<template>
  <section
    role="status"
    aria-live="polite"
    aria-labelledby="booking-hint-title"
    data-testid="booking-hint"
    class="stacked pointer-events-auto flex w-full max-w-md gap-3 bg-popover p-3 text-popover-foreground"
  >
    <div class="relative hidden w-18 shrink-0 overflow-hidden border-2 border-ink bg-card min-[400px]:block">
      <div class="absolute inset-x-3 top-3 bottom-8">
        <BookingHelpGesture :touch="props.touch" />
      </div>
    </div>

    <div class="min-w-0 flex-1">
      <div class="flex items-start justify-between gap-2">
        <h2
          id="booking-hint-title"
          class="type-title pt-1"
        >
          {{ titles[props.hint] }}
        </h2>
        <Button
          variant="ghost"
          size="icon-sm"
          aria-label="Close"
          @click="emit('close')"
        >
          <Icon name="lucide:x" />
        </Button>
      </div>
      <p class="mt-1 text-sm">
        {{ bookingHintText(props.hint, props.touch) }}
      </p>
      <div class="mt-3 mb-1 flex flex-wrap gap-2.5">
        <Button
          size="sm"
          @click="emit('tour')"
        >
          <Icon name="lucide:play" />
          Show me
        </Button>
        <Button
          variant="outline"
          size="sm"
          @click="emit('list')"
        >
          <Icon name="lucide:list" />
          Pick times from a list
        </Button>
      </div>
    </div>
  </section>
</template>
