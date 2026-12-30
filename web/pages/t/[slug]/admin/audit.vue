<script setup lang="ts">
import { useGetOrgAudit, type OrgAuditGetResponse } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'History' })

type Entry = OrgAuditGetResponse

const PAGE = 50
const { slug, isAdmin } = useTenant()
const tabs = useTenantPages().settings
const { df, tf } = useTenantFormatter()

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

// By the day they were done on, in the organization's time, so that a row need only have the time
const days = computed(() => {
  const byDay = new Map<string, Entry[]>()
  for (const entry of entries.value) {
    const day = df.value.format(entry.at!)
    byDay.set(day, [...(byDay.get(day) ?? []), entry])
  }

  return [...byDay].map(([day, rows]) => ({ day, rows }))
})

// If the last page asked for was full, there may be older ones, and there were while those are on their way
const hasOlder = computed(() => (data.value ? data.value.length === PAGE : isFetching.value && entries.value.length > 0))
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
    <AppPage :tabs="tabs">
      <div class="space-y-5">
        <p class="text-sm text-muted-foreground">
          Audit trail for settings, teams, facilities, invite links, and members, ordered newest first. Booking activity can be viewed on the bookings page.
        </p>

        <Alert
          v-if="error"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>Couldn't load the history</AlertTitle>
          <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Please try again in a moment.' }}</AlertDescription>
        </Alert>

        <div
          v-if="isPending && !entries.length"
          class="flex justify-center py-6"
        >
          <Spinner class="size-6" />
        </div>

        <Empty v-else-if="!entries.length && !error">
          <EmptyHeader>
            <EmptyMedia variant="icon">
              <Icon name="lucide:history" />
            </EmptyMedia>
            <EmptyTitle>Nothing has been done yet.</EmptyTitle>
          </EmptyHeader>
        </Empty>

        <div
          v-if="entries.length"
          class="divide-y-2 divide-ink border-2 border-ink bg-card text-sm"
        >
          <section
            v-for="{ day, rows } in days"
            :key="day"
          >
            <!-- Stays at the top, over the padding of the page, while the day it is of goes by -->
            <h2 class="sticky -top-4 z-1 border-b border-ink bg-muted px-4 py-1.5 font-semibold tabular-nums sm:-top-6">
              {{ day }}
            </h2>
            <ol class="divide-y divide-border">
              <li
                v-for="entry in rows"
                :key="entry.id"
                class="grid grid-cols-[4.25rem_1rem_minmax(0,1fr)] items-start gap-x-3 px-4 py-2 sm:grid-cols-[4.25rem_1rem_minmax(0,1fr)_20rem]"
                :data-action="entry.action"
              >
                <time
                  :datetime="entry.at!.toISOString()"
                  class="text-end whitespace-nowrap text-muted-foreground tabular-nums"
                >{{ tf.format(entry.at!) }}</time>
                <Icon
                  :name="iconOf(entry)"
                  class="mt-0.5 size-4"
                />
                <p class="font-medium wrap-break-word">
                  {{ entry.summary }}
                </p>
                <p class="wrap-break-word text-muted-foreground max-sm:col-start-3">
                  <span data-testid="actor">{{ entry.actor?.displayName ?? 'Whoever runs the system' }}</span>
                  <template v-if="entry.target && entry.target.memberId !== entry.actor?.memberId">
                    to <span data-testid="target">{{ entry.target.displayName }}</span>
                  </template>
                </p>
              </li>
            </ol>
          </section>
        </div>

        <Button
          v-if="hasOlder"
          variant="outline"
          :loading="isFetching"
          @click="showOlder"
        >
          Show older
        </Button>
      </div>
    </AppPage>
  </TenantAdminGate>
</template>
