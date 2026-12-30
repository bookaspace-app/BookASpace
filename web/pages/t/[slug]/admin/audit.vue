<script setup lang="ts">
import { useGetOrgAudit, type OrgAuditGetResponse } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'History' })

type Entry = OrgAuditGetResponse

const PAGE = 50
const { slug, isAdmin } = useTenant()
const { dtf } = useTenantFormatter()

// A page at a time, the latest first, and each older one is asked for from the time of the last one seen. The pages are kept by
// where they start, so that reading the first again for what is new does not put those after the older ones.
const cursor = ref<Date>()
const pages = reactive(new Map<string, Entry[]>())
const { data, isPending, isFetching, error } = useGetOrgAudit(
  { path: computed(() => ({ slug: slug.value })), query: computed(() => ({ before: cursor.value, limit: PAGE })) },
  { query: { enabled: isAdmin } },
)
watch(data, (page) => {
  if (page) {
    pages.set(cursor.value?.toISOString() ?? 'first', page)
  }
}, { immediate: true })

const entries = computed(() => {
  const seen = new Map<string, Entry>()
  for (const page of pages.values()) {
    for (const entry of page) {
      seen.set(entry.id!, entry)
    }
  }

  return [...seen.values()].sort((a, b) => b.at!.getTime() - a.at!.getTime())
})

// If the last page asked for was full, there may be older ones
const hasOlder = computed(() => (data.value?.length ?? 0) === PAGE)
function showOlder() {
  cursor.value = entries.value.at(-1)?.at
}

const icons: Record<string, string> = {
  settings: 'lucide:settings',
  team: 'lucide:layers',
  facility: 'lucide:building-2',
  invite: 'lucide:link',
  member: 'lucide:users-round',
  tenant: 'lucide:shield',
}
const iconOf = (entry: Entry) => icons[entry.action.split('.')[0] ?? ''] ?? 'lucide:history'
</script>

<template>
  <TenantAdminGate>
    <UDashboardPanel id="audit">
      <template #header>
        <AppNavbar title="History" />
      </template>

      <template #body>
        <div class="max-w-3xl space-y-4">
          <p class="text-sm text-muted-foreground">
            Audit trail for settings, teams, facilities, invite links, and members, ordered newest first. Booking activity can be viewed on the bookings page.
          </p>

          <UAlert
            v-if="error"
            title="Couldn't load the history"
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

          <p
            v-else-if="!entries.length && !error"
            class="py-6 text-center text-muted-foreground"
          >
            Nothing has been done yet.
          </p>

          <ol
            v-if="entries.length"
            class="divide-y divide-border border border-border"
          >
            <li
              v-for="entry in entries"
              :key="entry.id"
              class="flex items-start gap-3 p-3"
              :data-action="entry.action"
            >
              <Icon
                :name="iconOf(entry)"
                class="mt-0.5 size-5 shrink-0 text-muted-foreground"
              />
              <div class="min-w-0 flex-1">
                <p class="font-medium text-foreground">
                  {{ entry.summary }}
                </p>
                <p class="text-sm text-muted-foreground">
                  <span data-testid="actor">{{ entry.actor?.displayName ?? 'Whoever runs the system' }}</span>
                  <template v-if="entry.target && entry.target.memberId !== entry.actor?.memberId">
                    · to <span data-testid="target">{{ entry.target.displayName }}</span>
                  </template>
                  · {{ dtf.format(entry.at!) }}
                </p>
              </div>
            </li>
          </ol>

          <div
            v-if="hasOlder"
            class="flex justify-center"
          >
            <UButton
              label="Show older"
              color="neutral"
              variant="subtle"
              :loading="isFetching"
              @click="showOlder"
            />
          </div>
        </div>
      </template>
    </UDashboardPanel>
  </TenantAdminGate>
</template>
