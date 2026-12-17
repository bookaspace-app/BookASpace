package app.bookaspace.slices

import app.bookaspace.app.CoreServices

/** `/webhooks/clerk` and `/Me/Export` are Ktor routes now (`endpoints/webhooks/ClerkAccountsRoutes.kt`), so there is nothing here. */
class ClerkAccountsSlice(val core: CoreServices) : Slice()
