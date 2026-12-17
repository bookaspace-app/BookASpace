package app.bookaspace.notifications

import app.bookaspace.outbox.OutboxMessage

/** Temporary, until the Outbox slice converts these tests: the handler takes the new message. */
fun app.bookaspace.data.entities.OutboxMessage.toHandled() =
    OutboxMessage(id, tenantId, type, kotlinx.serialization.json.Json.parseToJsonElement(payload))
