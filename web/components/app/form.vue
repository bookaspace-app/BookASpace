<script setup lang="ts" generic="T extends object">
import { formContext, type FormError } from '~/lib/form'

// A form that says what is wrong with a field under it (AppField). What `validate` finds is said of a field once somebody has changed it
// and left it, and of every field once they have tried to send the form, and from then on it goes as soon as it is put right.
// What the API says of a field is given to `setErrors`, and stays until the field is changed or the form is sent again.
const props = defineProps<{
  state: T
  validate?: (state: T) => FormError[]
}>()

const emit = defineEmits<{
  /** There is nothing wrong with it */
  submit: []
  /** There is, and the first field it is about has the focus */
  invalid: [errors: FormError[]]
}>()

const form = useTemplateRef<HTMLFormElement>('form')
const attempted = ref(false)
const dirty = reactive(new Set<string>())
const touched = reactive(new Set<string>())
const fromServer = ref<FormError[]>([])

const invalid = computed(() => props.validate?.(props.state) ?? [])

function errorOf(name: string) {
  const said = fromServer.value.find(e => e.name === name)
  if (said) {
    return said.message
  }

  return attempted.value || touched.has(name) ? invalid.value.find(e => e.name === name)?.message : undefined
}

function changed(name: string) {
  dirty.add(name)
  fromServer.value = fromServer.value.filter(e => e.name !== name)
}

function left(name: string) {
  if (dirty.has(name)) {
    touched.add(name)
  }
}

provide(formContext, { errorOf, changed, left })

// A select or a switch has no event of its own that reaches the field, so what is in the state is watched too
watch(() => ({ ...props.state }) as Record<string, unknown>, (now, before) => {
  for (const name of Object.keys(now)) {
    if (now[name] !== before[name]) {
      changed(name)
    }
  }
})

async function focusFirstInvalid() {
  await nextTick()
  form.value?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus()
}

function submit() {
  attempted.value = true
  fromServer.value = []
  if (invalid.value.length) {
    emit('invalid', invalid.value)
    focusFirstInvalid()
    return
  }

  emit('submit')
}

/** Says what the API found wrong with the fields, under them. */
function setErrors(errors: FormError[]) {
  fromServer.value = errors
  focusFirstInvalid()
}

/** As if nothing had been typed or sent yet, for a form that is used again. */
function reset() {
  attempted.value = false
  dirty.clear()
  touched.clear()
  fromServer.value = []
}

defineExpose({ setErrors, reset })
</script>

<template>
  <form
    ref="form"
    novalidate
    @submit.prevent="submit"
  >
    <slot />
  </form>
</template>
