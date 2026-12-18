-- Tables of quarkus-mcp-oauth (PostgreSQL), for applications that don't let Hibernate create their tables.
-- Copy this into your next migration. SchemaScriptTest checks that it matches the entities.

create table mcp_oauth_client (
    id varchar(36) not null,
    client_id varchar(512) not null,
    secret_hash varchar(64),
    name varchar(100) not null,
    client_uri varchar(2048),
    redirect_uris varchar(10240) not null,
    auth_method varchar(32) not null,
    scope varchar(255),
    metadata_url varchar(512),
    metadata_fetched_at timestamp(6) with time zone,
    created_at timestamp(6) with time zone not null,
    primary key (id),
    constraint uk_mcp_oauth_client_client_id unique (client_id)
);

create table mcp_oauth_connection (
    id varchar(36) not null,
    tenant_id varchar(255) not null,
    user_id varchar(255) not null,
    client_id varchar(36) not null,
    scope varchar(255) not null,
    created_at timestamp(6) with time zone not null,
    last_used_at timestamp(6) with time zone,
    expires_at timestamp(6) with time zone not null,
    revoked_at timestamp(6) with time zone,
    revoked_by varchar(255),
    primary key (id),
    constraint fk_mcp_oauth_connection_client foreign key (client_id) references mcp_oauth_client
);
create index ix_mcp_oauth_connection_tenant_id on mcp_oauth_connection (tenant_id);
create index ix_mcp_oauth_connection_user_id on mcp_oauth_connection (user_id);
create index ix_mcp_oauth_connection_client_id on mcp_oauth_connection (client_id);

create table mcp_oauth_code (
    id varchar(36) not null,
    code_hash varchar(64) not null,
    connection_id varchar(36) not null,
    redirect_uri varchar(2048) not null,
    code_challenge varchar(128) not null,
    created_at timestamp(6) with time zone not null,
    expires_at timestamp(6) with time zone not null,
    used_at timestamp(6) with time zone,
    primary key (id),
    constraint uk_mcp_oauth_code_code_hash unique (code_hash),
    constraint fk_mcp_oauth_code_connection foreign key (connection_id) references mcp_oauth_connection
);
create index ix_mcp_oauth_code_connection_id on mcp_oauth_code (connection_id);
create index ix_mcp_oauth_code_expires_at on mcp_oauth_code (expires_at);

create table mcp_oauth_token (
    id varchar(36) not null,
    token_hash varchar(64) not null,
    type varchar(16) not null check (type in ('ACCESS', 'REFRESH')),
    connection_id varchar(36) not null,
    scope varchar(255) not null,
    created_at timestamp(6) with time zone not null,
    expires_at timestamp(6) with time zone not null,
    used_at timestamp(6) with time zone,
    revoked_at timestamp(6) with time zone,
    primary key (id),
    constraint uk_mcp_oauth_token_token_hash unique (token_hash),
    constraint fk_mcp_oauth_token_connection foreign key (connection_id) references mcp_oauth_connection
);
create index ix_mcp_oauth_token_connection_id on mcp_oauth_token (connection_id);
create index ix_mcp_oauth_token_expires_at on mcp_oauth_token (expires_at);
