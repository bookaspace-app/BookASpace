package app.bookaspace.slices

import app.bookaspace.app.CoreServices

/** The exemplar: `/t/{slug}/Units`, `POST /Tenants` and `GET /Me` are Ktor routes now (see `app/Module.kt`), so there is nothing here. */
class FoundationSlice(val core: CoreServices) : Slice()
