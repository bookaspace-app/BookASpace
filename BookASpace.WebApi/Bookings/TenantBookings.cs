using BookASpace.WebApi.CalendarSync;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Notifications;
using BookASpace.WebApi.Outbox;
using BookASpace.WebApi.Telemetry;
using SqlSugar;
using DataBooking = BookASpace.WebApi.Data.Entities.Booking;

namespace BookASpace.WebApi.Bookings;

/// <summary>What is written on a booking, apart from when and where.</summary>
public sealed record BookingDetails(string Title, string? Description, string? ContactName, string? ContactPhone);

public sealed record NewSlot(Guid FacilityId, DateTimeOffset Start, DateTimeOffset End);

public sealed record TenantCreateResult(IReadOnlyList<DataBooking> Created, IReadOnlyList<BookingConflict> Conflicts)
{
    public bool Succeeded => Conflicts.Count == 0;
}

/// <param name="Updated">The booking as saved, or null if it wasn't.</param>
/// <param name="ClashesWith">The booking that stopped it being saved.</param>
/// <param name="NotFound">Whether it was cancelled, or gone, by the time it was locked.</param>
public sealed record TenantUpdateResult(DataBooking? Updated, Guid? ClashesWith, bool NotFound = false);

/// <summary>
/// The bookings of an organization, made by its members. Who is making a change, and which organization, are
/// given, never looked up here, and every read and write is of that organization's bookings only.
/// </summary>
/// <remarks>
/// The facility is never booked twice at the same time for the same reason as in
/// <see cref="DatabaseBookingService"/>: whatever books it, or moves a booking, locks its row first, and then
/// looks for a clash with a locking read, see <see cref="BookingLocks"/>.
/// </remarks>
public sealed class TenantBookings(ISqlSugarClient sql, OutboxSignal signal)
{
    /// <summary>Every booking that has not been cancelled, earliest first. This is what the list shows.</summary>
    public Task<List<DataBooking>> ListAllAsync(Guid tenantId, Guid? facilityId, Guid? bookedByMemberId, CancellationToken ct) =>
        sql.Queryable<DataBooking>()
            .Where(b => b.TenantId == tenantId && b.CancelledAt == null)
            .WhereIF(facilityId is not null, b => b.FacilityId == facilityId)
            .WhereIF(bookedByMemberId is not null, b => b.BookedByMemberId == bookedByMemberId)
            .OrderBy(b => b.StartsAt)
            .OrderBy(b => b.Id)
            .ToListAsync(ct);

    /// <summary>The bookings that share any time with the window, earliest first, cancelled ones left out.</summary>
    public async Task<List<DataBooking>> ListAsync(
        Guid tenantId,
        DateTimeOffset from,
        DateTimeOffset to,
        Guid? facilityId,
        Guid? bookedByMemberId,
        int limit,
        CancellationToken ct
    )
    {
        var query = sql.Queryable<DataBooking>()
            .Where(b => b.TenantId == tenantId && b.CancelledAt == null && b.StartsAt < to && b.EndsAt > from)
            .WhereIF(facilityId is not null, b => b.FacilityId == facilityId)
            .WhereIF(bookedByMemberId is not null, b => b.BookedByMemberId == bookedByMemberId);

        return await query.OrderBy(b => b.StartsAt).OrderBy(b => b.Id).Take(limit).ToListAsync(ct);
    }

    /// <summary>Every booking of the organization, cancelled ones too, earliest first.</summary>
    public Task<List<DataBooking>> ListEveryAsync(Guid tenantId, CancellationToken ct) =>
        sql.Queryable<DataBooking>().Where(b => b.TenantId == tenantId).OrderBy(b => b.StartsAt).OrderBy(b => b.Id).ToListAsync(ct);

    /// <summary>What the members booked, in any organization, earliest first.</summary>
    public async Task<List<DataBooking>> ListMadeByAsync(IReadOnlyCollection<Guid> memberIds, CancellationToken ct)
    {
        if (memberIds.Count == 0)
        {
            return [];
        }

        var ids = memberIds.ToList();
        return await sql.Queryable<DataBooking>().Where(b => ids.Contains(b.BookedByMemberId)).OrderBy(b => b.StartsAt).ToListAsync(ct);
    }

    /// <summary>The bookings of others that the members changed or cancelled, earliest first.</summary>
    public async Task<List<DataBooking>> ListChangedByAsync(IReadOnlyCollection<Guid> memberIds, CancellationToken ct)
    {
        if (memberIds.Count == 0)
        {
            return [];
        }

        var ids = memberIds.ToList();
        return await sql.Queryable<DataBooking>()
            .Where(b => !ids.Contains(b.BookedByMemberId) && ((b.CancelledByMemberId != null && ids.Contains(b.CancelledByMemberId.Value)) || (b.UpdatedByMemberId != null && ids.Contains(b.UpdatedByMemberId.Value))))
            .OrderBy(b => b.StartsAt)
            .ToListAsync(ct);
    }

    public Task<DataBooking?> FindAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Queryable<DataBooking>().FirstAsync(b => b.Id == id && b.TenantId == tenantId && b.CancelledAt == null, ct)!;

    /// <summary>
    /// Makes every one of the slots a booking of <paramref name="booker"/>'s, or none of them if any would clash with
    /// a booking that is there or with an earlier slot.
    /// </summary>
    public Task<TenantCreateResult> CreateAsync(
        Guid tenantId,
        TenantMember booker,
        BookingDetails details,
        IReadOnlyList<NewSlot> slots,
        CancellationToken ct
    ) => TransactionRetry.RunAsync(() => CreateOnceAsync(tenantId, booker, details, slots, ct), ct);

    private async Task<TenantCreateResult> CreateOnceAsync(
        Guid tenantId,
        TenantMember booker,
        BookingDetails details,
        IReadOnlyList<NewSlot> slots,
        CancellationToken ct
    )
    {
        var batchId = slots.Count > 1 ? Guid.NewGuid() : (Guid?)null;
        var now = DateTimeOffset.UtcNow;
        var rows = slots
            .Select(slot => new DataBooking
            {
                Id = Guid.NewGuid(),
                TenantId = tenantId,
                FacilityId = slot.FacilityId,
                StartsAt = slot.Start.ToUniversalTime(),
                EndsAt = slot.End.ToUniversalTime(),
                Title = details.Title,
                Description = details.Description,
                ContactName = details.ContactName,
                ContactPhone = details.ContactPhone,
                BookedByMemberId = booker.Id,
                TeamId = booker.TeamId,
                BatchId = batchId,
                Revision = 1,
                CreatedAt = now,
                UpdatedAt = now,
            })
            .ToList();
        var facilityIds = rows.Select(r => r.FacilityId).Distinct().Order().ToList();

        // Disposing the transaction without committing it rolls it back, and lets go of the locks
        using var tran = sql.Ado.UseTran();
        await BookingLocks.LockFacilitiesAsync(sql, tenantId, facilityIds, ct);

        var existing = await BookingLocks.FindBookingsBetweenAsync(sql, tenantId, facilityIds, rows.Min(r => r.StartsAt), rows.Max(r => r.EndsAt), excluding: null, ct);
        var conflicts = FindConflicts(rows, existing);
        if (conflicts.Count > 0)
        {
            BookASpaceMetrics.BookingClashes.Add(1);
            return new TenantCreateResult([], conflicts);
        }

        await sql.Insertable(rows).ExecuteCommandAsync(ct);
        await OutboxWriter.EnqueueAsync(
            sql,
            tenantId,
            TelegramBookingNotifier.MessageType,
            new TelegramBookingPayload { Change = BookingChange.Created, BookingIds = rows.Select(r => r.Id).ToList(), ActorMemberId = booker.Id },
            ct
        );
        await CalendarOutbox.EnqueueAsync(sql, tenantId, rows.Select(r => r.Id), ct);
        tran.CommitTran();
        signal.Notify();
        BookASpaceMetrics.BookingsMade.Add(rows.Count);

        return new TenantCreateResult(rows, []);
    }

    /// <summary>
    /// Saves a booking's new details, and its new time if it is given. Who made it, and where it is, never change.
    /// </summary>
    public Task<TenantUpdateResult> UpdateAsync(
        Guid tenantId,
        TenantMember editor,
        Guid bookingId,
        BookingDetails details,
        DateTimeOffset? start,
        DateTimeOffset? end,
        CancellationToken ct
    ) => TransactionRetry.RunAsync(() => UpdateOnceAsync(tenantId, editor, bookingId, details, start, end, ct), ct);

    private async Task<TenantUpdateResult> UpdateOnceAsync(
        Guid tenantId,
        TenantMember editor,
        Guid bookingId,
        BookingDetails details,
        DateTimeOffset? start,
        DateTimeOffset? end,
        CancellationToken ct
    )
    {
        // Which facility to lock has to be known before locking, and locking has to come before the booking itself
        // is, or this and a booking being made could each be waiting for the other
        var known = await FindAsync(tenantId, bookingId, ct);
        if (known is null)
        {
            return new TenantUpdateResult(null, null, NotFound: true);
        }

        using var tran = sql.Ado.UseTran();
        await BookingLocks.LockFacilitiesAsync(sql, tenantId, [known.FacilityId], ct);

        var row = await sql.Queryable<DataBooking>().Where(b => b.Id == bookingId && b.TenantId == tenantId).TranLock(DbLockType.Wait).FirstAsync(ct);
        if (row is null || row.CancelledAt is not null)
        {
            return new TenantUpdateResult(null, null, NotFound: true);
        }

        var newStart = start?.ToUniversalTime() ?? row.StartsAt;
        var newEnd = end?.ToUniversalTime() ?? row.EndsAt;

        // Work out here whether the time moved. The caller's copy can be stale.
        var timeChanged = row.StartsAt != newStart || row.EndsAt != newEnd;
        if (timeChanged)
        {
            var clash = (await BookingLocks.FindBookingsBetweenAsync(sql, tenantId, [row.FacilityId], newStart, newEnd, excluding: bookingId, ct)).FirstOrDefault();
            if (clash is not null)
            {
                BookASpaceMetrics.BookingClashes.Add(1);
                return new TenantUpdateResult(null, clash.Id);
            }
        }

        var previousStart = row.StartsAt;
        var previousEnd = row.EndsAt;
        row.StartsAt = newStart;
        row.EndsAt = newEnd;
        row.Title = details.Title;
        row.Description = details.Description;
        row.ContactName = details.ContactName;
        row.ContactPhone = details.ContactPhone;
        row.UpdatedByMemberId = editor.Id;
        row.UpdatedAt = DateTimeOffset.UtcNow;
        row.Revision++;

        // Only these, so who made the booking, and what for, can't be changed by it
        await sql.Updateable(row)
            .UpdateColumns(b => new
            {
                b.StartsAt,
                b.EndsAt,
                b.Title,
                b.Description,
                b.ContactName,
                b.ContactPhone,
                b.UpdatedByMemberId,
                b.UpdatedAt,
                b.Revision,
            })
            .ExecuteCommandAsync(ct);
        await OutboxWriter.EnqueueAsync(
            sql,
            tenantId,
            TelegramBookingNotifier.MessageType,
            new TelegramBookingPayload
            {
                Change = BookingChange.Updated,
                BookingIds = [row.Id],
                ActorMemberId = editor.Id,
                PreviousStartUtc = timeChanged ? previousStart : null,
                PreviousEndUtc = timeChanged ? previousEnd : null,
            },
            ct
        );
        await CalendarOutbox.EnqueueAsync(sql, tenantId, [row.Id], ct);
        tran.CommitTran();
        signal.Notify();
        BookASpaceMetrics.BookingsChanged.Add(1);

        return new TenantUpdateResult(row, null);
    }

    /// <summary>Cancels it, and keeps it. Cancelling something already cancelled changes nothing, and tells nobody.</summary>
    /// <returns>Whether it was cancelled by this.</returns>
    public Task<bool> CancelAsync(Guid tenantId, TenantMember cancelledBy, Guid bookingId, CancellationToken ct) =>
        TransactionRetry.RunAsync(() => CancelOnceAsync(tenantId, cancelledBy, bookingId, ct), ct);

    private async Task<bool> CancelOnceAsync(Guid tenantId, TenantMember cancelledBy, Guid bookingId, CancellationToken ct)
    {
        var now = DateTimeOffset.UtcNow;
        var cancelledById = cancelledBy.Id;

        using var tran = sql.Ado.UseTran();
        var cancelled = await sql.Updateable<DataBooking>()
            .SetColumns(b => new DataBooking
            {
                CancelledAt = now,
                CancelledByMemberId = cancelledById,
                UpdatedByMemberId = cancelledById,
                UpdatedAt = now,
                Revision = b.Revision + 1,
            })
            .Where(b => b.Id == bookingId && b.TenantId == tenantId && b.CancelledAt == null)
            .ExecuteCommandAsync(ct);
        if (cancelled == 0)
        {
            return false;
        }

        await OutboxWriter.EnqueueAsync(
            sql,
            tenantId,
            TelegramBookingNotifier.MessageType,
            new TelegramBookingPayload { Change = BookingChange.Cancelled, BookingIds = [bookingId], ActorMemberId = cancelledById },
            ct
        );
        await CalendarOutbox.EnqueueAsync(sql, tenantId, [bookingId], ct);
        tran.CommitTran();
        signal.Notify();
        BookASpaceMetrics.BookingsCancelled.Add(1);
        return true;
    }

    /// <summary>
    /// Every one of the new bookings that clashes with one that is there already, or failing that with an earlier one
    /// in the list. Bookings that touch, one ending as the next starts, don't clash.
    /// </summary>
    private static List<BookingConflict> FindConflicts(IReadOnlyList<DataBooking> bookings, IReadOnlyList<DataBooking> existing)
    {
        static bool Overlap(DataBooking a, DataBooking b) => a.FacilityId == b.FacilityId && a.StartsAt < b.EndsAt && a.EndsAt > b.StartsAt;

        var conflicts = new List<BookingConflict>();
        for (var i = 0; i < bookings.Count; i++)
        {
            var booking = bookings[i];
            var there = existing.FirstOrDefault(b => Overlap(b, booking));
            if (there is not null)
            {
                conflicts.Add(new BookingConflict(i, there.Id, null));
                continue;
            }

            var earlier = Enumerable.Range(0, i).Cast<int?>().FirstOrDefault(j => Overlap(bookings[j!.Value], booking));
            if (earlier is not null)
            {
                conflicts.Add(new BookingConflict(i, null, earlier));
            }
        }

        return conflicts;
    }
}
