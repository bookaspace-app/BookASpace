package app.bookaspace.fbs.data.entities

import java.util.UUID

/** Someone who can be named as a point of contact, whether or not they use the system. */
data class RosterEntry(
    val id: UUID,
    val tenantId: UUID,
    val name: String,
    val unit: String? = null,
    /** In E.164 form. */
    val phone: String,
)
