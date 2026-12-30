<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { useDeleteOrgFacilitiesById, useGetOrgFacilities, useGetOrgTeams, usePostOrgFacilities, usePutOrgFacilitiesById, type OrgFacilitiesFacilityResponse } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Facilities' })

type Facility = OrgFacilitiesFacilityResponse

const queryClient = useQueryClient()
const { slug, isAdmin } = useTenant()
const path = computed(() => ({ slug: slug.value }))

const { data: facilities, isPending, error } = useGetOrgFacilities({ path }, { query: { enabled: isAdmin } })
const { data: teams } = useGetOrgTeams({ path }, { query: { enabled: isAdmin } })

const teamItems = computed(() => [...(teams.value ?? [])].sort((a, b) => a.name.localeCompare(b.name)).map(u => ({ label: u.name, value: u.id })))
const teamName = (id: string) => teams.value?.find(u => u.id === id)?.name

const sections = computed(() => {
  const groups = new Map<string, Facility[]>()
  for (const facility of [...(facilities.value ?? [])].sort((a, b) => a.name.localeCompare(b.name))) {
    const group = facility.category?.trim() || 'Other'
    groups.set(group, [...(groups.get(group) ?? []), facility])
  }

  return [...groups].sort(([a], [b]) => (a === 'Other' ? 1 : b === 'Other' ? -1 : a.localeCompare(b))).map(([group, rows]) => ({ group, rows }))
})
const groupNames = computed(() => [...new Set((facilities.value ?? []).flatMap(f => (f.category?.trim() ? [f.category.trim()] : [])))])

function whoCanBook(facility: Facility) {
  if (facility.availableToAll) {
    return 'Everyone'
  }

  const names = facility.teamIds.flatMap(id => teamName(id) ?? [])
  return names.length ? names.join(', ') : 'Admins only'
}

const refresh = () => invalidateUnder(queryClient, slug.value, 'facilities')

// Adding and changing, in the same form
const { mutateAsync: create, isPending: creating } = usePostOrgFacilities()
const { mutateAsync: update, isPending: updating } = usePutOrgFacilitiesById()
const saving = computed(() => creating.value || updating.value)

const form = useTemplateRef('form')
const formProblem = ref<string>()
const editing = ref(false)
const editingId = ref<string>()
const state = reactive({ name: '', category: '', availableToAll: true, teamIds: [] as string[] })

function startAdd() {
  editingId.value = undefined
  formProblem.value = undefined
  Object.assign(state, { name: '', category: '', availableToAll: true, teamIds: [] })
  editing.value = true
}

function startEdit(facility: Facility) {
  editingId.value = facility.id
  formProblem.value = undefined
  Object.assign(state, { name: facility.name, category: facility.category ?? '', availableToAll: facility.availableToAll, teamIds: [...facility.teamIds] })
  editing.value = true
}

const fields = new Set(['name', 'category', 'availableToAll', 'teamIds'])

function closeForm() {
  editing.value = false
}

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []
  if (values.name.trim().length < 1 || values.name.trim().length > 100) {
    errors.push({ name: 'name', message: 'The name has to be between 1 and 100 characters.' })
  }

  if (values.category.trim().length > 100) {
    errors.push({ name: 'category', message: 'The category can be up to 100 characters.' })
  }

  return errors
}

async function submit() {
  formProblem.value = undefined
  const body = {
    name: state.name.trim(),
    category: state.category.trim() || null,
    availableToAll: state.availableToAll,
    // Kept apart from a facility that is for everyone, which the API doesn't take
    teamIds: state.availableToAll ? [] : state.teamIds,
  }
  try {
    if (editingId.value) {
      await update({ path: { ...path.value, id: editingId.value }, body })
    }
    else {
      await create({ path: path.value, body })
    }

    editing.value = false
    await refresh()
  }
  catch (e) {
    // What is about a field is shown by it, and what is not, such as there being as many facilities as there can be, in the form
    const problems = getFieldErrors(e)
    const onFields = problems.filter(p => fields.has(String(p.name)))
    if (onFields.length) {
      form.value?.setErrors(onFields)
    }

    if (onFields.length < problems.length || !problems.length) {
      formProblem.value = problems.find(p => !fields.has(String(p.name)))?.message ?? getErrorReasons(e)[0] ?? 'Something went wrong. Try again.'
    }
  }
}

// Deleting, which is only for a facility that nothing has been booked on
const { mutateAsync: remove, isPending: removing } = useDeleteOrgFacilitiesById()
const deleting = ref<Facility>()
const deletingOpen = computed({
  get: () => !!deleting.value,
  set: (open: boolean) => {
    if (!open) {
      deleting.value = undefined
    }
  },
})
const deleteProblem = ref<string>()
function askDelete(facility: Facility) {
  deleting.value = facility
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
      title="Facilities"
      :count="facilities?.length"
    >
      <template #actions>
        <Button @click="startAdd">
          <Icon name="lucide:plus" />
          Add
        </Button>
      </template>

      <div class="space-y-4">
        <p class="text-sm text-muted-foreground">
          Make facilities available to everyone or limit them to specific teams. Admins can always book any facility.
        </p>

        <Alert
          v-if="error"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>Couldn't load facilities</AlertTitle>
          <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Please try again in a moment.' }}</AlertDescription>
        </Alert>

        <div
          v-if="isPending"
          class="flex justify-center py-6"
        >
          <Spinner class="size-6" />
        </div>

        <Empty v-else-if="!sections.length && !error">
          <EmptyHeader>
            <EmptyMedia variant="icon">
              <Icon
                name="lucide:building-2"
                class="size-6"
              />
            </EmptyMedia>
            <EmptyTitle>There are no facilities yet</EmptyTitle>
            <EmptyDescription>Add a facility before anyone can book.</EmptyDescription>
          </EmptyHeader>
          <EmptyContent>
            <Button
              variant="outline"
              @click="startAdd"
            >
              <Icon name="lucide:plus" />
              Add the first
            </Button>
          </EmptyContent>
        </Empty>

        <div
          v-if="sections.length"
          class="divide-y divide-ink border-2 border-ink bg-card"
        >
          <section
            v-for="section in sections"
            :key="section.group"
          >
            <h2 class="border-b border-border bg-muted px-4 py-1 text-sm font-bold">
              {{ section.group }}
            </h2>
            <ul class="divide-y divide-border">
              <li
                v-for="facility in section.rows"
                :key="facility.id"
                class="flex items-center gap-2 px-4 py-1"
              >
                <div class="min-w-0 flex-1 lg:flex lg:items-center lg:gap-6">
                  <p class="truncate font-semibold lg:w-80 lg:shrink-0">
                    {{ facility.name }}
                  </p>
                  <p class="text-sm text-muted-foreground">
                    Bookable by: {{ whoCanBook(facility) }}
                  </p>
                </div>
                <Button
                  size="icon"
                  variant="ghost"
                  :aria-label="`Change ${facility.name}`"
                  @click="startEdit(facility)"
                >
                  <Icon name="lucide:pencil" />
                </Button>
                <Button
                  size="icon"
                  variant="ghost"
                  class="text-destructive"
                  :aria-label="`Delete ${facility.name}`"
                  @click="askDelete(facility)"
                >
                  <Icon name="lucide:trash-2" />
                </Button>
              </li>
            </ul>
          </section>
        </div>
      </div>
    </AppPage>

    <Dialog v-model:open="editing">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{{ editingId ? 'Edit facility' : 'Add facility' }}</DialogTitle>
          <DialogDescription class="sr-only">
            Its name, the category it is listed under, and who can book it.
          </DialogDescription>
        </DialogHeader>

        <AppForm
          ref="form"
          :state="state"
          :validate="validate"
          class="space-y-5"
          @submit="submit"
        >
          <Alert
            v-if="formProblem"
            variant="destructive"
          >
            <Icon name="lucide:circle-alert" />
            <AlertDescription>{{ formProblem }}</AlertDescription>
          </Alert>

          <AppField
            v-slot="{ control }"
            label="Name"
            name="name"
            required
          >
            <Input
              v-bind="control"
              v-model="state.name"
              placeholder="Multi-purpose hall"
            />
          </AppField>

          <AppField
            v-slot="{ control }"
            label="Category"
            name="category"
            description="Heading or section, like 'Indoor' or 'Outdoor'. Defaults to 'Other' if left blank."
          >
            <Input
              v-bind="control"
              v-model="state.category"
              list="facility-groups"
              placeholder="Indoor"
            />
            <datalist id="facility-groups">
              <option
                v-for="group in groupNames"
                :key="group"
                :value="group"
              />
            </datalist>
          </AppField>

          <AppSwitchField
            v-model="state.availableToAll"
            label="Everyone can book it"
            description="When turned off, only selected teams can book. Admins can always book."
          />

          <AppField
            v-if="!state.availableToAll"
            v-slot="{ control }"
            label="Teams that can book it"
            name="teamIds"
            :description="teamItems.length ? undefined : 'There are no teams yet, so only admins can book it. Add teams first if you want other members to book.'"
          >
            <AppPicker
              v-bind="control"
              v-model="state.teamIds"
              :items="teamItems"
              multiple
              placeholder="No team"
            />
          </AppField>

          <DialogFooter>
            <Button
              type="submit"
              :loading="saving"
            >
              {{ editingId ? 'Save' : 'Add' }}
            </Button>
            <Button
              variant="ghost"
              @click="closeForm"
            >
              Cancel
            </Button>
          </DialogFooter>
        </AppForm>
      </DialogContent>
    </Dialog>

    <Dialog v-model:open="deletingOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Delete {{ deleting?.name ?? 'facility' }}?</DialogTitle>
          <DialogDescription>Facilities with bookings cannot be deleted. Cancel any bookings first.</DialogDescription>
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
