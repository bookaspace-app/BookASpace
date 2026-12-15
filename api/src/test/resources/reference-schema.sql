CREATE TABLE `AuditEntry` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `ActorMemberId` varchar(36) DEFAULT NULL,
  `Action` varchar(64) NOT NULL,
  `TargetType` varchar(32) DEFAULT NULL,
  `TargetId` varchar(36) DEFAULT NULL,
  `Summary` varchar(500) NOT NULL,
  `At` datetime(6) NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  KEY `IX_AuditEntry_TenantId_At` (`TenantId`,`At`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `Booking` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `FacilityId` varchar(36) NOT NULL,
  `StartUtc` datetime NOT NULL,
  `EndUtc` datetime NOT NULL,
  `Conduct` varchar(200) NOT NULL,
  `Description` varchar(2000) DEFAULT NULL,
  `PocName` varchar(200) DEFAULT NULL,
  `PocPhone` varchar(32) DEFAULT NULL,
  `BookedByMemberId` varchar(36) NOT NULL,
  `UpdatedByMemberId` varchar(36) DEFAULT NULL,
  `UnitId` varchar(36) DEFAULT NULL,
  `BatchId` varchar(36) DEFAULT NULL,
  `Revision` int NOT NULL,
  `CreatedAt` datetime NOT NULL,
  `UpdatedAt` datetime NOT NULL,
  `CancelledAt` datetime DEFAULT NULL,
  `CancelledByMemberId` varchar(36) DEFAULT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  KEY `IX_Booking_TenantId_FacilityId_Start_End` (`TenantId`,`FacilityId`,`StartUtc`,`EndUtc`),
  KEY `IX_Booking_TenantId_StartUtc` (`TenantId`,`StartUtc`),
  KEY `IX_Booking_TenantId_BookedByMemberId_StartUtc` (`TenantId`,`BookedByMemberId`,`StartUtc`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `BookingCalendarEvent` (
  `BookingId` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `CalendarId` varchar(256) NOT NULL,
  `EventId` varchar(64) NOT NULL,
  `SyncedRevision` int NOT NULL,
  `SyncedAt` datetime NOT NULL,
  PRIMARY KEY (`BookingId`) /*T![clustered_index] CLUSTERED */
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `CalendarConnection` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `CalendarId` varchar(256) NOT NULL,
  `Status` int NOT NULL,
  `LastError` varchar(1000) DEFAULT NULL,
  `VerificationCodeHash` varchar(64) DEFAULT NULL,
  `VerificationExpiresAt` datetime DEFAULT NULL,
  `CreatedAt` datetime NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_CalendarConnection_TenantId` (`TenantId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `Facility` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `Name` varchar(100) NOT NULL,
  `Group` varchar(100) DEFAULT NULL,
  `AvailableToAll` tinyint(1) NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_Facility_TenantId_Name` (`TenantId`,`Name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `FacilityUnitAccess` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `FacilityId` varchar(36) NOT NULL,
  `UnitId` varchar(36) NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_FacilityUnitAccess_FacilityId_UnitId` (`FacilityId`,`UnitId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `LoginOtp` (
  `Id` varchar(36) NOT NULL,
  `Phone` varchar(32) NOT NULL,
  `CodeHash` varchar(256) NOT NULL,
  `CreatedAt` datetime NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_LoginOtp_Phone` (`Phone`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `MemberClaimToken` (
  `Id` varchar(36) NOT NULL,
  `UserId` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `TokenHash` varchar(64) NOT NULL,
  `ExpiresAt` datetime(6) NOT NULL,
  `UsedAt` datetime DEFAULT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_MemberClaimToken_TokenHash` (`TokenHash`),
  KEY `IX_MemberClaimToken_UserId_TenantId` (`UserId`,`TenantId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `OutboxMessage` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `Type` varchar(64) NOT NULL,
  `Payload` text NOT NULL,
  `Status` int NOT NULL,
  `Attempts` int NOT NULL,
  `NextAttemptAt` datetime(6) NOT NULL,
  `LockedUntil` datetime(6) DEFAULT NULL,
  `LockedBy` varchar(36) DEFAULT NULL,
  `CreatedAt` datetime(6) NOT NULL,
  `CompletedAt` datetime(6) DEFAULT NULL,
  `LastError` varchar(1000) DEFAULT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  KEY `IX_OutboxMessage_Status_NextAttemptAt` (`Status`,`NextAttemptAt`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `RosterEntry` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `Name` varchar(200) NOT NULL,
  `Unit` varchar(100) DEFAULT NULL,
  `Phone` varchar(32) NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_RosterEntry_TenantId_Phone` (`TenantId`,`Phone`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `TelegramLink` (
  `Id` varchar(36) NOT NULL,
  `UserId` varchar(36) NOT NULL,
  `ChatId` varchar(32) DEFAULT NULL,
  `LinkedAt` datetime DEFAULT NULL,
  `TokenHash` varchar(64) DEFAULT NULL,
  `TokenExpiresAt` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_TelegramLink_UserId` (`UserId`),
  UNIQUE KEY `UX_TelegramLink_ChatId` (`ChatId`),
  UNIQUE KEY `UX_TelegramLink_TokenHash` (`TokenHash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `Tenant` (
  `Id` varchar(36) NOT NULL,
  `Slug` varchar(63) NOT NULL,
  `Name` varchar(200) NOT NULL,
  `TimeZone` varchar(64) NOT NULL,
  `DefaultCountryCode` varchar(4) NOT NULL,
  `SlotMinutes` int NOT NULL,
  `Status` int NOT NULL,
  `DeleteAfter` datetime DEFAULT NULL,
  `RequireApproval` tinyint(1) NOT NULL,
  `LegacyClaimEnabled` tinyint(1) NOT NULL,
  `CreatedByUserId` varchar(36) DEFAULT NULL,
  `CreatedAt` datetime NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_Tenant_Slug` (`Slug`),
  KEY `IX_Tenant_CreatedByUserId` (`CreatedByUserId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `TenantInvite` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `TokenHash` varchar(64) NOT NULL,
  `Role` int NOT NULL,
  `UnitId` varchar(36) DEFAULT NULL,
  `ExpiresAt` datetime NOT NULL,
  `MaxUses` int NOT NULL,
  `Uses` int NOT NULL,
  `RevokedAt` datetime DEFAULT NULL,
  `CreatedByMemberId` varchar(36) NOT NULL,
  `CreatedAt` datetime NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_TenantInvite_TokenHash` (`TokenHash`),
  KEY `IX_TenantInvite_TenantId_CreatedAt` (`TenantId`,`CreatedAt`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `TenantMember` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `UserId` varchar(36) DEFAULT NULL,
  `DisplayName` varchar(200) NOT NULL,
  `Phone` varchar(32) DEFAULT NULL,
  `UnitId` varchar(36) DEFAULT NULL,
  `Role` int NOT NULL,
  `NotificationScope` int NOT NULL,
  `Status` int NOT NULL,
  `LegacyChatId` varchar(32) DEFAULT NULL,
  `CreatedAt` datetime NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_TenantMember_TenantId_Phone` (`TenantId`,`Phone`),
  UNIQUE KEY `UX_TenantMember_TenantId_UserId` (`TenantId`,`UserId`),
  KEY `IX_TenantMember_UserId` (`UserId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `Unit` (
  `Id` varchar(36) NOT NULL,
  `TenantId` varchar(36) NOT NULL,
  `Name` varchar(100) NOT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_Unit_TenantId_Name` (`TenantId`,`Name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `UserAccount` (
  `Id` varchar(36) NOT NULL,
  `ClerkUserId` varchar(64) NOT NULL,
  `Name` varchar(200) DEFAULT NULL,
  `Email` varchar(320) DEFAULT NULL,
  `CreatedAt` datetime NOT NULL,
  `DeletedAt` datetime DEFAULT NULL,
  PRIMARY KEY (`Id`) /*T![clustered_index] CLUSTERED */,
  UNIQUE KEY `UX_UserAccount_ClerkUserId` (`ClerkUserId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

