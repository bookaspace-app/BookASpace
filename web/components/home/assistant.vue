<script setup lang="ts">
// That it can be used from an AI assistant, with a picture of what that is like, drawn with HTML. How to connect one is in the questions further down.
defineEmits<{ connect: [] }>()

const assistants = [
  { name: 'Claude', icon: 'simple-icons:claude' },
  { name: 'ChatGPT', icon: 'simple-icons:openai' },
  { name: 'VS Code', icon: 'simple-icons:visualstudiocode' },
]

const conversation = [
  { mine: true, text: 'Is a badminton court free on Thursday evening?' },
  { mine: false, text: 'Court 2 is free from 18:00 to 21:00. Do you want me to book it?' },
  { mine: true, text: 'Yes, 19:00 to 20:00 for team training.' },
  { mine: false, text: 'Booked: Court 2, Thursday, 19:00 to 20:00, "Team training".' },
]
</script>

<template>
  <div class="grid border-2 border-ink bg-card lg:grid-cols-2">
    <div class="flex flex-col items-start p-5 sm:p-7">
      <h3 class="type-title flex flex-wrap items-center gap-x-3 gap-y-1 text-xl">
        Book from your AI assistant
        <Badge variant="secondary">
          New
        </Badge>
      </h3>
      <p class="mt-3 max-w-lg text-pretty">
        Connect Claude, ChatGPT or another assistant to your account, then ask it what is free. It can make, change and cancel bookings for you, and can only do what you can do yourself.
      </p>
      <ul
        class="mt-4 mb-6 flex flex-wrap gap-x-5 gap-y-2"
        aria-label="Assistants you can connect"
      >
        <li
          v-for="assistant in assistants"
          :key="assistant.name"
          class="flex items-center gap-2 font-semibold"
        >
          <Icon
            :name="assistant.icon"
            class="size-5 shrink-0"
          />
          {{ assistant.name }}
        </li>
      </ul>
      <Button
        variant="outline"
        class="mt-auto"
        as-child
      >
        <NuxtLink
          to="/#faq-ai"
          @click="$emit('connect')"
        >
          See how to connect it
        </NuxtLink>
      </Button>
    </div>

    <div
      class="flex flex-col justify-center gap-3 border-ink bg-muted p-5 text-sm max-lg:border-t-2 sm:p-7 lg:border-l-2"
      role="img"
      aria-label="A conversation with an AI assistant: asked for a badminton court on Thursday evening, it finds a free one and books it"
    >
      <p
        v-for="message in conversation"
        :key="message.text"
        class="max-w-[85%] px-3.5 py-2.5 text-pretty"
        :class="message.mine ? 'self-end bg-ink text-background' : 'self-start border border-border bg-card'"
      >
        {{ message.text }}
      </p>
    </div>
  </div>
</template>
