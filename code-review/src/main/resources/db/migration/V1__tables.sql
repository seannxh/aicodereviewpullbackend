-- The tables as Hibernate had built them by December 2026. A new database starts here. The live one already has these
-- tables, so Flyway only notes this version there (spring.flyway.baseline-on-migrate) and runs nothing in this file.

create table reviews (
    id                varchar(255) not null primary key,
    repo_full_name    varchar(255) not null,
    pr_number         integer      not null,
    pr_title          varchar(512),
    head_sha          varchar(64),
    status            varchar(16)  not null check (status in ('PENDING', 'PROCESSING', 'COMPLETE', 'FAILED')),
    installation_id   bigint,
    requested_by      varchar(255),
    summary           text,
    error_message     varchar(512),
    created_at        timestamp(6) with time zone not null,
    completed_at      timestamp(6) with time zone,
    active_key        varchar(255),
    lease_until       timestamp(6) with time zone,
    model_called_at   timestamp(6) with time zone,
    findings_saved_at timestamp(6) with time zone,
    skipped           boolean,
    constraint uq_reviews_active_key unique (active_key)
);
create index idx_reviews_created on reviews (created_at);
create index idx_reviews_pr on reviews (repo_full_name, pr_number, head_sha);

create table review_comments (
    id               varchar(255) not null primary key,
    review_id        varchar(255) not null constraint fk6s1ax51thsktjrv6tqawjua9s references reviews (id),
    file_path        varchar(1024),
    line_number      integer,
    severity         varchar(16),
    comment          text,
    suggestion       text,
    resolution       varchar(16),
    posted_to_github boolean      not null
);
create index idx_comments_review on review_comments (review_id);

create table reviewer_pauses (
    scope     varchar(255) not null primary key,
    paused_by varchar(255) not null,
    paused_at timestamp(6) with time zone not null
);

create table reviewer_rules (
    id           varchar(16) not null primary key,
    instructions text,
    min_severity varchar(16),
    updated_at   timestamp(6) with time zone
);
