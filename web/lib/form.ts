import type { InjectionKey } from 'vue'

/** Something wrong with what is in a form. `name` is the `name` of the field it is about. */
export interface FormError {
  name: string
  message: string
}

/** What a field asks of the form it is in. */
export interface FormContext {
  errorOf: (name: string) => string | undefined
  /** What is in the field was changed by a person */
  changed: (name: string) => void
  /** The field was left */
  left: (name: string) => void
}

export const formContext: InjectionKey<FormContext> = Symbol('form')
