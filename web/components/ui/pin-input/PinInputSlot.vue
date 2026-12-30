<script setup lang="ts">
import type { PinInputInputProps } from 'reka-ui'
import type { HTMLAttributes } from 'vue'
import { reactiveOmit } from '@vueuse/core'
import { cn } from 'cn'
import { PinInputInput, useForwardProps } from 'reka-ui'

const props = defineProps<PinInputInputProps & { class?: HTMLAttributes['class'] }>()

const delegatedProps = reactiveOmit(props, 'class')

const forwardedProps = useForwardProps(delegatedProps)
</script>

<template>
  <PinInputInput
    data-slot="pin-input-slot"
    v-bind="forwardedProps"
    :class="cn('border-input aria-invalid:border-destructive focus:aria-invalid:border-destructive relative flex h-12 w-11 items-center justify-center border-y-2 border-r-2 bg-card text-lg font-semibold tabular-nums transition-all text-center first:border-l-2 focus:z-10 ', props.class)"
  />
</template>
