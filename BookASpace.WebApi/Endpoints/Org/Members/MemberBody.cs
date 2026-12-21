using FluentValidation;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Members;

/// <summary>What is sent to add or change a member.</summary>
public class MemberBody
{
    public string DisplayName { get; set; } = string.Empty;

    /// <summary>With a plus, or 00, it is taken as it is, and without it is in the organization's country.</summary>
    public string? Phone { get; set; }

    public Guid? TeamId { get; set; }

    public MemberRole Role { get; set; } = MemberRole.Member;

    public NotificationScope NotificationScope { get; set; } = NotificationScope.None;
}

public class MemberBodyValidator<T> : FastEndpoints.Validator<T>
    where T : MemberBody
{
    public MemberBodyValidator()
    {
        RuleFor(r => r.DisplayName).Must(name => name.Trim().Length is >= 1 and <= 200).WithMessage("The name has to be between 1 and 200 characters.");
        RuleFor(r => r.Role).IsInEnum();
        RuleFor(r => r.NotificationScope).IsInEnum();
    }
}
