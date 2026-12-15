package app.bookaspace.fbs.notifications

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.PhoneNumbers
import app.bookaspace.fbs.data.TenantTimeZone
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.OutboxMessage
import app.bookaspace.fbs.data.entities.TelegramLinks
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.Units
import app.bookaspace.fbs.json.Payloads
import app.bookaspace.fbs.outbox.OutboxHandler
import app.bookaspace.fbs.outbox.OutboxInactiveTenantPolicy
import app.bookaspace.fbs.outbox.OutboxPermanentFailureException
import app.bookaspace.fbs.outbox.TelegramBookingPayload
import app.bookaspace.fbs.telegram.ApiRequestException
import app.bookaspace.fbs.telegram.ChatId
import app.bookaspace.fbs.telegram.ParseMode
import app.bookaspace.fbs.telegram.TelegramBotClient
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.telemetry.tags
import java.time.Instant
import java.time.ZoneId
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
 * asked to hear about everyone's bookings, or their unit's.
 *
 * Bookings made together are told about as one message. People with no Telegram are left out, and so are
 * those who have blocked the bot, which is nothing to try again for. Anything else that goes wrong is
 * tried again later, without telling twice the people who have been told already.
 */
class TelegramBookingNotifier(
    private val db: Database,
    private val bot: TelegramBotClient,
    private val throttle: TelegramThrottle,
    private val metrics: FbsMetrics,
) : OutboxHandler {
    private val log = LoggerFactory.getLogger(TelegramBookingNotifier::class.java)

    override val type: String get() = MESSAGE_TYPE

    /** Telling people is for the time it happens, and nobody is told about an organisation that can't be used. */
    override val whenTenantInactive: OutboxInactiveTenantPolicy get() = OutboxInactiveTenantPolicy.Skip

    override suspend fun handle(message: OutboxMessage) {
        val payload = parse(message)
        val tenantId = message.tenantId
        val tenant = db.selectOne(Tenants, "WHERE Id = ?", tenantId) ?: throw OutboxPermanentFailureException("Tenant $tenantId does not exist.")
        if (tenant.status != TenantStatus.Active) {
            // Suspended after the dispatcher took it, and before it got here
            log.info("Not telling anybody about {}, which is {}", tenantId, tenant.status)
            return
        }

        val bookingIds = payload.bookingIds
        val rows = if (bookingIds.isEmpty()) emptyList() else db.select(Bookings, "WHERE TenantId = ? AND Id IN (?)", tenantId, bookingIds)
        if (rows.isEmpty()) {
            throw OutboxPermanentFailureException("None of the bookings exist.")
        }

        val facilities = db.select(Facilities, "WHERE TenantId = ?", tenantId).associateBy { it.id }
        val members = db.select(TenantMembers, "WHERE TenantId = ?", tenantId).associateBy { it.id }
        val units = db.select(Units, "WHERE TenantId = ?", tenantId).associate { it.id to it.name }
        val zone = TenantTimeZone.of(tenant)

        // In the order they were made in, which the message lists them in
        val byId = rows.associateBy { it.id }
        val bookings = payload.bookingIds.filter { byId.containsKey(it) }.map { byId.getValue(it) }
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
                        b.startUtc.atZone(zone).toOffsetDateTime(),
                        b.endUtc.atZone(zone).toOffsetDateTime(),
                        facilities[b.facilityId]?.group,
                    )
                },
                first.conduct,
                first.description,
                first.pocName,
                first.pocPhone,
                Person(actor.unitId?.let { units[it] }, actor.displayName, PhoneNumbers.toApi(actor.phone)),
                payload.previousStartUtc?.atZone(zone)?.toOffsetDateTime(),
                payload.previousEndUtc?.atZone(zone)?.toOffsetDateTime(),
                first.batchId,
            )

        val unit = first.unitId ?: booker.unitId
        val chats = chatsOf(members.values)
        val inSeveral = inSeveralOrganizations(members.values)
        val heading = "<b>${HtmlEncoding.encode(tenant.name)}</b>\n"

        val recipients =
            members.values
                .filter { it.status == MemberStatus.Active || it.status == MemberStatus.Unclaimed }
                .filter { m ->
                    m.id == booker.id ||
                        m.notificationScope == NotificationScope.All ||
                        (m.notificationScope == NotificationScope.Unit && unit != null && m.unitId == unit)
                }
                .filter { !payload.delivered.contains(it.id) }
                .sortedBy { it.createdAt }
                .map { m -> Recipient(m, chats[m.id], if (m.userId != null && inSeveral.contains(m.userId)) heading + text else text) }
                .filter { !it.chat.isNullOrBlank() }

        send(message, payload, recipients)
    }

    /** The chat each member is told in: the one their account has linked, or else the one their phone number was linked to. */
    private suspend fun chatsOf(members: Collection<TenantMember>): Map<UUID, String> {
        val userIds = members.mapNotNull { it.userId }.distinct()
        val links =
            if (userIds.isEmpty()) {
                emptyMap()
            } else {
                db.select(TelegramLinks, "WHERE UserId IN (?) AND ChatId IS NOT NULL", userIds).associate { it.userId to it.chatId!! }
            }

        val chats = HashMap<UUID, String>()
        for (member in members) {
            val linked = member.userId?.let { links[it] }
            if (linked != null) {
                chats[member.id] = linked
            } else if (!member.legacyChatId.isNullOrBlank()) {
                chats[member.id] = member.legacyChatId
            }
        }

        return chats
    }

    /** The accounts that belong to more than one organisation, who are told which one a booking is in. */
    private suspend fun inSeveralOrganizations(members: Collection<TenantMember>): Set<UUID> {
        val userIds = members.mapNotNull { it.userId }.distinct()
        if (userIds.isEmpty()) {
            return emptySet()
        }

        val memberships = db.query("SELECT UserId, TenantId FROM TenantMember WHERE UserId IN (?) AND Status = ?", userIds, MemberStatus.Active) { it.uuid("UserId") to it.uuid("TenantId") }
        return memberships.groupBy({ it.first }, { it.second }).filter { (_, tenants) -> tenants.distinct().size > 1 }.keys
    }

    private class Recipient(val member: TenantMember, val chat: String?, val text: String)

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
                            throttle.await()
                            // Only Telegram's time, and not the time spent waiting for the throttle
                            val started = System.nanoTime()
                            try {
                                bot.sendMessage(ChatId.of(recipient.chat!!), recipient.text, ParseMode.Html)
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
        val json = Payloads.encode(payload)
        db.execute("UPDATE OutboxMessage SET Payload = ? WHERE Id = ?", json, message.id)

        throw if (failures.size == 1) failures.first() else AggregateException(failures.toList())
    }

    private suspend fun failed(e: Exception, failures: ConcurrentLinkedQueue<Exception>) {
        if (!currentCoroutineContext().isActive) throw CancellationException("Stopping", e)
        failures.add(e)
        metrics.telegramMessages.add(1, tags("result" to "failed"))
    }

    private fun parse(message: OutboxMessage): TelegramBookingPayload =
        try {
            Payloads.decode<TelegramBookingPayload?>(message.payload) ?: throw OutboxPermanentFailureException("The message is empty.")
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
