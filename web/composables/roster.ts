import MiniSearch from 'minisearch'
import { useGetRoster } from '~/api'

export function useRosterMapping() {
  return useGetRoster({
    query: {
      select(data) {
        const r: Record<string, string | null | undefined> = {}
        for (const item of data ?? []) {
          r[item.phone ?? ''] = item.name
        }
        return r
      },
    },
  })
}

export const useRosterMiniSearch = createSharedComposable(() => {
  const { data: roster } = useGetRoster()

  return computed(() => {
    if (!roster.value) return null

    const miniSearch = new MiniSearch({
      idField: 'phone',
      fields: ['name', 'phone'],
      searchOptions: {
        boost: { name: 2 },
      },
    })

    miniSearch.addAll(roster.value)

    return miniSearch
  })
})
