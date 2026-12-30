<script setup lang="ts" generic="M extends boolean = false">
// A list to pick from that can be searched, for when there is a lot in it: one of them, or with `multiple` any number. Few enough to read
// at a glance are a <Select>.
interface Option {
  label: string
  value: string
}

interface Group {
  label?: string
  options: Option[]
}

defineOptions({ inheritAttrs: false })

const props = defineProps<{
  /** What to pick from: names, or names with what each is known by, or groups of them */
  items: string[] | Option[] | Group[]
  /** `| false` so that Vue knows it for a boolean, and a bare `multiple` is true rather than an empty string */
  multiple?: M | false
  placeholder?: string
  /** An icon in front, such as `lucide:building-2` */
  icon?: string
  loading?: boolean
  disabled?: boolean
  class?: string
}>()

const model = defineModel<M extends true ? string[] : string | undefined>({ required: true })
const open = ref(false)
const listId = useId()

const groups = computed<Group[]>(() => {
  const options: Option[] = []
  const grouped: Group[] = []
  for (const item of props.items) {
    if (typeof item === 'string') {
      options.push({ label: item, value: item })
    }
    else if ('options' in item) {
      grouped.push(item)
    }
    else {
      options.push(item)
    }
  }
  return options.length ? [{ options }, ...grouped] : grouped
})

const picked = computed<string[]>(() => {
  const value: string | string[] | undefined = model.value
  return Array.isArray(value) ? value : value ? [value] : []
})
const summary = computed(() => {
  const labels = new Map(groups.value.flatMap(g => g.options).map(o => [o.value, o.label]))
  return picked.value.map(value => labels.get(value) ?? value).join(', ')
})

function onUpdate(value: unknown) {
  model.value = value as typeof model.value
  if (!props.multiple) {
    open.value = false
  }
}
</script>

<template>
  <Popover v-model:open="open">
    <PopoverTrigger as-child>
      <button
        type="button"
        role="combobox"
        aria-haspopup="dialog"
        :aria-expanded="open"
        :disabled="disabled"
        v-bind="$attrs"
        :class="['flex h-10 min-w-0 items-center gap-2 border-2 border-input bg-card px-3 text-left text-sm hover:bg-muted disabled:cursor-not-allowed disabled:opacity-50 aria-invalid:border-destructive aria-invalid:bg-destructive/5', props.class]"
      >
        <Icon
          v-if="icon"
          :name="icon"
          class="size-4 shrink-0"
        />
        <span
          class="min-w-0 flex-1 truncate"
          :class="!summary && 'text-muted-foreground'"
        >{{ summary || placeholder }}</span>
        <Spinner v-if="loading" />
        <Icon
          v-else
          name="lucide:chevron-down"
          class="size-4 shrink-0"
        />
      </button>
    </PopoverTrigger>

    <PopoverContent
      align="start"
      class="w-(--reka-popover-trigger-width) min-w-56 p-0"
    >
      <Command
        :model-value="multiple ? picked : picked[0]"
        :multiple="multiple"
        @update:model-value="onUpdate"
      >
        <CommandInput
          placeholder="Search"
          role="combobox"
          aria-label="Search"
          aria-expanded="true"
          :aria-controls="listId"
        />
        <CommandList
          :id="listId"
          :aria-label="String($attrs['aria-label'] ?? placeholder ?? 'Options')"
        >
          <CommandEmpty>Nothing matches.</CommandEmpty>
          <CommandGroup
            v-for="(group, index) in groups"
            :key="group.label ?? index"
            :heading="group.label"
          >
            <CommandItem
              v-for="option in group.options"
              :key="option.value"
              :value="option.value"
            >
              <span class="min-w-0 flex-1 truncate">{{ option.label }}</span>
              <Icon
                v-if="picked.includes(option.value)"
                name="lucide:check"
                class="size-4 shrink-0"
              />
            </CommandItem>
          </CommandGroup>
        </CommandList>
      </Command>
    </PopoverContent>
  </Popover>
</template>
