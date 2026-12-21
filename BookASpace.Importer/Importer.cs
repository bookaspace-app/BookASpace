using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.CalendarSync;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Notifications;
using MySqlConnector;
using SqlSugar;
using Facility = BookASpace.WebApi.Data.Entities.Facility;
using Team = BookASpace.WebApi.Data.Entities.Team;

namespace BookASpace.Importer;

/// <summary>A facility with the teams that may book it, which the old database kept in another table.</summary>
public sealed record FacilityWithTeams(Facility Facility, List<Guid> TeamIds);

/// <summary>
/// Copies the old database into the new one, in the order that rows can refer to each other. The new tables are written with the same
/// entities the API uses, so what is imported is what the API would read.
/// </summary>
public sealed class Importer(SourceDatabase old, ISqlSugarClient db, bool dryRun, Action<string> progress, int chunkSize = Importer.ChunkSize)
{
    public const int ChunkSize = 1000;

    private readonly ImportReport _report = new();
    private readonly Ids _accounts = new("account"), _tenants = new("organization"), _teams = new("team"), _members = new("member"), _facilities = new("facility"), _bookings = new("booking");
    private readonly Dictionary<Guid, DateTimeOffset> _accountCreatedAt = [], _tenantCreatedAt = [];

    public ImportReport Run()
    {
        if (!old.ServerEnforcesReadOnly)
        {
            _report.Info("The old database cannot be put in a read-only transaction (TiDB cannot). The importer only sends SELECT, and the login should only be able to read.");
        }

        Accounts();
        Tenants();
        Teams();
        Members();
        Facilities();
        Bookings();
        CalendarConnections();
        CalendarEvents();
        Invites();
        ClaimTokens();
        TelegramLinks();
        TelegramLinkTokens();
        Roster();
        LoginCodes();
        Outbox();
        Audit();
        _report.Info("Columns that the new schema does not have are not carried over: the surrogate IDs of CalendarConnection, FacilityUnitAccess, LoginOtp and TelegramLink, and TenantId of BookingCalendarEvent and FacilityUnitAccess (it follows from the booking or the facility). They held no other information.");
        return _report;
    }

    private void Accounts() =>
        Transfer(
            new Stage<UserAccount>("accounts", "Id", old.Rows("SELECT Id, ClerkUserId, Name, Email, CreatedAt, DeletedAt FROM `UserAccount`"), r =>
            {
                var account = new UserAccount { Id = r.Id("Id"), ClerkUserId = r.Text("ClerkUserId"), Name = r.TextOrNull("Name"), Email = r.TextOrNull("Email"), CreatedAt = r.Time("CreatedAt"), DeletedAt = r.TimeOrNull("DeletedAt") };
                _accountCreatedAt[account.Id] = account.CreatedAt;
                return account;
            })
            {
                Tracked = _accounts,
                IdOf = a => a.Id,
                By = ByKey<UserAccount, Guid>(a => a.Id),
            }
        );

    private void Tenants() =>
        Transfer(
            new Stage<Tenant>("tenants", "Id", old.Rows("SELECT Id, Slug, Name, TimeZone, DefaultCountryCode, SlotMinutes, Status, DeleteAfter, RequireApproval, LegacyClaimEnabled, CreatedByUserId, CreatedAt FROM `Tenant`"), r =>
            {
                var createdAt = r.Time("CreatedAt");
                var tenant = new Tenant
                {
                    Id = r.Id("Id"),
                    Slug = r.Text("Slug"),
                    Name = r.Text("Name"),
                    TimeZone = r.Text("TimeZone"),
                    DefaultCountryCode = r.Text("DefaultCountryCode"),
                    SlotMinutes = r.Int("SlotMinutes"),
                    Status = EnumOf(r, "Status", TenantStatuses),
                    DeleteAfter = r.TimeOrNull("DeleteAfter"),
                    RequiresApproval = r.Bool("RequireApproval"),
                    IsClaimingEnabled = r.Bool("LegacyClaimEnabled"),
                    CreatedByAccountId = OptionalParent(_accounts, r.IdOrNull("CreatedByUserId"), "Tenant.CreatedByUserId", r.Text("Id")),
                    CreatedAt = createdAt,
                    UpdatedAt = createdAt,
                };
                _tenantCreatedAt[tenant.Id] = createdAt;
                return tenant;
            })
            {
                Tracked = _tenants,
                IdOf = t => t.Id,
                By = ByKey<Tenant, Guid>(t => t.Id),
            }
        );

    /// <summary>A team has no creation time in the old database: its organization's is used, so it is the same on every run.</summary>
    private void Teams() =>
        Transfer(
            new Stage<Team>("teams", "Id", old.Rows("SELECT Id, TenantId, Name FROM `Unit`"), r =>
            {
                var tenantId = Parent(_tenants, r.Id("TenantId"));
                return new Team { Id = r.Id("Id"), TenantId = tenantId, Name = r.Text("Name"), CreatedAt = _tenantCreatedAt[tenantId] };
            })
            {
                Tracked = _teams,
                IdOf = t => t.Id,
                By = ByKey<Team, Guid>(t => t.Id),
            }
        );

    private void Members() =>
        Transfer(
            new Stage<TenantMember>("members", "Id", old.Rows("SELECT Id, TenantId, UserId, DisplayName, Phone, UnitId, Role, NotificationScope, Status, LegacyChatId, CreatedAt FROM `TenantMember`"), r =>
            {
                var id = r.Id("Id");
                var createdAt = r.Time("CreatedAt");
                return new TenantMember
                {
                    Id = id,
                    TenantId = Parent(_tenants, r.Id("TenantId")),
                    AccountId = OptionalParent(_accounts, r.IdOrNull("UserId"), "TenantMember.UserId", id.ToString()),
                    DisplayName = r.Text("DisplayName"),
                    Phone = r.TextOrNull("Phone"),
                    TeamId = OptionalParent(_teams, r.IdOrNull("UnitId"), "TenantMember.UnitId", id.ToString()),
                    Role = EnumOf(r, "Role", MemberRoles),
                    NotificationScope = EnumOf(r, "NotificationScope", NotificationScopes),
                    Status = EnumOf(r, "Status", MemberStatuses),
                    LegacyTelegramChatId = r.TextOrNull("LegacyChatId"),
                    CreatedAt = createdAt,
                    UpdatedAt = createdAt,
                };
            })
            {
                Tracked = _members,
                IdOf = m => m.Id,
                By = ByKey<TenantMember, Guid>(m => m.Id),
            }
        );

    /// <summary>A facility has no creation time in the old database either. Its teams come from FacilityUnitAccess, and are counted as <c>facility_teams</c>.</summary>
    private void Facilities()
    {
        var access = old.Rows("SELECT FacilityId, UnitId FROM `FacilityUnitAccess`");
        _report.Fetched("facility_teams", access.Count);
        var facilityRows = old.Rows("SELECT Id, TenantId, Name, `Group`, AvailableToAll FROM `Facility`");
        var facilityKeys = facilityRows.Select(r => Try(() => r.Id("Id"))).OfType<Guid>().ToHashSet();
        var teamsOfFacility = new Dictionary<Guid, List<Guid>>();
        foreach (var row in access)
        {
            var facility = Try(() => row.Id("FacilityId"));
            var team = Try(() => row.Id("UnitId"));
            var reason = (facility, team) switch
            {
                (null, _) or (_, null) => "FacilityId or UnitId is not an ID",
                var (f, _) when !facilityKeys.Contains(f.Value) => $"its facility {f} is not in the old database",
                var (_, t) when !_teams.Ok.Contains(t!.Value) => _teams.Seen.Contains(t.Value) ? $"its team {t} was not imported" : $"its team {t} is not in the old database",
                _ => null,
            };
            if (reason is not null)
            {
                _report.Fail("facility_teams", $"{facility}/{team}", reason);
            }
            else
            {
                if (!teamsOfFacility.TryGetValue(facility!.Value, out var teams))
                {
                    teamsOfFacility[facility.Value] = teams = [];
                }

                if (!teams.Contains(team!.Value))
                {
                    teams.Add(team.Value);
                }
            }
        }

        Transfer(
            new Stage<FacilityWithTeams>("facilities", "Id", facilityRows, r =>
            {
                var id = r.Id("Id");
                var tenantId = Parent(_tenants, r.Id("TenantId"));
                var createdAt = _tenantCreatedAt[tenantId];
                var facility = new Facility { Id = id, TenantId = tenantId, Name = r.Text("Name"), Category = r.TextOrNull("Group"), IsAvailableToAll = r.Bool("AvailableToAll"), CreatedAt = createdAt, UpdatedAt = createdAt };
                return new FacilityWithTeams(facility, teamsOfFacility.GetValueOrDefault(id, []).Order().ToList());
            })
            {
                Tracked = _facilities,
                IdOf = f => f.Facility.Id,
                By = new Lookup<FacilityWithTeams>(f => f.Facility.Id, FindFacilities),
                Save = SaveFacility,
                OnOutcome = (facility, existing, outcome) =>
                {
                    foreach (var team in facility.TeamIds)
                    {
                        _report.Record("facility_teams", outcome == Outcome.Skipped || existing?.TeamIds.Contains(team) == true ? Outcome.Skipped : Outcome.Created);
                    }
                },
            }
        );

        foreach (var (facility, teams) in teamsOfFacility.Where(f => !_facilities.Ok.Contains(f.Key)))
        {
            foreach (var team in teams)
            {
                _report.Fail("facility_teams", $"{facility}/{team}", $"its facility {facility} was not imported");
            }
        }
    }

    private List<FacilityWithTeams> FindFacilities(List<FacilityWithTeams> all)
    {
        var ids = all.Select(f => f.Facility.Id).ToArray();
        var facilities = db.Queryable<Facility>().In(f => f.Id, ids).ToList();
        var links = db.Queryable<FacilityTeam>().In(l => l.FacilityId, ids).ToList().ToLookup(l => l.FacilityId);
        return facilities.Select(f => new FacilityWithTeams(f, links[f.Id].Select(l => l.TeamId).Order().ToList())).ToList();
    }

    private void SaveFacility(FacilityWithTeams value, FacilityWithTeams? existing)
    {
        Upsert(value.Facility, existing?.Facility);
        db.Deleteable<FacilityTeam>().Where(l => l.FacilityId == value.Facility.Id).ExecuteCommand();
        if (value.TeamIds.Count > 0)
        {
            db.Insertable(value.TeamIds.Select(team => new FacilityTeam { FacilityId = value.Facility.Id, TeamId = team }).ToList()).ExecuteCommand();
        }
    }

    private void Bookings() =>
        Transfer(
            new Stage<Booking>("bookings", "Id", old.Rows("SELECT Id, TenantId, FacilityId, StartUtc, EndUtc, Conduct, Description, PocName, PocPhone, BookedByMemberId, UpdatedByMemberId, UnitId, BatchId, Revision, CreatedAt, UpdatedAt, CancelledAt, CancelledByMemberId FROM `Booking`"), r =>
            {
                var id = r.Id("Id");
                var title = r.Text("Conduct");
                if (title.Length > BookingRules.MaxTitleLength)
                {
                    _report.Note($"Booking.Conduct is longer than the {BookingRules.MaxTitleLength} characters the API allows, cut to fit", id.ToString());
                    title = title[..BookingRules.MaxTitleLength];
                }

                return new Booking
                {
                    Id = id,
                    TenantId = Parent(_tenants, r.Id("TenantId")),
                    FacilityId = Parent(_facilities, r.Id("FacilityId")),
                    StartsAt = r.Time("StartUtc"),
                    EndsAt = r.Time("EndUtc"),
                    Title = title,
                    Description = r.TextOrNull("Description"),
                    ContactName = r.TextOrNull("PocName"),
                    ContactPhone = r.TextOrNull("PocPhone"),
                    BookedByMemberId = Parent(_members, r.Id("BookedByMemberId")),
                    UpdatedByMemberId = OptionalParent(_members, r.IdOrNull("UpdatedByMemberId"), "Booking.UpdatedByMemberId", id.ToString()),
                    CancelledByMemberId = OptionalParent(_members, r.IdOrNull("CancelledByMemberId"), "Booking.CancelledByMemberId", id.ToString()),
                    TeamId = OptionalParent(_teams, r.IdOrNull("UnitId"), "Booking.UnitId", id.ToString()),
                    BatchId = r.IdOrNull("BatchId"),
                    Revision = r.Int("Revision"),
                    CreatedAt = r.Time("CreatedAt"),
                    UpdatedAt = r.Time("UpdatedAt"),
                    CancelledAt = r.TimeOrNull("CancelledAt"),
                };
            })
            {
                Tracked = _bookings,
                IdOf = b => b.Id,
                By = ByKey<Booking, Guid>(b => b.Id),
            }
        );

    private void CalendarConnections() =>
        Transfer(
            new Stage<CalendarConnection>("calendar_connections", "TenantId", old.Rows("SELECT TenantId, CalendarId, Status, LastError, VerificationCodeHash, VerificationExpiresAt, CreatedAt FROM `CalendarConnection`"), r => new CalendarConnection
            {
                TenantId = Parent(_tenants, r.Id("TenantId")),
                CalendarId = r.Text("CalendarId"),
                Status = EnumOf(r, "Status", CalendarStatuses),
                LastError = r.TextOrNull("LastError"),
                VerificationCodeHash = r.TextOrNull("VerificationCodeHash"),
                VerificationExpiresAt = r.TimeOrNull("VerificationExpiresAt"),
                CreatedAt = r.Time("CreatedAt"),
            })
            {
                By = ByKey<CalendarConnection, Guid>(c => c.TenantId),
            }
        );

    private void CalendarEvents() =>
        Transfer(
            new Stage<BookingCalendarEvent>("booking_calendar_events", "BookingId", old.Rows("SELECT BookingId, CalendarId, EventId, SyncedRevision, SyncedAt FROM `BookingCalendarEvent`"), r => new BookingCalendarEvent
            {
                BookingId = Parent(_bookings, r.Id("BookingId")),
                CalendarId = r.Text("CalendarId"),
                EventId = r.Text("EventId"),
                SyncedRevision = r.Int("SyncedRevision"),
                SyncedAt = r.Time("SyncedAt"),
            })
            {
                By = ByKey<BookingCalendarEvent, Guid>(e => e.BookingId),
            }
        );

    private void Invites() =>
        Transfer(
            new Stage<TenantInvite>("invites", "Id", old.Rows("SELECT Id, TenantId, TokenHash, Role, UnitId, ExpiresAt, MaxUses, Uses, RevokedAt, CreatedByMemberId, CreatedAt FROM `TenantInvite`"), r =>
            {
                var id = r.Id("Id");
                return new TenantInvite
                {
                    Id = id,
                    TenantId = Parent(_tenants, r.Id("TenantId")),
                    TokenHash = r.Text("TokenHash"),
                    Role = EnumOf(r, "Role", MemberRoles),
                    TeamId = OptionalParent(_teams, r.IdOrNull("UnitId"), "TenantInvite.UnitId", id.ToString()),
                    ExpiresAt = r.Time("ExpiresAt"),
                    MaxUses = r.Int("MaxUses"),
                    Uses = r.Int("Uses"),
                    RevokedAt = r.TimeOrNull("RevokedAt"),
                    CreatedByMemberId = OptionalParent(_members, r.IdOrNull("CreatedByMemberId"), "TenantInvite.CreatedByMemberId", id.ToString()),
                    CreatedAt = r.Time("CreatedAt"),
                };
            })
            {
                By = ByKey<TenantInvite, Guid>(i => i.Id),
            }
        );

    private void ClaimTokens() =>
        Transfer(
            new Stage<MemberClaimToken>("member_claim_tokens", "Id", old.Rows("SELECT Id, UserId, TenantId, TokenHash, ExpiresAt, UsedAt FROM `MemberClaimToken`"), r => new MemberClaimToken
            {
                Id = r.Id("Id"),
                AccountId = Parent(_accounts, r.Id("UserId")),
                TenantId = Parent(_tenants, r.Id("TenantId")),
                TokenHash = r.Text("TokenHash"),
                ExpiresAt = r.Time("ExpiresAt"),
                UsedAt = r.TimeOrNull("UsedAt"),
            })
            {
                By = ByKey<MemberClaimToken, Guid>(t => t.Id),
            }
        );

    /// <summary>A TelegramLink row that has a chat is a link. One that has neither a chat nor a token has nothing to carry over.</summary>
    private void TelegramLinks()
    {
        foreach (var row in old.Rows("SELECT UserId FROM `TelegramLink` WHERE ChatId IS NULL AND TokenHash IS NULL"))
        {
            _report.Note("TelegramLink rows with neither a chat nor a token, not carried over", row.Text("UserId"));
        }

        Transfer(
            new Stage<TelegramLink>("telegram_links", "UserId", old.Rows("SELECT UserId, ChatId, LinkedAt FROM `TelegramLink` WHERE ChatId IS NOT NULL"), r =>
            {
                var account = Parent(_accounts, r.Id("UserId"));
                var linkedAt = r.TimeOrNull("LinkedAt");
                if (linkedAt is null)
                {
                    _report.Note("TelegramLink.LinkedAt is empty, the time the account was made is used", account.ToString());
                }

                return new TelegramLink { AccountId = account, ChatId = r.Text("ChatId"), LinkedAt = linkedAt ?? _accountCreatedAt[account] };
            })
            {
                By = ByKey<TelegramLink, Guid>(l => l.AccountId),
            }
        );
    }

    /// <summary>A pending token is kept even when it has expired: the API ignores it, and replaces it with the next one the person asks for.</summary>
    private void TelegramLinkTokens() =>
        Transfer(
            new Stage<TelegramLinkToken>("telegram_link_tokens", "UserId", old.Rows("SELECT UserId, TokenHash, TokenExpiresAt FROM `TelegramLink` WHERE TokenHash IS NOT NULL"), r => new TelegramLinkToken
            {
                AccountId = Parent(_accounts, r.Id("UserId")),
                TokenHash = r.Text("TokenHash"),
                ExpiresAt = r.Time("TokenExpiresAt"),
            })
            {
                By = ByKey<TelegramLinkToken, Guid>(t => t.AccountId),
            }
        );

    private void Roster() =>
        Transfer(
            new Stage<RosterEntry>("roster_entries", "Id", old.Rows("SELECT Id, TenantId, Name, Unit, Phone FROM `RosterEntry`"), r => new RosterEntry
            {
                Id = r.Id("Id"),
                TenantId = Parent(_tenants, r.Id("TenantId")),
                Name = r.Text("Name"),
                TeamName = r.TextOrNull("Unit"),
                Phone = r.Text("Phone"),
            })
            {
                By = ByKey<RosterEntry, Guid>(e => e.Id),
            }
        );

    /// <summary>One code for each phone, the newest. The codes last minutes, so they are only carried over so that a person who asked for one just before the switch can still use it.</summary>
    private void LoginCodes()
    {
        var all = old.Rows("SELECT Phone, CodeHash, CreatedAt FROM `LoginOtp`");
        var newest = all.GroupBy(r => r.Text("Phone")).Select(g => g.MaxBy(r => r.Time("CreatedAt"))!).ToList();
        var superseded = all.Where(r => !newest.Contains(r)).ToList();
        foreach (var row in superseded)
        {
            _report.Note("LoginOtp rows that a newer code for the same phone replaced, not carried over", row.Text("Phone"));
            _report.Record("login_codes", Outcome.Skipped);
        }

        _report.Fetched("login_codes", superseded.Count);
        Transfer(
            new Stage<LoginCode>("login_codes", "Phone", newest, r => new LoginCode { Phone = r.Text("Phone"), CodeHash = r.Text("CodeHash"), CreatedAt = r.Time("CreatedAt") })
            {
                By = ByKey<LoginCode, string>(c => c.Phone),
            }
        );
    }

    /// <summary>
    /// Messages that are not done are carried over, with their payload in the shape the handlers read, to be sent by the new system. Messages that are
    /// done, given up on or skipped are history: they are not carried over, but one that was carried over while it was pending and has been done since
    /// is brought up to date, so that a later run does not leave it to be sent twice. A lease held by the old system is dropped.
    /// </summary>
    private void Outbox()
    {
        foreach (var row in old.Rows("SELECT Status, COUNT(*) AS Total FROM `OutboxMessage` WHERE Status <> 1 GROUP BY Status"))
        {
            var name = OutboxStatuses.TryGetValue(row.Int("Status"), out var status) ? status.ToString() : "unknown";
            _report.Info($"{row.Int("Total")} OutboxMessage rows are {name}: history, carried over only if an earlier run carried them over while they were pending");
        }

        Transfer(
            new Stage<OutboxMessage>("outbox_messages", "Id", old.Rows("SELECT Id, TenantId, Type, Payload, Status, Attempts, NextAttemptAt, CreatedAt, CompletedAt, LastError FROM `OutboxMessage`"), r =>
            {
                var id = r.Id("Id");
                var type = r.Text("Type");
                return new OutboxMessage
                {
                    Id = id,
                    TenantId = Parent(_tenants, r.Id("TenantId")),
                    Type = type,
                    Payload = OutboxPayload(type, r.Text("Payload"), id.ToString()),
                    Status = EnumOf(r, "Status", OutboxStatuses),
                    Attempts = r.Int("Attempts"),
                    NextAttemptAt = r.Time("NextAttemptAt"),
                    CreatedAt = r.Time("CreatedAt"),
                    CompletedAt = r.TimeOrNull("CompletedAt"),
                    LastError = r.TextOrNull("LastError"),
                };
            })
            {
                By = ByKey<OutboxMessage, Guid>(m => m.Id),
                CreateIf = m => m.Status == OutboxStatus.Pending,
                // The database keeps a JSON column in its own text form, so the payloads are compared as JSON
                Fingerprint = m =>
                {
                    var json = JsonSerializer.SerializeToNode(m)!.AsObject();
                    json["Payload"] = Sorted(JsonNode.Parse(m.Payload));
                    return json.ToJsonString();
                },
            }
        );
    }

    private void Audit() =>
        Transfer(
            new Stage<AuditEntry>("audit_entries", "Id", old.Rows("SELECT Id, TenantId, ActorMemberId, Action, TargetType, TargetId, Summary, At FROM `AuditEntry`"), r =>
            {
                var id = r.Id("Id");
                Guid? target = null;
                if (r.TextOrNull("TargetId") is { } text)
                {
                    if (Guid.TryParse(text, out var parsed))
                    {
                        target = parsed;
                    }
                    else
                    {
                        _report.Note("AuditEntry.TargetId is not an ID, set to none", id.ToString());
                    }
                }

                var action = r.Text("Action");
                var targetType = r.TextOrNull("TargetType");
                if (action.StartsWith("unit.", StringComparison.Ordinal))
                {
                    _report.Note("AuditEntry.Action says unit, as the old system called teams, changed to team", id.ToString());
                    action = "team." + action["unit.".Length..];
                    targetType = targetType?.Equals("unit", StringComparison.OrdinalIgnoreCase) == true ? "team" : targetType;
                }

                return new AuditEntry
                {
                    Id = id,
                    TenantId = Parent(_tenants, r.Id("TenantId")),
                    ActorMemberId = OptionalParent(_members, r.IdOrNull("ActorMemberId"), "AuditEntry.ActorMemberId", id.ToString()),
                    Action = action,
                    TargetType = targetType,
                    TargetId = target,
                    Summary = r.Text("Summary"),
                    OccurredAt = r.Time("At"),
                };
            })
            {
                By = ByKey<AuditEntry, Guid>(a => a.Id),
            }
        );

    // The payloads are written as the handlers read them: made with the classes the handlers use, from the old property names

    private string OutboxPayload(string type, string text, string key)
    {
        JsonObject old;
        try
        {
            old = JsonNode.Parse(text) as JsonObject ?? throw new Rejected("the payload is not a JSON object");
        }
        catch (JsonException)
        {
            throw new Rejected("the payload is not a JSON object");
        }

        try
        {
            switch (type)
            {
                case TelegramBookingNotifier.MessageType:
                    return JsonSerializer.Serialize(new TelegramBookingPayload
                    {
                        Change = Field(old, "Change") is { } change ? (change.GetValueKind() == JsonValueKind.String ? Enum.Parse<BookingChange>(change.GetValue<string>()) : (BookingChange)change.GetValue<int>()) : throw new Rejected("the payload has no Change"),
                        BookingIds = List(old, "BookingIds"),
                        ActorMemberId = Field(old, "ActorMemberId") is { } actor ? Guid.Parse(actor.GetValue<string>()) : throw new Rejected("the payload has no ActorMemberId"),
                        PreviousStartUtc = Field(old, "PreviousStartUtc") is { } start ? Instant(start) : null,
                        PreviousEndUtc = Field(old, "PreviousEndUtc") is { } end ? Instant(end) : null,
                        Delivered = List(old, "Delivered"),
                    });
                case CalendarOutbox.MessageType:
                    return JsonSerializer.Serialize(new CalendarBookingPayload
                    {
                        BookingId = Field(old, "BookingId") is { } booking ? Guid.Parse(booking.GetValue<string>()) : throw new Rejected("the payload has no BookingId"),
                        Force = Field(old, "Force")?.GetValue<bool>() ?? false,
                    });
                default:
                    _report.Note("OutboxMessage of a type that this importer does not know, the payload is kept as it was", key);
                    return old.ToJsonString();
            }
        }
        catch (Exception e) when (e is FormatException or InvalidOperationException or ArgumentException)
        {
            throw new Rejected("the payload has a value of the wrong kind");
        }
    }

    /// <summary>The property as the old system named it (<c>BookingIds</c>), or with a lower-case first letter.</summary>
    private static JsonValue? Field(JsonObject json, string name) =>
        (json[name] ?? json[char.ToLowerInvariant(name[0]) + name[1..]]) as JsonValue;

    private static List<Guid> List(JsonObject json, string name) =>
        (json[name] ?? json[char.ToLowerInvariant(name[0]) + name[1..]]) is JsonArray array ? array.Select(item => Guid.Parse(item!.GetValue<string>())).ToList() : [];

    private static DateTimeOffset Instant(JsonValue value) =>
        DateTimeOffset.Parse(value.GetValue<string>(), System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.AssumeUniversal);

    private static JsonNode? Sorted(JsonNode? node) =>
        node switch
        {
            JsonObject obj => new JsonObject(obj.OrderBy(p => p.Key, StringComparer.Ordinal).Select(p => KeyValuePair.Create(p.Key, Sorted(p.Value)))),
            JsonArray array => new JsonArray(array.Select(Sorted).ToArray()),
            _ => node?.DeepClone(),
        };

    // Parents: a row whose required parent is not there fails, and one whose optional parent is not there loses the reference

    private static Guid Parent(Ids ids, Guid id) =>
        ids.Ok.Contains(id) ? id : throw new Rejected(ids.Seen.Contains(id) ? $"its {ids.Name} {id} was not imported" : $"its {ids.Name} {id} is not in the old database");

    private Guid? OptionalParent(Ids ids, Guid? id, string column, string key)
    {
        if (id is null || ids.Ok.Contains(id.Value))
        {
            return id;
        }

        _report.Note($"{column}: its {ids.Name} {(ids.Seen.Contains(id.Value) ? "was not imported" : "is not in the old database")}, set to none", key);
        return null;
    }

    private static E EnumOf<E>(SourceRow row, string column, Dictionary<int, E> values) =>
        values.TryGetValue(row.Int(column), out var value) ? value : throw new Rejected($"{column} has the value {row.Int(column)}, which the old system did not use");

    private static T? Try<T>(Func<T> read)
        where T : struct
    {
        try
        {
            return read();
        }
        catch (Rejected)
        {
            return null;
        }
    }

    // The new tables

    /// <summary>How rows are matched with the ones the new database has: by key, and found in one query for a chunk.</summary>
    private sealed record Lookup<T>(Func<T, object> Key, Func<List<T>, List<T>> Find);

    private Lookup<T> ByKey<T, K>(System.Linq.Expressions.Expression<Func<T, object>> column)
        where T : class, new()
    {
        var key = column.Compile();
        return new Lookup<T>(key, all => db.Queryable<T>().In(column, all.Select(row => (K)key(row)).ToArray()).ToList());
    }

    private void Upsert<T>(T value, T? existing)
        where T : class
    {
        if (existing is null)
        {
            db.InsertableByObject(value).ExecuteCommand();
        }
        else
        {
            db.UpdateableByObject(value).ExecuteCommand();
        }
    }

    // The transfer of one table: in chunks, each looked up once and written in one transaction, and a chunk that fails is tried again in halves

    private sealed class Ids(string name)
    {
        public string Name { get; } = name;
        public HashSet<Guid> Seen { get; } = [];
        public HashSet<Guid> Ok { get; } = [];
    }

    private sealed class Stage<T>(string table, string keyColumn, IReadOnlyList<SourceRow> rows, Func<SourceRow, T> map)
        where T : class
    {
        public string Table { get; } = table;
        public string KeyColumn { get; } = keyColumn;
        public IReadOnlyList<SourceRow> Rows { get; } = rows;
        public Func<SourceRow, T> Map { get; } = map;
        public Ids? Tracked { get; init; }
        public Func<T, Guid>? IdOf { get; init; }
        public required Lookup<T> By { get; init; }
        public Action<T, T?>? Save { get; init; }
        public Func<T, string>? Fingerprint { get; init; }
        /// <summary>Whether a row that is not in the new database is added. Those that are there are always brought up to date.</summary>
        public Func<T, bool> CreateIf { get; init; } = _ => true;
        public Action<T, T?, Outcome>? OnOutcome { get; init; }
    }

    private sealed record Planned<T>(string Key, T Value, T? Existing);

    private void Transfer<T>(Stage<T> stage)
        where T : class
    {
        _report.Fetched(stage.Table, stage.Rows.Count);
        progress($"{stage.Table}: {stage.Rows.Count}");
        if (stage.Tracked is not null)
        {
            foreach (var row in stage.Rows)
            {
                if (Try(() => row.Id(stage.KeyColumn)) is { } id)
                {
                    stage.Tracked.Seen.Add(id);
                }
            }
        }

        var before = _report[stage.Table];
        var (created, updated, skipped, failed) = (before.Created, before.Updated, before.Skipped, before.Failed);
        var fingerprint = stage.Fingerprint ?? (value => JsonSerializer.Serialize(value));

        foreach (var chunk in stage.Rows.Chunk(chunkSize))
        {
            var mapped = new List<(string Key, T Value)>();
            foreach (var row in chunk)
            {
                var key = row.TextOrNull(stage.KeyColumn) ?? "?";
                try
                {
                    mapped.Add((key, stage.Map(row)));
                }
                catch (Rejected e)
                {
                    _report.Fail(stage.Table, key, e.Reason);
                }
            }

            var existingByKey = stage.By.Find(mapped.Select(m => m.Value).ToList()).ToDictionary(stage.By.Key);
            var toWrite = new List<Planned<T>>();
            foreach (var (key, value) in mapped)
            {
                var existing = existingByKey.GetValueOrDefault(stage.By.Key(value));
                if (existing is not null && fingerprint(existing) == fingerprint(value))
                {
                    Finish(stage, value, existing, Outcome.Skipped);
                }
                else if (existing is null && !stage.CreateIf(value))
                {
                    Finish(stage, value, existing, Outcome.Skipped, remember: false);
                }
                else
                {
                    toWrite.Add(new Planned<T>(key, value, existing));
                }
            }

            if (dryRun)
            {
                toWrite.ForEach(p => Finish(stage, p.Value, p.Existing, p.Existing is null ? Outcome.Created : Outcome.Updated));
            }
            else
            {
                Write(stage, toWrite);
            }
        }

        var c = _report[stage.Table];
        progress($"  {stage.Table}: {c.Created - created} created, {c.Updated - updated} updated, {c.Skipped - skipped} skipped, {c.Failed - failed} failed");
    }

    private void Write<T>(Stage<T> stage, List<Planned<T>> planned)
        where T : class
    {
        if (planned.Count == 0)
        {
            return;
        }

        try
        {
            using var transaction = new Database(db).BeginTransaction();
            foreach (var p in planned)
            {
                (stage.Save ?? Upsert<T>)(p.Value, p.Existing);
            }

            transaction.Commit();
        }
        catch (Exception e) when (IsRowProblem(e))
        {
            if (planned.Count == 1)
            {
                _report.Fail(stage.Table, planned[0].Key, Describe(e));
            }
            else
            {
                var half = planned.Count / 2;
                Write(stage, planned[..half]);
                Write(stage, planned[half..]);
            }

            return;
        }

        planned.ForEach(p => Finish(stage, p.Value, p.Existing, p.Existing is null ? Outcome.Created : Outcome.Updated));
    }

    private void Finish<T>(Stage<T> stage, T value, T? existing, Outcome outcome, bool remember = true)
        where T : class
    {
        _report.Record(stage.Table, outcome);
        if (remember && stage.Tracked is not null)
        {
            stage.Tracked.Ok.Add(stage.IdOf!(value));
        }

        stage.OnOutcome?.Invoke(value, existing, outcome);
    }

    /// <summary>What the database refused one row for (not the database being gone, which stops the run).</summary>
    private static bool IsRowProblem(Exception e) => Causes(e).OfType<MySqlException>().Any(m => RowProblems.Contains(m.ErrorCode));

    private static readonly HashSet<MySqlErrorCode> RowProblems =
    [
        MySqlErrorCode.DuplicateKeyEntry,
        MySqlErrorCode.DuplicateKey,
        MySqlErrorCode.NoReferencedRow,
        MySqlErrorCode.NoReferencedRow2,
        MySqlErrorCode.RowIsReferenced,
        MySqlErrorCode.RowIsReferenced2,
        MySqlErrorCode.DataTooLong,
        MySqlErrorCode.WarningDataOutOfRange,
        MySqlErrorCode.TruncatedWrongValue,
        MySqlErrorCode.TruncatedWrongValueForField,
        MySqlErrorCode.ColumnCannotBeNull,
        (MySqlErrorCode)3819,
    ];

    private static IEnumerable<Exception> Causes(Exception e)
    {
        for (var cause = e; cause is not null; cause = cause.InnerException!)
        {
            yield return cause;
        }
    }

    /// <summary>Why, without the values: a row has phone numbers and names in it, and the report is read by more people than the database.</summary>
    private static string Describe(Exception e)
    {
        var sql = Causes(e).OfType<MySqlException>().First(m => RowProblems.Contains(m.ErrorCode));
        if (sql.ErrorCode is MySqlErrorCode.DuplicateKeyEntry or MySqlErrorCode.DuplicateKey)
        {
            var index = Regex.Match(sql.Message, "for key '([^']+)'").Groups[1].Value;
            return "a value that has to be unique is used by another row" + (index.Length > 0 ? $" ({index})" : "");
        }

        var constraint = Regex.Match(sql.Message, "CONSTRAINT `([^`]+)`").Groups[1].Value;
        return $"the new database refused it (error {sql.Number}{(constraint.Length > 0 ? $", {constraint}" : "")})";
    }

    // The integers the old system stored, from its IntEnums (the commit before the schema was redesigned)
    private static readonly Dictionary<int, TenantStatus> TenantStatuses = new() { [1] = TenantStatus.Active, [2] = TenantStatus.Suspended, [3] = TenantStatus.PendingDeletion };
    private static readonly Dictionary<int, MemberRole> MemberRoles = new() { [1] = MemberRole.Member, [2] = MemberRole.Admin };
    private static readonly Dictionary<int, NotificationScope> NotificationScopes = new() { [0] = NotificationScope.None, [1] = NotificationScope.Team, [2] = NotificationScope.All };
    private static readonly Dictionary<int, MemberStatus> MemberStatuses = new() { [1] = MemberStatus.Active, [2] = MemberStatus.Pending, [3] = MemberStatus.Unclaimed, [4] = MemberStatus.Removed };
    private static readonly Dictionary<int, CalendarConnectionStatus> CalendarStatuses = new()
    {
        [1] = CalendarConnectionStatus.Active,
        [2] = CalendarConnectionStatus.Failed,
        [3] = CalendarConnectionStatus.Disabled,
        [4] = CalendarConnectionStatus.Pending,
    };
    private static readonly Dictionary<int, OutboxStatus> OutboxStatuses = new() { [1] = OutboxStatus.Pending, [2] = OutboxStatus.Done, [3] = OutboxStatus.Dead, [4] = OutboxStatus.Skipped };
}
