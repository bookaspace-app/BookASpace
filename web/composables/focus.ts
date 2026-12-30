/** Moves the focus once the page has changed, for when what had it is going: otherwise the keyboard is back at the top of the page. */
export async function focusNext(selector: string) {
  await nextTick()
  document.querySelector<HTMLElement>(selector)?.focus()
}
