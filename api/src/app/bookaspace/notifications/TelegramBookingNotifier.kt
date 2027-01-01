package app.bookaspace.notifications

import app.bookaspace.data.PhoneNumbers
import app.bookaspace.data.Repositories
import app.bookaspace.data.TenantTimeZone
import app.bookaspace.json.AppJson
import kotlinx.serialization.json.encodeToJsonElement
import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.outbox.OutboxHandler
import app.bookaspace.outbox.OutboxInactiveTenantPolicy
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.outbox.OutboxPermanentFailureException
import app.bookaspace.outbox.OutboxTrace
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telegram.ApiRequestException
import app.bookaspace.telegram.ChatId
import app.bookaspace.telegram.ParseMode
import app.bookaspace.telegram.TelegramBotClient
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.measure
import app.bookaspace.telemetry.tags
import app.bookaspace.tenants.TenantStatus
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

/** More than one send failed: what each of them was (`AggregateException`). */
class AggregateException(val failures: List<Exception>) :
    Exception("One or more errors occurred. (${failures.joinToString(") (") { it.message ?: "" }})", failures.firstOrNull())

/**
 * Tells people on Telegram that bookings were made, changed or cancelled: the booker, and whoever has
 * asked to hear about everyone's bookings, or their team's.
 *
 * Bookings made together are told about as one message. People with no Telegram are left out, and so are
 * those who have blocked the bot, which is nothing to try again for. Anything else that goes wrong is
 * tried again later, without telling twice the people who have been told already.
 */
class TelegramBookingNotifier(
    private val repos: Repositories,
    private val bot: TelegramBotClient,
    private val throttle: TelegramThrottle,
    private val metrics: BookASpaceMetrics,
) : OutboxHandler {
    private val log = LoggerFactory.getLogger(TelegramBookingNotifier::class.java)

    override val type: String get() = MESSAGE_TYPE

    /** Telling people is for the time it happens, and nobody is told about an organisation that can't be used. */
    override val whenTenantInactive: OutboxInactiveTenantPolicy get() = OutboxInactiveTenantPolicy.Skip

    override suspend fun handle(message: OutboxMessage) {
        val payload = parse(message)
        val tenantId = message.tenantId
        val tenant = repos.tenants.find(tenantId) ?: throw OutboxPermanentFailureException("Tenant $tenantId does not exist.")
        if (tenant.status != TenantStatus.Active) {
            // Suspended after the dispatcher took it, and before it got here
            log.info("Not telling anybody about {}, which is {}", tenantId, tenant.status)
            return
        }

        // In the order they were made in, which the message lists them in
        val bookings = payload.bookingIds.mapNotNull { repos.bookings.find(tenantId, it) }
        if (bookings.isEmpty()) {
            throw OutboxPermanentFailureException("None of the bookings exist.")
        }

        val facilities = repos.facilities.ofTenant(tenantId).associateBy { it.id }
        val members = repos.members.ofTenant(tenantId).associateBy { it.id }
        val teams = repos.tenants.teams(tenantId).associate { it.id to it.name }
        val zone = TenantTimeZone.of(tenant)

        val first = bookings[0]
        val booker = members[first.bookedByMemberId] ?: throw OutboxPermanentFailureException("Member ${first.bookedByMemberId} does not exist.")
        val actor = members[payload.actorMemberId] ?: booker

        val text =
            TelegramBookingMessages.build(
                payload.change,
                bookings.map { b ->
                    BookingSummary(
                        b.id,
                        facilities[b.facilityId]?.name ?: "Unknown facility",
                        b.startsAt.atZone(zone).toOffsetDateTime(),
                        b.endsAt.atZone(zone).toOffsetDateTime(),
                        facilities[b.facilityId]?.category,
                    )
                },
                first.title,
                first.description,
                first.contactName,
                first.contactPhone,
                Person(actor.teamId?.let { teams[it] }, actor.displayName, PhoneNumbers.toApi(actor.phone)),
                payload.previousStartUtc?.atZone(zone)?.toOffsetDateTime(),
                payload.previousEndUtc?.atZone(zone)?.toOffsetDateTime(),
                first.batchId,
            )

        val team = first.teamId ?: booker.teamId
        val chats = repos.telegram.chatsOf(members.values.mapNotNull { it.accountId }.distinct())
        val heading = "<b>${HtmlEncoding.encode(tenant.name)}</b>\n"

        val recipients =
            members.values
                .filter { it.status == MemberStatus.Active || it.status == MemberStatus.Unclaimed }
                .filter { m ->
                    m.id == booker.id ||
                        m.notificationScope == NotificationScope.All ||
                        (m.notificationScope == NotificationScope.Team && team != null && m.teamId == team)
                }
                .filter { !payload.delivered.contains(it.id) }
                .sortedBy { it.createdAt }
                .mapNotNull { m -> chatOf(m, chats)?.let { chat -> Recipient(m, chat, if (inSeveralOrganizations(m)) heading + text else text) } }

        send(message, payload, recipients)
    }

    /** The chat the member is told in: the one their account has linked, or else the one their phone number was linked to. */
    private fun chatOf(member: Member, linked: Map<UUID, String>): String? =
        member.accountId?.let { linked[it] } ?: member.legacyTelegramChatId?.takeIf { it.isNotBlank() }

    /** Whether the member's account belongs to more than one organisation, so they are told which one a booking is in. */
    private suspend fun inSeveralOrganizations(member: Member): Boolean {
        val accountId = member.accountId ?: return false
        return repos.members.ofAccount(accountId).filter { it.status == MemberStatus.Active }.map { it.tenantId }.distinct().size > 1
    }

    private class Recipient(val member: Member, val chat: String, val text: String)

    private suspend fun send(message: OutboxMessage, payload: TelegramBookingPayload, recipients: List<Recipient>) {
        val told = ConcurrentLinkedQueue<UUID>()
        val failures = ConcurrentLinkedQueue<Exception>()
        val permits = Semaphore(MAX_PARALLEL_SENDS)

        coroutineScope {
            for (recipient in recipients) {
                launch {
                    permits.withPermit {
                        val member = recipient.member
                        try {
                            metrics.tracer.measure("telegram.throttle") { throttle.await() }
                            // Only Telegram's time, and not the time spent waiting for the throttle
                            val started = System.nanoTime()
                            try {
                                bot.sendMessage(ChatId.of(recipient.chat), recipient.text, ParseMode.Html)
                            } finally {
                                metrics.telegramSendDuration.record((System.nanoTime() - started) / 1e9)
                            }

                            told.add(member.id)
                            metrics.telegramMessages.add(1, tags("result" to "sent"))
                        } catch (e: ApiRequestException) {
                            if (e.errorCode == 400 || e.errorCode == 403) {
                                // Blocked the bot, or the chat is gone: nothing to try again
                                log.warn("Could not tell {} about {}: {}", member.id, payload.change, e.message)
                                told.add(member.id)
                                metrics.telegramMessages.add(1, tags("result" to "blocked"))
                            } else {
                                failed(e, failures)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed(e, failures)
                        }
                    }
                }
            }
        }

        if (failures.isEmpty()) {
            return
        }

        // Keep who was told, so trying again doesn't tell them twice
        payload.delivered = payload.delivered + told
        repos.outbox.updatePayload(message.id, OutboxTrace.preserve(message.payload, AppJson.encodeToJsonElement(payload)))

        throw if (failures.size == 1) failures.first() else AggregateException(failures.toList())
    }

    private suspend fun failed(e: Exception, failures: ConcurrentLinkedQueue<Exception>) {
        if (!currentCoroutineContext().isActive) throw CancellationException("Stopping", e)
        failures.add(e)
        metrics.telegramMessages.add(1, tags("result" to "failed"))
    }

    private fun parse(message: OutboxMessage): TelegramBookingPayload =
        try {
            AppJson.decodeFromString<TelegramBookingPayload?>(message.payloadText) ?: throw OutboxPermanentFailureException("The message is empty.")
        } catch (e: SerializationException) {
            throw OutboxPermanentFailureException("The message could not be read.", e)
        } catch (e: IllegalArgumentException) {
            throw OutboxPermanentFailureException("The message could not be read.", e)
        }

    companion object {
        const val MESSAGE_TYPE = TelegramBookingPayload.TYPE

        /** Messages are sent a few at a time, so telling a lot of people doesn't take as long as their round trips added up. */
        private const val MAX_PARALLEL_SENDS = 8
    }
}
