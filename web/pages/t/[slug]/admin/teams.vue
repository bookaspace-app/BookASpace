<script setup lang="ts">
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { useDeleteOrgTeamsById, useGetOrgTeams, usePostOrgTeams, usePutOrgTeamsById, type OrgTeamsTeamResponse } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Teams' })

type Team = OrgTeamsTeamResponse

const queryClient = useQueryClient()
const { slug, isAdmin } = useTenant()
const pages = useTenantPages()
const path = computed(() => ({ slug: slug.value }))

const { data: teams, isPending, error } = useGetOrgTeams({ path }, { query: { enabled: isAdmin } })
const sorted = computed(() => [...(teams.value ?? [])].sort((a, b) => a.name.localeCompare(b.name)))

const refresh = () => invalidateUnder(queryClient, slug.value, 'teams', 'facilities', 'members')
const nameProblem = (name: string) => (name.trim().length < 1 || name.trim().length > 100 ? 'The name has to be between 1 and 100 characters.' : undefined)

// Adding
const { mutateAsync: create, isPending: creating } = usePostOrgTeams()
const newName = ref('')
const newProblem = ref<string>()
async function add() {
  newProblem.value = nameProblem(newName.value)
  if (newProblem.value) {
    return
  }

  try {
    await create({ path: path.value, body: { name: newName.value.trim() } })
    newName.value = ''
    await refresh()
  }
  catch (e) {
    newProblem.value = getFieldErrors(e)[0]?.message ?? getErrorReasons(e)[0] ?? 'Couldn\'t add it. Try again.'
  }
}

// Renaming, one at a time
const { mutateAsync: update, isPending: renaming } = usePutOrgTeamsById()
const renamingId = ref<string>()
const renameTo = ref('')
const renameProblem = ref<string>()
const vFocus = { mounted: (el: HTMLElement) => el.focus() }
function startRename(team: Team) {
  renamingId.value = team.id
  renameTo.value = team.name
  renameProblem.value = undefined
}
async function rename() {
  if (!renamingId.value) {
    return
  }

  renameProblem.value = nameProblem(renameTo.value)
  if (renameProblem.value) {
    return
  }

  try {
    await update({ path: { ...path.value, id: renamingId.value }, body: { name: renameTo.value.trim() } })
    stopRename()
    await refresh()
  }
  catch (e) {
    renameProblem.value = getFieldErrors(e)[0]?.message ?? getErrorReasons(e)[0] ?? 'Couldn\'t rename it. Try again.'
  }
}

function stopRename() {
  focusNext(`#rename-${renamingId.value}`)
  renamingId.value = undefined
}

// Deleting, which is only for a team that nothing refers to
const { mutateAsync: remove, isPending: removing } = useDeleteOrgTeamsById()
const deleting = ref<Team>()
const deletingOpen = computed({
  get: () => !!deleting.value,
  set: (open: boolean) => {
    if (!open) {
      deleting.value = undefined
    }
  },
})
const deleteProblem = ref<string>()
function askDelete(team: Team) {
  deleting.value = team
  deleteProblem.value = undefined
}
async function confirmDelete() {
  if (!deleting.value) {
    return
  }

  try {
    await remove({ path: { ...path.value, id: deleting.value.id }, body: undefined })
    toast.success(`${deleting.value.name} deleted`)
    deleting.value = undefined
    await refresh()
  }
  catch (e) {
    deleteProblem.value = getErrorReasons(e)[0] ?? 'Couldn\'t delete it. Try again.'
  }
}
</script>

<template>
  <TenantAdminGate>
    <AppPage
      :tabs="pages.people.value"
      :count="teams?.length"
    >
      <div class="space-y-4">
        <p class="max-w-3xl text-sm text-muted-foreground">
          Group members into teams or departments. Teams let you restrict facility access, and members in the same team can cancel each other's bookings.
        </p>

        <Alert
          v-if="error"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>Couldn't load teams</AlertTitle>
          <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Please try again in a moment.' }}</AlertDescription>
        </Alert>

        <!-- The list, with the next one written in at the top of it -->
        <div class="bleed">
          <form
            class="flex items-start gap-3 border-y border-border bg-muted px-(--gutter) py-3"
            @submit.prevent="add"
          >
            <AppField
              v-slot="{ control }"
              label="Name of the new team"
              :error="newProblem"
              class="max-w-md flex-1"
            >
              <Input
                v-bind="control"
                v-model="newName"
                placeholder="Design team"
                @update:model-value="newProblem = undefined"
              />
            </AppField>
            <!-- Down by the label, to be level with the input whether or not there is something wrong under it -->
            <Button
              type="submit"
              class="mt-7"
              :loading="creating"
            >
              <Icon name="lucide:plus" />
              Add
            </Button>
          </form>

          <div
            v-if="isPending"
            class="flex justify-center py-6"
          >
            <Spinner class="size-6" />
          </div>

          <Empty
            v-else-if="!sorted.length"
          >
            <EmptyHeader>
              <EmptyMedia variant="icon">
                <Icon name="lucide:users" />
              </EmptyMedia>
              <EmptyTitle>{{ error ? 'They can\'t be shown now' : 'No teams yet' }}</EmptyTitle>
              <EmptyDescription v-if="!error">
                You don't need them unless you want to restrict facilities to specific groups.
              </EmptyDescription>
            </EmptyHeader>
          </Empty>

          <ul
            v-else
            class="divide-y divide-border border-b border-border"
          >
            <li
              v-for="team in sorted"
              :key="team.id"
              class="flex items-start gap-2 px-(--gutter) py-1.5"
            >
              <form
                v-if="renamingId === team.id"
                class="flex min-w-0 flex-1 flex-wrap items-start gap-3 pe-1 pb-1"
                @submit.prevent="rename"
                @keydown.esc="stopRename"
              >
                <AppField
                  v-slot="{ control }"
                  :error="renameProblem"
                  class="min-w-48 flex-1"
                >
                  <Input
                    v-bind="control"
                    v-model="renameTo"
                    v-focus
                    aria-label="New name"
                    @update:model-value="renameProblem = undefined"
                  />
                </AppField>
                <div class="flex gap-2">
                  <Button
                    type="submit"
                    variant="outline"
                    :loading="renaming"
                  >
                    Save
                  </Button>
                  <Button
                    variant="ghost"
                    @click="stopRename"
                  >
                    Cancel
                  </Button>
                </div>
              </form>

              <template v-else>
                <span class="min-w-0 flex-1 self-center font-medium wrap-break-word">{{ team.name }}</span>
                <Button
                  :id="`rename-${team.id}`"
                  size="icon"
                  variant="ghost"
                  :aria-label="`Rename ${team.name}`"
                  @click="startRename(team)"
                >
                  <Icon name="lucide:pencil" />
                </Button>
                <Button
                  size="icon"
                  variant="ghost"
                  class="text-destructive"
                  :aria-label="`Delete ${team.name}`"
                  @click="askDelete(team)"
                >
                  <Icon name="lucide:trash-2" />
                </Button>
              </template>
            </li>
          </ul>
        </div>
      </div>
    </AppPage>

    <Dialog v-model:open="deletingOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Delete {{ deleting?.name ?? 'team' }}?</DialogTitle>
          <DialogDescription>You can only delete an empty team. Move its members and bookings elsewhere first.</DialogDescription>
        </DialogHeader>

        <Alert
          v-if="deleteProblem"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertDescription>{{ deleteProblem }}</AlertDescription>
        </Alert>

        <DialogFooter>
          <Button
            variant="destructive"
            :loading="removing"
            @click="confirmDelete"
          >
            Delete
          </Button>
          <Button
            variant="ghost"
            @click="deleting = undefined"
          >
            Keep it
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </TenantAdminGate>
</template>
