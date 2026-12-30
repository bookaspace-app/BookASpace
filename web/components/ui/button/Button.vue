<script setup lang="ts">
import type { PrimitiveProps } from 'reka-ui'
import type { HTMLAttributes } from 'vue'
import type { ButtonVariants } from '.'
import { cn } from 'cn'
import { Primitive } from 'reka-ui'
import { Spinner } from '~/components/ui/spinner'
import { buttonVariants } from '.'

interface Props extends PrimitiveProps {
  variant?: ButtonVariants['variant']
  size?: ButtonVariants['size']
  /** What it does is being done: it can't be pressed again, and a spinner takes the place of its icon */
  loading?: boolean
  disabled?: boolean
  class?: HTMLAttributes['class']
}

const props = withDefaults(defineProps<Props>(), {
  as: 'button',
})

// While it is loading it is still there for the keyboard, which would be back at the top of the page if it were disabled
function onClick(event: Event) {
  if (props.loading) {
    event.preventDefault()
    event.stopImmediatePropagation()
  }
}
</script>

<template>
  <!-- `as-child` hands everything to the one thing in the slot, so there can't be a spinner beside it: a link has nothing to wait for -->
  <Primitive
    v-if="asChild"
    data-slot="button"
    :data-variant="variant"
    :data-size="size"
    as-child
    :class="cn(buttonVariants({ variant, size }), props.class)"
  >
    <slot />
  </Primitive>
  <Primitive
    v-else
    data-slot="button"
    :data-variant="variant"
    :data-size="size"
    :data-loading="loading || undefined"
    :as="as"
    :type="as === 'button' ? 'button' : undefined"
    :disabled="(disabled && !loading) || undefined"
    :aria-disabled="loading || undefined"
    :aria-busy="loading || undefined"
    :class="cn(buttonVariants({ variant, size }), loading && 'cursor-progress', loading && '[&>svg:not([role=status]),&>.iconify]:hidden', props.class)"
    @click.capture="onClick"
  >
    <Spinner v-if="loading" />
    <slot />
  </Primitive>
</template>
