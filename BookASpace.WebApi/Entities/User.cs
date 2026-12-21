namespace BookASpace.WebApi.Entities;

public class User
{
    public string? TeamName { get; set; }
    public string? Name { get; set; }
    public string? Phone { get; set; }
    public string? TelegramChatId { get; set; }
    public string? NotificationGroup { get; set; }
    public bool IsAdmin { get; set; }


    /// <summary>
    /// Whether this user can change or cancel bookings made by <paramref name="bookedBy"/>:
    /// their own bookings and those of anyone else in the same team.
    /// </summary>
    public bool CanManageBookingsOf(User? bookedBy)
    {
        return (Phone is not null && Phone == bookedBy?.Phone)
            || (TeamName is not null && TeamName == bookedBy?.TeamName);
    }
}
