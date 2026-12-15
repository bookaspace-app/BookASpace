package app.bookaspace.fbs.telegram

import java.util.UUID

/**
 * What claiming a place (the Members slice's `MemberClaims`) needs of linking an account to a Telegram chat (the Outbox slice's `TelegramLinker`):
 * `CoreServices.slices.outbox.telegramLinks` is the Outbox slice's implementation.
 */
interface TelegramAccountLinks {
    /** Links the account to the chat, if it is not linked to one already (`LinkIfNoneAsync`). */
    suspend fun linkIfNone(userId: UUID, chatId: String)
}
