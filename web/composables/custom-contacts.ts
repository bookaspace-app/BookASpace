export type CustomContact = {
  name: string
  phone: string
}

const MAX_CUSTOM_CONTACTS = 20

export function normalizeContactPhone(phone?: string | null) {
  const digits = phone?.replace(/\D/g, '') ?? ''
  if (/^65\d{8}$/.test(digits)) return digits
  if (/^\d{8}$/.test(digits)) return `65${digits}`
  return undefined
}

export function useCustomContacts() {
  const stored = useLocalStorage<CustomContact[]>('custom-contacts', [])
  const { data: roster } = useRosterMapping()

  const customContacts = computed(() => {
    const roll = roster.value
    return stored.value.filter((contact) => {
      if (!contact.name || !contact.phone) return false
      // Drop entries that now exist on the roster under the same name.
      return roll?.[contact.phone] !== contact.name
    })
  })

  function remember(contact: { name?: string | null, phone?: string | null }) {
    const name = contact.name?.trim()
    const phone = normalizeContactPhone(contact.phone)
    if (!name || !phone) return
    if (roster.value?.[phone] === name) return

    const next = stored.value.filter(
      existing => existing.phone !== phone && existing.name.toLowerCase() !== name.toLowerCase(),
    )
    next.unshift({ name, phone })
    stored.value = next.slice(0, MAX_CUSTOM_CONTACTS)
  }

  return { customContacts, remember }
}
