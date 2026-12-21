CREATE TABLE accounts (
    id CHAR(36) PRIMARY KEY,
    clerk_user_id VARCHAR(64) NOT NULL,
    `name` VARCHAR(200) NULL,
    email VARCHAR(320) NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    deleted_at DATETIME(6) NULL
);
ALTER TABLE accounts ADD CONSTRAINT ux_accounts_clerk_user_id UNIQUE (clerk_user_id);
CREATE TABLE tenants (
    id CHAR(36) PRIMARY KEY,
    slug VARCHAR(63) COLLATE utf8mb4_bin NOT NULL,
    `name` VARCHAR(200) NOT NULL,
    time_zone VARCHAR(64) DEFAULT 'Asia/Singapore' NOT NULL,
    default_country_code VARCHAR(4) DEFAULT '65' NOT NULL,
    slot_minutes INT DEFAULT 30 NOT NULL,
    status VARCHAR(16) DEFAULT 'Active' NOT NULL,
    delete_after DATETIME(6) NULL,
    requires_approval BOOLEAN DEFAULT TRUE NOT NULL,
    is_claiming_enabled BOOLEAN DEFAULT FALSE NOT NULL,
    created_by_account_id CHAR(36) NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_tenants_created_by_account_id__id FOREIGN KEY (created_by_account_id) REFERENCES accounts(id) ON DELETE SET NULL ON UPDATE RESTRICT
);
ALTER TABLE tenants ADD CONSTRAINT ux_tenants_slug UNIQUE (slug);
CREATE TABLE teams (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_teams_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
ALTER TABLE teams ADD CONSTRAINT ux_teams_tenant_name UNIQUE (tenant_id, `name`);
CREATE TABLE calendar_connections (
    tenant_id CHAR(36) PRIMARY KEY,
    calendar_id VARCHAR(256) NOT NULL,
    status VARCHAR(16) DEFAULT 'Active' NOT NULL,
    last_error VARCHAR(1000) NULL,
    verification_code_hash VARCHAR(64) NULL,
    verification_expires_at DATETIME(6) NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_calendar_connections_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
CREATE TABLE members (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    account_id CHAR(36) NULL,
    display_name VARCHAR(200) NOT NULL,
    phone VARCHAR(32) NULL,
    team_id CHAR(36) NULL,
    `role` VARCHAR(16) DEFAULT 'Member' NOT NULL,
    notification_scope VARCHAR(16) DEFAULT 'None' NOT NULL,
    status VARCHAR(16) DEFAULT 'Active' NOT NULL,
    legacy_telegram_chat_id VARCHAR(32) NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_members_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_members_account_id__id FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT fk_members_team_id__id FOREIGN KEY (team_id) REFERENCES teams(id) ON DELETE SET NULL ON UPDATE RESTRICT
);
ALTER TABLE members ADD CONSTRAINT ux_members_tenant_phone UNIQUE (tenant_id, phone);
ALTER TABLE members ADD CONSTRAINT ux_members_tenant_account UNIQUE (tenant_id, account_id);
CREATE TABLE invites (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    `role` VARCHAR(16) DEFAULT 'Member' NOT NULL,
    team_id CHAR(36) NULL,
    expires_at DATETIME(6) NOT NULL,
    max_uses INT NOT NULL,
    uses INT DEFAULT 0 NOT NULL,
    revoked_at DATETIME(6) NULL,
    created_by_member_id CHAR(36) NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_invites_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_invites_team_id__id FOREIGN KEY (team_id) REFERENCES teams(id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT fk_invites_created_by_member_id__id FOREIGN KEY (created_by_member_id) REFERENCES members(id) ON DELETE SET NULL ON UPDATE RESTRICT
);
ALTER TABLE invites ADD CONSTRAINT ux_invites_token_hash UNIQUE (token_hash);
CREATE INDEX ix_invites_tenant_created ON invites (tenant_id, created_at);
CREATE TABLE member_claim_tokens (
    id CHAR(36) PRIMARY KEY,
    account_id CHAR(36) NOT NULL,
    tenant_id CHAR(36) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    used_at DATETIME(6) NULL,
    CONSTRAINT fk_member_claim_tokens_account_id__id FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_member_claim_tokens_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
ALTER TABLE member_claim_tokens ADD CONSTRAINT ux_member_claim_tokens_token_hash UNIQUE (token_hash);
CREATE INDEX ix_member_claim_tokens_account_tenant ON member_claim_tokens (account_id, tenant_id);
CREATE TABLE facilities (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    category VARCHAR(100) NULL,
    is_available_to_all BOOLEAN DEFAULT FALSE NOT NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_facilities_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
ALTER TABLE facilities ADD CONSTRAINT ux_facilities_tenant_name UNIQUE (tenant_id, `name`);
CREATE TABLE facility_teams (
    facility_id CHAR(36),
    team_id CHAR(36),
    CONSTRAINT pk_facility_teams PRIMARY KEY (facility_id, team_id),
    CONSTRAINT fk_facility_teams_facility_id__id FOREIGN KEY (facility_id) REFERENCES facilities(id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_facility_teams_team_id__id FOREIGN KEY (team_id) REFERENCES teams(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
CREATE TABLE bookings (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    facility_id CHAR(36) NOT NULL,
    starts_at DATETIME(6) NOT NULL,
    ends_at DATETIME(6) NOT NULL,
    title VARCHAR(100) NOT NULL,
    description VARCHAR(2000) NULL,
    contact_name VARCHAR(200) NULL,
    contact_phone VARCHAR(32) NULL,
    booked_by_member_id CHAR(36) NOT NULL,
    updated_by_member_id CHAR(36) NULL,
    cancelled_by_member_id CHAR(36) NULL,
    team_id CHAR(36) NULL,
    batch_id CHAR(36) NULL,
    revision INT DEFAULT 1 NOT NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) NOT NULL,
    cancelled_at DATETIME(6) NULL,
    CONSTRAINT fk_bookings_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_bookings_facility_id__id FOREIGN KEY (facility_id) REFERENCES facilities(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_bookings_booked_by_member_id__id FOREIGN KEY (booked_by_member_id) REFERENCES members(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_bookings_updated_by_member_id__id FOREIGN KEY (updated_by_member_id) REFERENCES members(id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT fk_bookings_cancelled_by_member_id__id FOREIGN KEY (cancelled_by_member_id) REFERENCES members(id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT fk_bookings_team_id__id FOREIGN KEY (team_id) REFERENCES teams(id) ON DELETE SET NULL ON UPDATE RESTRICT
);
CREATE INDEX ix_bookings_tenant_facility_time ON bookings (tenant_id, facility_id, starts_at, ends_at);
CREATE INDEX ix_bookings_tenant_starts ON bookings (tenant_id, starts_at);
CREATE INDEX ix_bookings_tenant_booked_by_starts ON bookings (tenant_id, booked_by_member_id, starts_at);
CREATE TABLE booking_calendar_events (
    booking_id CHAR(36) PRIMARY KEY,
    calendar_id VARCHAR(256) NOT NULL,
    event_id VARCHAR(64) NOT NULL,
    synced_revision INT NOT NULL,
    synced_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_booking_calendar_events_booking_id__id FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
CREATE TABLE telegram_links (
    account_id CHAR(36) PRIMARY KEY,
    chat_id VARCHAR(32) NOT NULL,
    linked_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_telegram_links_account_id__id FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
ALTER TABLE telegram_links ADD CONSTRAINT ux_telegram_links_chat_id UNIQUE (chat_id);
CREATE TABLE telegram_link_tokens (
    account_id CHAR(36) PRIMARY KEY,
    token_hash VARCHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_telegram_link_tokens_account_id__id FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
ALTER TABLE telegram_link_tokens ADD CONSTRAINT ux_telegram_link_tokens_token_hash UNIQUE (token_hash);
CREATE TABLE outbox_messages (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    `type` VARCHAR(64) NOT NULL,
    payload JSON NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT DEFAULT 0 NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL,
    locked_until DATETIME(6) NULL,
    locked_by CHAR(36) NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    completed_at DATETIME(6) NULL,
    last_error VARCHAR(1000) NULL,
    CONSTRAINT fk_outbox_messages_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
CREATE INDEX ix_outbox_messages_status_next_attempt ON outbox_messages (status, next_attempt_at);
CREATE TABLE audit_entries (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    actor_member_id CHAR(36) NULL,
    `action` VARCHAR(64) NOT NULL,
    target_type VARCHAR(32) NULL,
    target_id CHAR(36) NULL,
    summary VARCHAR(500) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_audit_entries_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_audit_entries_actor_member_id__id FOREIGN KEY (actor_member_id) REFERENCES members(id) ON DELETE SET NULL ON UPDATE RESTRICT
);
CREATE INDEX ix_audit_entries_tenant_occurred ON audit_entries (tenant_id, occurred_at);
CREATE TABLE login_codes (
    phone VARCHAR(32) PRIMARY KEY,
    code_hash VARCHAR(256) NOT NULL,
    created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL
);
CREATE TABLE roster_entries (
    id CHAR(36) PRIMARY KEY,
    tenant_id CHAR(36) NOT NULL,
    `name` VARCHAR(200) NOT NULL,
    team_name VARCHAR(100) NULL,
    phone VARCHAR(32) NOT NULL,
    CONSTRAINT fk_roster_entries_tenant_id__id FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE ON UPDATE RESTRICT
);
ALTER TABLE roster_entries ADD CONSTRAINT ux_roster_entries_tenant_phone UNIQUE (tenant_id, phone);
