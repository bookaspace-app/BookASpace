package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices

/** The exemplar: `/t/{slug}/Units`, `POST /Tenants` and `GET /Me` are Ktor routes now (see `app/Module.kt`), so there is nothing here. */
class FoundationSlice(val core: CoreServices) : Slice()
