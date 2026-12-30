<script setup lang="ts">
import { describeSlot, type SlotClash } from '~/lib/slots'

const props = withDefaults(defineProps<{
  slots: Array<{ id?: string, facilityId: string, start: Date, end: Date }>
  /** The facilities, to say which is which */
  facilities: Array<{ id: string, name: string }>
  clashes?: Array<SlotClash | undefined>
  /** Errors from the API, by slot index */
  errors?: Record<number, string>
  /** Number of slots listed before these, so clash references line up */
  offset?: number
  removable?: boolean
  /** Say each as a headline, for when there is only the one */
  headline?: boolean
}>(), {
  clashes: () => [],
  errors: () => ({}),
  offset: 0,
  removable: false,
  headline: false,
})

const emit = defineEmits<{
  remove: [index: number]
}>()

const { df, tf, timeZone } = useTenantFormatter()

const names = computed(() => new Map(props.facilities.map(f => [f.id, f.name])))
const nameOf = (slot: { facilityId: string }) => names.value.get(slot.facilityId) ?? 'Unavailable facility'
const describe = (slot: { start: Date, end: Date }) => describeSlot(slot, df.value, tf.value, timeZone.value)

// Prefer what we know here, which names who holds the slot, over the API's message
function problem(index: number) {
  const clash = props.clashes[index]
  if (!clash) {
    return props.errors[index]
  }

  if (clash.kind === 'past') {
    return 'This time slot has already passed'
  }

  if (clash.kind === 'existing') {
    const who = [clash.booking.bookedBy?.displayName, clash.booking.title].filter(Boolean).join(' / ')
    return `Conflicts with ${who || 'an existing booking'}`
  }

  return clash.index < props.offset ? 'Conflicts with a slot already in your list' : `Conflicts with slot ${clash.index - props.offset + 1}`
}
</script>

<template>
  <ol class="divide-y divide-border">
    <li
      v-for="(slot, index) in slots"
      :key="slot.id ?? index"
      class="flex gap-3 data-clash:bg-destructive/8"
      :class="headline ? 'items-start p-4 sm:p-5' : 'items-center py-2 ps-3 pe-2'"
      :data-clash="!!problem(index) || undefined"
    >
      <!-- Numbered, as what a slot clashes with can be another of them -->
      <span
        v-if="!headline"
        class="w-5 shrink-0 text-sm font-bold tabular-nums"
      >{{ index + 1 }}</span>

      <div class="min-w-0 flex-1 text-sm">
        <div
          v-if="headline"
          class="space-y-2"
        >
          <p class="type-display text-3xl wrap-anywhere sm:text-4xl">
            {{ nameOf(slot) }}
          </p>
          <p class="type-title flex flex-wrap gap-x-4 text-xl tabular-nums">
            <span>{{ describe(slot).date }}</span>
            <span>{{ describe(slot).time }}</span>
          </p>
        </div>
        <div
          v-else
          class="flex flex-wrap gap-x-4"
        >
          <p class="w-full truncate font-semibold sm:w-44">
            {{ nameOf(slot) }}
          </p>
          <p class="flex flex-wrap gap-x-3 text-muted-foreground tabular-nums">
            <span>{{ describe(slot).date }}</span>
            <span>{{ describe(slot).time }}</span>
          </p>
        </div>
        <p
          v-if="problem(index)"
          class="flex items-start gap-1.5 font-semibold text-destructive"
          :class="headline ? 'mt-3' : 'mt-0.5'"
        >
          <Icon
            name="lucide:circle-alert"
            class="mt-0.5 size-4 shrink-0"
          />
          {{ problem(index) }}
        </p>
      </div>

      <Button
        v-if="removable"
        variant="ghost"
        size="icon-sm"
        :aria-label="`Remove ${nameOf(slot)}, ${describe(slot).date}`"
        @click="emit('remove', index)"
      >
        <Icon name="lucide:x" />
      </Button>
    </li>
  </ol>
</template>
