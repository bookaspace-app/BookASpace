using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Repository.Database;
using Microsoft.Extensions.Configuration;

namespace BookASpace.WebApi.Tests.Data;

/// <summary>
/// What the database-backed stores do that the API tests, which go through the same seeded people and
/// facilities every time, don't reach.
/// </summary>
public class DatabaseStoreTests
{
    [Test]
    public async Task A_facility_nobody_can_book_has_no_scope_rather_than_an_empty_one()
    {
        var tenancy = await TestTenant.CreateAsync();
        tenancy.AddFacility("Nobody");

        var facilities = await new DatabaseFacilityRepository(tenancy.Db, tenancy.Default).GetListAsync();

        await Assert.That(facilities.Single().Scope).IsNull();
    }

    [Test]
    public async Task A_facility_open_to_everyone_is_scoped_to_All()
    {
        var tenancy = await TestTenant.CreateAsync();
        tenancy.AddFacility("Everyone", all: true);

        var facilities = await new DatabaseFacilityRepository(tenancy.Db, tenancy.Default).GetListAsync();

        await Assert.That(facilities.Single().Scope).IsEquivalentTo(["All"]);
    }

    [Test]
    public async Task A_facility_is_scoped_to_the_names_of_the_teams_that_can_book_it()
    {
        var tenancy = await TestTenant.CreateAsync();
        var bravo = tenancy.AddTeam("Bravo");
        var alpha = tenancy.AddTeam("Alpha");
        tenancy.AddTeam("Charlie");
        tenancy.AddFacility("Some", all: false, bravo, alpha);

        var facilities = await new DatabaseFacilityRepository(tenancy.Db, tenancy.Default).GetListAsync();

        await Assert.That(facilities.Single().Scope).IsEquivalentTo(["Alpha", "Bravo"]);
    }

    [Test]
    public async Task Facilities_of_another_tenant_are_not_seen()
    {
        var mine = await TestTenant.CreateAsync();
        var theirs = await TestTenant.CreateAsync();
        mine.AddFacility("Mine", all: true);
        theirs.AddFacility("Theirs", all: true);

        var facilities = await new DatabaseFacilityRepository(mine.Db, mine.Default).GetListAsync();

        await Assert.That(facilities.Select(f => f.Name).OfType<string>()).IsEquivalentTo(["Mine"]);
    }

    [Test]
    public async Task A_member_is_a_user_with_their_team_and_a_phone_number_the_way_the_api_shows_it()
    {
        var tenancy = await TestTenant.CreateAsync();
        var team = tenancy.AddTeam("Alpha");
        tenancy.AddMember("Booker", "+6591234567", team, MemberRole.Admin);

        var user = (await new DatabaseUserRepository(tenancy.Db, tenancy.Default).GetListAsync()).Single();

        await Assert.That(user.Name).IsEqualTo("Booker");
        await Assert.That(user.TeamName).IsEqualTo("Alpha");
        await Assert.That(user.Phone).IsEqualTo("6591234567");
        await Assert.That(user.IsAdmin).IsTrue();
    }

    [Test]
    public async Task A_member_with_no_team_or_phone_is_still_a_user()
    {
        var tenancy = await TestTenant.CreateAsync();
        tenancy.AddMember("Nobody", phone: null);

        var repository = new DatabaseUserRepository(tenancy.Db, tenancy.Default);
        var user = (await repository.GetListAsync()).Single();

        await Assert.That(user.TeamName).IsNull();
        await Assert.That(user.Phone).IsNull();
        await Assert.That((await repository.GetByPhoneAsync()).Count).IsEqualTo(0);
    }

    [Test]
    public async Task A_removed_member_is_no_longer_a_user()
    {
        var tenancy = await TestTenant.CreateAsync();
        tenancy.AddMember("Here", "+6591111111");
        tenancy.AddMember("Gone", "+6592222222", status: MemberStatus.Removed);

        var users = await new DatabaseUserRepository(tenancy.Db, tenancy.Default).GetListAsync();

        await Assert.That(users.Select(u => u.Name).OfType<string>()).IsEquivalentTo(["Here"]);
    }

    [Test]
    public async Task Updating_a_user_saves_their_chat_role_and_notifications_only()
    {
        var tenancy = await TestTenant.CreateAsync();
        tenancy.AddMember("Booker", "+6591234567");
        var repository = new DatabaseUserRepository(tenancy.Db, tenancy.Default);

        var user = (await repository.GetListAsync()).Single();
        user.TelegramChatId = "4242";
        user.IsAdmin = true;
        user.NotificationGroup = "Team";
        user.Name = "Not saved";
        await repository.UpdateAsync(user);

        var saved = (await repository.GetListAsync()).Single();
        await Assert.That(saved.TelegramChatId).IsEqualTo("4242");
        await Assert.That(saved.IsAdmin).IsTrue();
        await Assert.That(saved.NotificationGroup).IsEqualTo("Team");
        await Assert.That(saved.Name).IsEqualTo("Booker");
    }

    [Test]
    public async Task Updating_someone_who_is_not_a_member_fails()
    {
        var tenancy = await TestTenant.CreateAsync();
        var repository = new DatabaseUserRepository(tenancy.Db, tenancy.Default);

        await Assert
            .That(async () => await repository.UpdateAsync(new BookASpace.WebApi.Entities.User { Name = "Stranger", Phone = "6590000000" }))
            .Throws<InvalidOperationException>();
    }

    [Test]
    public async Task The_roster_has_phone_numbers_the_way_the_api_shows_them()
    {
        var tenancy = await TestTenant.CreateAsync();
        tenancy.Db.Insertable(new RosterEntry { Id = Guid.NewGuid(), TenantId = tenancy.TenantId, Name = "Roster Person", TeamName = "Alpha", Phone = "+6598765432" }).ExecuteCommand();

        var entry = (await new DatabaseRosterRepository(tenancy.Db, tenancy.Default).GetListAsync()).Single();

        await Assert.That(entry.Name).IsEqualTo("Roster Person");
        await Assert.That(entry.TeamName).IsEqualTo("Alpha");
        await Assert.That(entry.Phone).IsEqualTo("6598765432");
    }

    [Test]
    public async Task A_tenant_that_does_not_exist_says_how_to_fix_it()
    {
        var db = (await TestDatabase.SharedAsync()).CreateClient();
        var tenant = new DefaultTenant(
            db,
            new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?> { ["Storage:TenantSlug"] = "no-such-tenant" }).Build()
        );

        var exception = await Assert.That(async () => await tenant.GetIdAsync()).Throws<InvalidOperationException>();

        await Assert.That(exception!.Message).Contains("no-such-tenant");
        await Assert.That(exception.Message).Contains("Storage:TenantSlug");
    }
}
