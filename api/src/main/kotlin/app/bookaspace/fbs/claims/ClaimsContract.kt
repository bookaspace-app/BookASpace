package app.bookaspace.fbs.claims

enum class ClaimOutcome {
    Claimed,

    /** The token is unknown, already used, or expired. */
    NoSuchLink,

    /** The organisation doesn't exist, isn't active, or has claiming turned off. */
    Unavailable,

    /**
     * No unclaimed member has this chat as their `TenantMember.legacyChatId`, or more than one does. The token
     * is not used up, so it can still be opened from the right chat.
     */
    NoMemberForChat,

    /** The account is already a member of the organisation. */
    AlreadyMember,
}

class ClaimResult(val outcome: ClaimOutcome, val memberName: String? = null, val organizationName: String? = null)

/**
 * What the bot (the Outbox slice's `Endpoints/Bot`) needs of claiming a place (the Members slice's `MemberClaims`): the link's `/start` payload starts
 * with [startPrefix], and opening it completes the claim. `CoreServices.slices.members.claims` is the Members slice's implementation.
 */
interface MemberClaimsContract {
    /** What a `/start` payload that is a claim begins with (`claim_`). */
    val startPrefix: String

    suspend fun complete(token: String, chatId: String): ClaimResult
}
