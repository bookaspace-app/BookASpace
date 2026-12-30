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
  >
    <UPageCard
      title="Set up your organization"
      description="Things to finish before members can start booking."
      variant="subtle"
    >
      <ol class="space-y-3">
        <li
          v-for="step in steps"
          :key="step.id"
          class="flex items-start gap-3"
          :data-step="step.id"
          :data-done="step.done"
        >
          <Icon
            :name="step.done ? 'lucide:circle-check' : 'lucide:circle'"
            class="mt-0.5 size-5 shrink-0"
            :class="step.done ? 'text-success' : 'text-muted-foreground'"
          />
          <div class="min-w-0 flex-1">
            <p
              class="font-medium"
              :class="step.done ? 'text-muted-foreground line-through' : 'text-foreground'"
            >
              {{ step.title }}
            </p>
            <p class="text-sm text-muted-foreground">
              {{ step.description }}
            </p>
          </div>
          <UButton
            v-if="!step.done"
            :to="step.to"
            :label="step.action"
            size="sm"
            color="neutral"
            variant="subtle"
          />
        </li>
      </ol>

      <template #footer>
        <UButton
          label="Hide this"
          size="xs"
          color="neutral"
          variant="ghost"
          @click="hide"
        />
      </template>
    </UPageCard>
  </section>
</template>
