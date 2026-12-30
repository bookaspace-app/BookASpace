// Following a link leaves the focus on a link that may be gone. It goes to the heading of the new page then, or to the section of the page
// that the link was to, so that the keyboard and a screen reader go on from there.
export default defineNuxtPlugin((nuxtApp) => {
  const router = useRouter()
  let moved = false

  function focus(element: HTMLElement | null | undefined) {
    if (element) {
      element.tabIndex = -1
      element.focus({ preventScroll: true })
    }
  }

  router.afterEach(async (to, from) => {
    if (to.path !== from.path) {
      moved = from.matched.length > 0
    }
    else if (to.hash && to.hash !== from.hash) {
      await nextTick()
      focus(document.getElementById(to.hash.slice(1)))
    }
  })

  nuxtApp.hook('page:finish', () => {
    if (moved && (!document.activeElement || document.activeElement === document.body)) {
      focus(document.querySelector<HTMLElement>('main h1'))
    }
    moved = false
  })
})
