<script setup lang="ts">
// Free-text input for a contact's name, with suggestions from the roster
// and from saved contacts the user has used before.
// Picking a suggestion emits `select` with the person's phone number so callers can fill it in.
// What else is given to it (id, placeholder, what ties it to its label) is for the input.
const model = defineModel<string>({ required: true })

defineOptions({ inheritAttrs: false })

const emit = defineEmits<{
  select: [option: { name: string, phone: string }]
}>()

const { data: roster, isPending: rosterIsPending } = useRosterMapping()
const rosterMiniSearch = useRosterMiniSearch()
const { customContacts } = useCustomContacts()

const open = ref(false)
const highlighted = ref(-1)
const anchor = useTemplateRef<HTMLElement>('anchor')
const listId = useId()

const suggestions = computed(() => {
  const query = model.value.trim()
  const q = query.toLowerCase()
  const rollPhones = new Set<string>()

  const rollOptions = (() => {
    if (!roster.value) return []

    const phones = query
      ? rosterMiniSearch.value?.search(query, { prefix: true }).map(e => e.id as string) ?? []
      : Object.keys(roster.value)

    return phones
      .map(phone => ({ phone, name: roster.value?.[phone] ?? '', saved: false }))
      .filter((option) => {
        if (!option.name) return false
        rollPhones.add(option.phone)
        return true
      })
  })()

  const savedOptions = customContacts.value
    .filter((contact) => {
      if (rollPhones.has(contact.phone)) return false
      if (!q) return true
      return contact.name.toLowerCase().includes(q) || contact.phone.includes(query)
    })
    .map(contact => ({ phone: contact.phone, name: contact.name, saved: true }))

  return [...savedOptions, ...rollOptions]
})

watch(suggestions, () => {
  highlighted.value = -1
})

function onInput(event: Event) {
  open.value = !!(event.target as HTMLInputElement).value.trim()
}

function toggle() {
  open.value = !open.value
  anchor.value?.querySelector('input')?.focus()
}

function select(option: { name: string, phone: string }) {
  model.value = option.name
  emit('select', option)
  open.value = false
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    e.preventDefault()
    if (!open.value) {
      open.value = true
      return
    }
    const count = suggestions.value.length
    if (!count) return
    const step = e.key === 'ArrowDown' ? 1 : -1
    highlighted.value = (highlighted.value + step + count) % count
    document.getElementById(`${listId}-${highlighted.value}`)?.scrollIntoView({ block: 'nearest' })
  }
  else if (e.key === 'Enter' && open.value && suggestions.value[highlighted.value]) {
    e.preventDefault()
    select(suggestions.value[highlighted.value]!)
  }
  else if (e.key === 'Escape' && open.value) {
    e.preventDefault()
    open.value = false
  }
}

function onInteractOutside(e: Event) {
  if (anchor.value?.contains(e.target as Node)) {
    e.preventDefault()
  }
}
</script>

<template>
  <Popover v-model:open="open">
    <PopoverAnchor as-child>
      <div
        ref="anchor"
        class="relative"
      >
        <Input
          v-bind="$attrs"
          v-model="model"
          autocomplete="off"
          role="combobox"
          aria-autocomplete="list"
          :aria-expanded="open"
          :aria-controls="listId"
          :aria-activedescendant="highlighted >= 0 ? `${listId}-${highlighted}` : undefined"
          class="pr-10"
          @input="onInput"
          @keydown="onKeydown"
        />
        <Spinner
          v-if="rosterIsPending"
          class="absolute top-1/2 right-3 -translate-y-1/2"
        />
        <button
          v-else
          type="button"
          aria-label="Show suggestions"
          tabindex="-1"
          class="absolute inset-y-0 right-0 flex w-10 items-center justify-center"
          @click="toggle"
        >
          <Icon
            name="lucide:chevron-down"
            class="size-4"
          />
        </button>
      </div>
    </PopoverAnchor>

    <PopoverContent
      align="start"
      class="max-h-72 w-(--reka-popover-trigger-width) overflow-y-auto p-1"
      @open-auto-focus.prevent
      @close-auto-focus.prevent
      @interact-outside="onInteractOutside"
    >
      <ul
        :id="listId"
        role="listbox"
      >
        <li
          v-for="(option, index) in suggestions"
          :id="`${listId}-${index}`"
          :key="`${option.saved ? 'saved' : 'roll'}-${option.phone}`"
          role="option"
          :aria-selected="index === highlighted"
          class="flex cursor-pointer items-center justify-between gap-3 px-2 py-2 text-sm"
          :class="index === highlighted && 'bg-accent text-accent-foreground'"
          @pointerdown.prevent
          @click="select(option)"
          @pointermove="highlighted = index"
        >
          <span class="truncate">{{ option.name }}</span>
          <span class="shrink-0 text-xs tabular-nums">
            <template v-if="option.saved">Saved · </template>{{ option.phone }}
          </span>
        </li>
        <li
          v-if="!suggestions.length"
          class="px-2 py-1.5 text-sm text-muted-foreground"
        >
          No contacts found. You can still enter a name manually.
        </li>
      </ul>
    </PopoverContent>
  </Popover>
</template>
