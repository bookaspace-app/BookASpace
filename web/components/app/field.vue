<script setup lang="ts">
import { formContext } from '~/lib/form'

// A field of a form: its label, what it is for, the control, and what is wrong with it. The slot is given `control`, which is bound to the
// control itself (the <Input>, <SelectTrigger> ...) to tie the rest to it:
//
//   <AppField v-slot="{ control }" label="Name" name="displayName" required>
//     <Input v-bind="control" v-model="state.displayName" />
//   </AppField>
const props = defineProps<{
  label?: string
  description?: string
  /** What the errors of the form (AppForm) that are about it are called */
  name?: string
  /** What is wrong with it, for a field that isn't in an AppForm */
  error?: string
  required?: boolean
}>()

const form = inject(formContext, undefined)
const id = useId()

const problem = computed(() => props.error ?? (props.name ? form?.errorOf(props.name) : undefined))
const describedBy = computed(() => [props.description && `${id}-description`, problem.value && `${id}-error`].filter(Boolean).join(' ') || undefined)

const control = computed(() => ({
  'id': id,
  'aria-invalid': problem.value ? true : undefined,
  'aria-describedby': describedBy.value,
  'aria-required': props.required || undefined,
}))

function onInput() {
  if (props.name) form?.changed(props.name)
}

function onFocusout() {
  if (props.name) form?.left(props.name)
}
</script>

<template>
  <Field
    :data-invalid="problem ? true : undefined"
    @input="onInput"
    @focusout="onFocusout"
  >
    <FieldLabel
      v-if="label"
      :for="id"
      :data-required="required || undefined"
      class="data-required:after:text-destructive data-required:after:content-['*']"
    >
      {{ label }}
    </FieldLabel>
    <FieldDescription
      v-if="description || $slots.description"
      :id="`${id}-description`"
      class="-mt-1"
    >
      <slot name="description">
        {{ description }}
      </slot>
    </FieldDescription>

    <slot :control="control" />

    <FieldError
      v-if="problem"
      :id="`${id}-error`"
    >
      {{ problem }}
    </FieldError>
  </Field>
</template>
