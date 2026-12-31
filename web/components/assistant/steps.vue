<script setup lang="ts">
import type { AssistantStep } from '~/lib/ai-assistants'

// How to connect one AI assistant (lib/ai-assistants.ts), with what there is to paste a press away
defineProps<{
  steps: AssistantStep[]
  note?: string
}>()
</script>

<template>
  <div>
    <ol class="list-decimal space-y-2 ps-5">
      <li
        v-for="step in steps"
        :key="step.text"
      >
        {{ step.text }}
        <AssistantCode
          v-if="step.code"
          :code="step.code"
          class="mt-2"
        />
      </li>
    </ol>
    <p
      v-if="note"
      class="mt-3"
    >
      {{ note }}
    </p>
  </div>
</template>
