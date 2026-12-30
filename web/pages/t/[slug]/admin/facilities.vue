<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { useQueryClient } from '@tanstack/vue-query'
import { useDeleteOrgFacilitiesById, useGetOrgFacilities, useGetOrgTeams, usePostOrgFacilities, usePutOrgFacilitiesById, type OrgFacilitiesFacilityResponse } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Facilities' })

type Facility = OrgFacilitiesFacilityResponse

const queryClient = useQueryClient()
const toast = useToast()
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
    toast.add({ title: `${deleting.value.name} deleted`, color: 'success' })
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
    <UDashboardPanel id="facilities">
      <template #header>
        <AppNavbar title="Facilities">
          <template #trailing>
            <UBadge
              v-if="facilities"
              :label="facilities.length"
              variant="subtle"
            />
          </template>

          <template #right>
            <UButton
              icon="lucide:plus"
              label="Add"
              @click="startAdd"
            />
          </template>
        </AppNavbar>
      </template>

      <template #body>
        <div class="max-w-3xl space-y-6">
          <p class="text-sm text-muted-foreground">
            Make facilities available to everyone or limit them to specific teams. Admins can always book any facility.
          </p>

          <UAlert
            v-if="error"
            title="Couldn't load facilities"
            :description="getErrorReasons(error)[0] ?? 'Please try again in a moment.'"
            color="error"
            variant="subtle"
            icon="lucide:circle-alert"
          />

          <div
            v-if="isPending"
            class="flex justify-center py-6 text-muted-foreground"
          >
            <Icon
              name="lucide:loader-circle"
              class="size-6 animate-spin"
            />
          </div>

          <div
            v-else-if="!sections.length && !error"
            class="flex flex-col items-center gap-3 py-6 text-center text-muted-foreground"
          >
            <Icon
              name="lucide:building-2"
              class="size-8"
            />
            <p>Add a facility before anyone can book.</p>
            <UButton
              label="Add the first"
              icon="lucide:plus"
              @click="startAdd"
            />
          </div>

          <section
            v-for="section in sections"
            :key="section.group"
            class="space-y-2"
          >
            <h2 class="text-xs font-semibold uppercase tracking-wide text-muted-foreground">
              {{ section.group }}
            </h2>
            <ul class="divide-y divide-border border border-border">
              <li
                v-for="facility in section.rows"
                :key="facility.id"
                class="flex items-center gap-2 p-3"
              >
                <div class="min-w-0 flex-1">
                  <p class="truncate font-medium text-foreground">
                    {{ facility.name }}
                  </p>
                  <p class="truncate text-sm text-muted-foreground">
                    Bookable by: {{ whoCanBook(facility) }}
                  </p>
                </div>
                <UButton
                  type="button"
                  icon="lucide:pencil"
                  color="neutral"
                  variant="ghost"
                  :aria-label="`Change ${facility.name}`"
                  @click="startEdit(facility)"
                />
                <UButton
                  type="button"
                  icon="lucide:trash-2"
                  color="error"
                  variant="ghost"
                  :aria-label="`Delete ${facility.name}`"
                  @click="askDelete(facility)"
                />
              </li>
            </ul>
          </section>
        </div>

        <UModal
          v-model:open="editing"
          :title="editingId ? 'Edit facility' : 'Add facility'"
        >
          <template #body>
            <UForm
              ref="form"
              :state="state"
              :validate="validate"
              class="space-y-4"
              @submit="submit"
            >
              <UAlert
                v-if="formProblem"
                :description="formProblem"
                color="error"
                variant="subtle"
                icon="lucide:circle-alert"
              />

              <UFormField
                label="Name"
                name="name"
                required
              >
                <UInput
                  v-model="state.name"
                  class="w-full"
                  placeholder="Multi-purpose hall"
                />
              </UFormField>

              <UFormField
                label="Category"
                name="category"
                description="Heading or section, like 'Indoor' or 'Outdoor'. Defaults to 'Other' if left blank."
              >
                <UInput
                  v-model="state.category"
                  class="w-full"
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
              </UFormField>

              <UFormField
                name="availableToAll"
                label="Everyone can book it"
                description="When turned off, only selected teams can book. Admins can always book."
              >
                <USwitch
                  v-model="state.availableToAll"
                  aria-label="Everyone can book it"
                />
              </UFormField>

              <UFormField
                v-if="!state.availableToAll"
                label="Teams that can book it"
                name="teamIds"
                :description="teamItems.length ? undefined : 'There are no teams yet, so only admins can book it. Add teams first if you want other members to book.'"
              >
                <USelectMenu
                  v-model="state.teamIds"
                  :items="teamItems"
                  value-key="value"
                  multiple
                  class="w-full"
                  placeholder="No team"
                  aria-label="Teams that can book it"
                />
              </UFormField>

              <div class="flex gap-2">
                <UButton
                  type="submit"
                  :label="editingId ? 'Save' : 'Add'"
                  :loading="saving"
                />
                <UButton
                  type="button"
                  label="Cancel"
                  color="neutral"
                  variant="ghost"
                  @click="closeForm"
                />
              </div>
            </UForm>
          </template>
        </UModal>

        <UModal
          v-model:open="deletingOpen"
          :title="`Delete ${deleting?.name ?? 'facility'}?`"
          description="Facilities with bookings cannot be deleted. Cancel any bookings first."
        >
          <template #body>
            <UAlert
              v-if="deleteProblem"
              :description="deleteProblem"
              color="error"
              variant="subtle"
              icon="lucide:circle-alert"
            />
          </template>
          <template #footer>
            <div class="flex gap-2">
              <UButton
                label="Delete"
                color="error"
                :loading="removing"
                @click="confirmDelete"
              />
              <UButton
                label="Keep it"
                color="neutral"
                variant="ghost"
                @click="deleting = undefined"
              />
            </div>
          </template>
        </UModal>
      </template>
    </UDashboardPanel>
  </TenantAdminGate>
</template>
