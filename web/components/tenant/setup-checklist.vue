<script setup lang="ts">
import { useGetOrgFacilities, useGetOrgInvites, useGetOrgMembers, useGetOrgTeams } from '~/api'

// What an admin does with an organization that has just been made, in the order it is done in. It goes when it has been done, or when
// they say they don't want it: they may have their own way of setting it up.
const { slug, path, isAdmin } = useTenant()
const dismissed = useLocalStorage(computed(() => `bookaspace:setup-hidden:${slug.value}`), false)
const wanted = computed(() => isAdmin.value && !dismissed.value)

const apiPath = computed(() => ({ slug: slug.value }))
const options = { query: { enabled: wanted } }
const { data: facilities } = useGetOrgFacilities({ path: apiPath }, options)
const { data: teams } = useGetOrgTeams({ path: apiPath }, options)
const { data: invites } = useGetOrgInvites({ path: apiPath }, options)
const { data: members } = useGetOrgMembers({ path: apiPath, query: { includeRemoved: false } }, options)

const loaded = computed(() => !!facilities.value && !!teams.value && !!invites.value && !!members.value)
const steps = computed(() => [
  {
    id: 'facilities',
    title: 'Add facilities',
    description: 'Add rooms, courts, halls, or fields. Each facility can be made public or restricted to specific teams.',
    done: (facilities.value?.length ?? 0) > 0,
    to: path('admin', 'facilities'),
    action: 'Add facilities',
  },
  {
    id: 'teams',
    title: 'Add your teams',
    description: 'Optional. Group members into teams or departments so you can limit facility access by team.',
    done: (teams.value?.length ?? 0) > 0,
    to: path('admin', 'teams'),
    action: 'Add teams',
    optional: true,
  },
  {
    id: 'people',
    title: 'Invite people',
    description: 'Share an invite link with your members or add them by phone number.',
    done: (invites.value?.length ?? 0) > 0 || (members.value?.length ?? 0) > 1,
    to: path('admin', 'invites'),
    action: 'Make a link',
  },
])

// Teams are optional, so an organization without them is set up
const finished = computed(() => steps.value.every(step => step.done || step.optional))
const shown = computed(() => wanted.value && loaded.value && !finished.value)

function hide() {
  dismissed.value = true
}
</script>

<template>
  <section
    v-if="shown"
    aria-label="Set up your organization"
    data-testid="setup-checklist"
    class="bleed -mb-4 border-b-2 border-ink"
  >
    <div class="flex items-start justify-between gap-3 bg-muted px-(--gutter) py-3">
      <div>
        <h2 class="type-title text-lg">
          Set up your organization
        </h2>
        <p class="mt-1 text-sm text-muted-foreground">
          Things to finish before members can start booking.
        </p>
      </div>
      <Button
        variant="ghost"
        size="sm"
        class="-me-2 -mt-1"
        @click="hide"
      >
        Hide this
      </Button>
    </div>

    <ol class="divide-y divide-border">
      <li
        v-for="step in steps"
        :key="step.id"
        class="flex flex-wrap items-center gap-x-4 gap-y-3 px-(--gutter) py-3 sm:flex-nowrap"
        :data-step="step.id"
        :data-done="step.done"
      >
        <Icon
          :name="step.done ? 'lucide:check' : 'lucide:square'"
          class="size-5 shrink-0 self-start"
          :class="step.done ? 'text-success' : 'text-muted-foreground'"
        />
        <div class="min-w-0 flex-1 max-sm:basis-[calc(100%-2.5rem)]">
          <p
            class="font-semibold"
            :class="step.done && 'text-muted-foreground line-through'"
          >
            {{ step.title }}<span
              v-if="step.done"
              class="sr-only"
            > (done)</span>
          </p>
          <p class="mt-0.5 text-sm text-muted-foreground">
            {{ step.description }}
          </p>
        </div>
        <Button
          v-if="!step.done"
          variant="secondary"
          size="sm"
          class="max-sm:ms-10"
          as-child
        >
          <NuxtLink :to="step.to">{{ step.action }}</NuxtLink>
        </Button>
      </li>
    </ol>
  </section>
</template>
