import { defineConfig } from 'kubb'
import { ast } from 'kubb/kit'
import { adapterOas } from '@kubb/adapter-oas'
import { pluginTs } from '@kubb/plugin-ts'
import { pluginFetch } from '@kubb/plugin-fetch'
import { pluginVueQuery } from '@kubb/plugin-vue-query'

// The API's OpenAPI document names each operation after its path and method, like
// BookingByIdGetEndpoint. Name them getBookingById instead, so the hook is
// useGetBookingById and the response types are GetBookingById*.
const operationName = ast.defineMacro({
  name: 'operation-name',
  operation(node) {
    const match = /^(\w+?)(Get|Post|Put|Patch|Delete)Endpoint$/.exec(node.operationId)
    if (!match) return undefined

    const [, resource, method] = match
    return { ...node, operationId: `${method!.toLowerCase()}${resource}` }
  },
})

export default defineConfig({
  // Start the API first, on port 5204 and with Clerk turned on (see the README): without Clerk, the document does not have the routes for accounts and
  // organisations, and their part of the client would be deleted. OPENAPI_URL is another address or file to read the document from.
  input: process.env.OPENAPI_URL ?? 'http://localhost:5204/openapi/v1.json',
  output: {
    path: './api',
    clean: true,
    barrel: { type: 'named' },
  },
  adapter: adapterOas({
    // The client turns date strings back into dates (see plugins/api.ts)
    dateType: 'date',
  }),
  plugins: [
    pluginTs({ macros: [operationName] }),
    pluginFetch({ macros: [operationName] }),
    pluginVueQuery({ macros: [operationName], hooks: true }),
  ],
})
