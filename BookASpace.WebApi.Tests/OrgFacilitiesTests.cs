using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tests.Data;
using BookASpace.WebApi.Tests.Helpers;
using DataBooking = BookASpace.WebApi.Data.Entities.Booking;
using DataFacility = BookASpace.WebApi.Data.Entities.Facility;

namespace BookASpace.WebApi.Tests;

/// <summary>The facilities of an organization, and which teams can book them.</summary>
public class OrgFacilitiesTests
{
    [ClassDataSource<ClerkBookASpaceApiFactory>]
    public required ClerkBookASpaceApiFactory Factory { get; init; }

    private static async Task<Guid> MakeAsync(HttpClient admin, string slug, object body)
    {
        var response = await admin.PostAsJsonAsync($"/t/{slug}/facilities", body);
        await Assert.That(response).HasStatus(HttpStatusCode.Created);
        return (await response.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("id").GetGuid();
    }

    private List<Guid> AccessOf(Guid facilityId) => Factory.Db.Queryable<FacilityTeamAccess>().Where(a => a.FacilityId == facilityId).Select(a => a.TeamId).ToList();

    [Test]
    public async Task An_admin_makes_a_facility_that_is_open_to_everyone_or_to_some_teams()
    {
        var org = await Factory.CreateOrgAsync();
        var alpha = org.AddTeam("Alpha");
        var bravo = org.AddTeam("Bravo");

        var open = await MakeAsync(org.Admin, org.Slug, new { name = "Courtyard", category = "Outdoor", availableToAll = true, teamIds = Array.Empty<Guid>() });
        var limited = await MakeAsync(org.Admin, org.Slug, new { name = " Gym ", availableToAll = false, teamIds = new[] { alpha, bravo, alpha } });

        var listed = await org.Admin.GetFromJsonAsync<JsonElement>($"/t/{org.Slug}/facilities");
        var byName = listed.EnumerateArray().ToDictionary(f => f.GetProperty("name").GetString()!);
        await Assert.That(byName.Keys).IsEquivalentTo(["Gym", "Courtyard"]);
        await Assert.That(byName["Courtyard"].GetProperty("availableToAll").GetBoolean()).IsTrue();
        await Assert.That(byName["Courtyard"].GetProperty("category").GetString()).IsEqualTo("Outdoor");
        await Assert.That(byName["Gym"].GetProperty("teamIds").EnumerateArray().Select(u => u.GetGuid())).IsEquivalentTo([alpha, bravo]);
        await Assert.That(AccessOf(limited)).IsEquivalentTo([alpha, bravo]);
        await Assert.That(AccessOf(open)).IsEmpty();
    }

    [Test]
    public async Task Changing_a_facility_replaces_who_can_book_it()
    {
        var org = await Factory.CreateOrgAsync();
        var alpha = org.AddTeam("Alpha");
        var bravo = org.AddTeam("Bravo");
        var id = await MakeAsync(org.Admin, org.Slug, new { name = "Gym", availableToAll = false, teamIds = new[] { alpha } });

        var toBravo = await org.Admin.PutAsJsonAsync($"/t/{org.Slug}/facilities/{id}", new { name = "Gym 2", category = "Indoor", availableToAll = false, teamIds = new[] { bravo } });
        await Assert.That(toBravo).HasStatus(HttpStatusCode.OK);
        await Assert.That(AccessOf(id)).IsEquivalentTo([bravo]);

        var toAll = await org.Admin.PutAsJsonAsync($"/t/{org.Slug}/facilities/{id}", new { name = "Gym 2", availableToAll = true, teamIds = Array.Empty<Guid>() });
        await Assert.That(toAll).HasStatus(HttpStatusCode.OK);
        var stored = Factory.Db.Queryable<DataFacility>().First(f => f.Id == id);
        await Assert.That(stored.AvailableToAll).IsTrue();
        await Assert.That(stored.Category).IsNull();
        await Assert.That(AccessOf(id)).IsEmpty();
    }

    [Test]
    public async Task What_will_not_do_is_refused_and_changes_nothing()
    {
        var org = await Factory.CreateOrgAsync();
        var alpha = org.AddTeam("Alpha");
        var id = await MakeAsync(org.Admin, org.Slug, new { name = "Gym", availableToAll = false, teamIds = new[] { alpha } });

        var noName = await org.Admin.PostAsJsonAsync($"/t/{org.Slug}/facilities", new { name = " ", availableToAll = true, teamIds = Array.Empty<Guid>() });
        var both = await org.Admin.PutAsJsonAsync($"/t/{org.Slug}/facilities/{id}", new { name = "Gym", availableToAll = true, teamIds = new[] { alpha } });
        var duplicate = await org.Admin.PostAsJsonAsync($"/t/{org.Slug}/facilities", new { name = "Gym", availableToAll = true, teamIds = Array.Empty<Guid>() });

        await Assert.That(noName).HasStatus(HttpStatusCode.BadRequest);
        await Assert.That(both).HasStatus(HttpStatusCode.BadRequest);
        await Assert.That(duplicate).HasStatus(HttpStatusCode.Conflict);
        await Assert.That(await duplicate.Content.ReadAsStringAsync()).Contains("facility-exists");
        await Assert.That(Factory.Db.Queryable<DataFacility>().Count(f => f.TenantId == org.TenantId)).IsEqualTo(1);
        await Assert.That(Factory.Db.Queryable<DataFacility>().First(f => f.Id == id).AvailableToAll).IsFalse();
        await Assert.That(AccessOf(id)).IsEquivalentTo([alpha]);
    }

    [Test]
    public async Task A_team_of_another_organization_cannot_be_given_access()
    {
        var org = await Factory.CreateOrgAsync();
        var other = await Factory.CreateOrgAsync();
        var theirs = other.AddTeam("Theirs");
        var mine = org.AddTeam("Mine");
        var id = await MakeAsync(org.Admin, org.Slug, new { name = "Gym", availableToAll = false, teamIds = new[] { mine } });

        var create = await org.Admin.PostAsJsonAsync($"/t/{org.Slug}/facilities", new { name = "Hall", availableToAll = false, teamIds = new[] { theirs } });
        var change = await org.Admin.PutAsJsonAsync($"/t/{org.Slug}/facilities/{id}", new { name = "Gym", availableToAll = false, teamIds = new[] { mine, theirs } });

        await Assert.That(create).HasStatus(HttpStatusCode.BadRequest);
        await Assert.That(await create.Content.ReadAsStringAsync()).Contains("team-unknown");
        await Assert.That(change).HasStatus(HttpStatusCode.BadRequest);
        await Assert.That(Factory.Db.Queryable<DataFacility>().Count(f => f.TenantId == org.TenantId)).IsEqualTo(1);
        await Assert.That(AccessOf(id)).IsEquivalentTo([mine]);
        await Assert.That(Factory.Db.Queryable<FacilityTeamAccess>().Any(a => a.TeamId == theirs)).IsFalse();
    }

    [Test]
    public async Task A_facility_nothing_was_booked_on_is_deleted_with_who_could_book_it_and_one_that_was_is_kept()
    {
        var org = await Factory.CreateOrgAsync();
        var alpha = org.AddTeam("Alpha");
        var unused = await MakeAsync(org.Admin, org.Slug, new { name = "Unused", availableToAll = false, teamIds = new[] { alpha } });
        var used = await MakeAsync(org.Admin, org.Slug, new { name = "Used", availableToAll = true, teamIds = Array.Empty<Guid>() });
        var (_, memberId) = await org.AddMemberAsync();
        // A booking that was cancelled is still one, as it is kept
        Factory.Db.Insertable(
                new DataBooking
                {
                    Id = Guid.NewGuid(),
                    TenantId = org.TenantId,
                    FacilityId = used,
                    StartUtc = DateTimeOffset.UtcNow.AddDays(-1),
                    EndUtc = DateTimeOffset.UtcNow.AddDays(-1).AddHours(1),
                    Title = "Lesson",
                    BookedByMemberId = memberId,
                    CancelledAt = DateTimeOffset.UtcNow,
                }
            )
            .ExecuteCommand();

        var keeps = await org.Admin.DeleteAsync($"/t/{org.Slug}/facilities/{used}");
        var goes = await org.Admin.DeleteAsync($"/t/{org.Slug}/facilities/{unused}");

        await Assert.That(keeps).HasStatus(HttpStatusCode.Conflict);
        await Assert.That(await keeps.Content.ReadAsStringAsync()).Contains("facility-in-use");
        await Assert.That(goes).HasStatus(HttpStatusCode.NoContent);
        await Assert.That(Factory.Db.Queryable<DataFacility>().Where(f => f.TenantId == org.TenantId).Select(f => f.Name).ToList()).IsEquivalentTo(["Used"]);
        await Assert.That(Factory.Db.Queryable<FacilityTeamAccess>().Any(a => a.FacilityId == unused)).IsFalse();
    }

    [Test]
    public async Task Only_admins_manage_facilities()
    {
        var org = await Factory.CreateOrgAsync();
        var (member, _) = await org.AddMemberAsync();
        var id = await MakeAsync(org.Admin, org.Slug, new { name = "Gym", availableToAll = true, teamIds = Array.Empty<Guid>() });
        var body = new { name = "Mine", availableToAll = true, teamIds = Array.Empty<Guid>() };

        var responses = new[]
        {
            await member.GetAsync($"/t/{org.Slug}/facilities"),
            await member.PostAsJsonAsync($"/t/{org.Slug}/facilities", body),
            await member.PutAsJsonAsync($"/t/{org.Slug}/facilities/{id}", body),
            await member.DeleteAsync($"/t/{org.Slug}/facilities/{id}"),
        };

        await Assert.That(responses.Select(r => r.StatusCode).Distinct()).IsEquivalentTo([HttpStatusCode.Forbidden]);
        await Assert.That(Factory.Db.Queryable<DataFacility>().Where(f => f.TenantId == org.TenantId).Select(f => f.Name).ToList()).IsEquivalentTo(["Gym"]);
    }

    [Test]
    public async Task A_facility_of_another_organization_is_not_seen_or_changed()
    {
        var org = await Factory.CreateOrgAsync();
        var other = await Factory.CreateOrgAsync();
        await MakeAsync(org.Admin, org.Slug, new { name = "Mine", availableToAll = true, teamIds = Array.Empty<Guid>() });
        var theirs = await MakeAsync(other.Admin, other.Slug, new { name = "Theirs", availableToAll = true, teamIds = Array.Empty<Guid>() });

        var listed = await org.Admin.GetFromJsonAsync<JsonElement>($"/t/{org.Slug}/facilities");
        var change = await org.Admin.PutAsJsonAsync($"/t/{org.Slug}/facilities/{theirs}", new { name = "Taken", availableToAll = true, teamIds = Array.Empty<Guid>() });
        var delete = await org.Admin.DeleteAsync($"/t/{org.Slug}/facilities/{theirs}");

        await Assert.That(listed.EnumerateArray().Select(f => f.GetProperty("name").GetString())).IsEquivalentTo(["Mine"]);
        await Assert.That(change).HasStatus(HttpStatusCode.NotFound);
        await Assert.That(delete).HasStatus(HttpStatusCode.NotFound);
        await Assert.That(Factory.Db.Queryable<DataFacility>().First(f => f.Id == theirs).Name).IsEqualTo("Theirs");
    }
}
