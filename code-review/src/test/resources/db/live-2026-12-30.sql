-- The live tables, written down from what the live server itself reported on December 30, 2026. No data is in here.
create table reviews (
    id character varying(255) not null constraint reviews_pkey primary key,
    completed_at timestamp(6) with time zone,
    created_at timestamp(6) with time zone not null,
    error_message character varying(512),
    head_sha character varying(64),
    installation_id bigint,
    pr_number integer not null,
    pr_title character varying(512),
    repo_full_name character varying(255) not null,
    requested_by character varying(255),
    status character varying(16) not null
        constraint reviews_status_check check (status in ('PENDING', 'PROCESSING', 'COMPLETE', 'FAILED')),
    summary text,
    active_key character varying(255) constraint uq_reviews_active_key unique,
    findings_saved_at timestamp(6) with time zone,
    lease_until timestamp(6) with time zone,
    model_called_at timestamp(6) with time zone,
    skipped boolean
);
create index idx_reviews_created on reviews (created_at);
create index idx_reviews_pr on reviews (repo_full_name, pr_number, head_sha);
create table review_comments (
    id character varying(255) not null constraint review_comments_pkey primary key,
    comment text,
    file_path character varying(1024),
    line_number integer,
    posted_to_github boolean not null,
    severity character varying(16),
    suggestion text,
    review_id character varying(255) not null constraint fk6s1ax51thsktjrv6tqawjua9s references reviews (id),
    resolution character varying(16)
);
create index idx_comments_review on review_comments (review_id);
create table reviewer_pauses (
    scope character varying(255) not null constraint reviewer_pauses_pkey primary key,
    paused_at timestamp(6) with time zone not null,
    paused_by character varying(255) not null
);
create table reviewer_rules (
    id character varying(16) not null constraint reviewer_rules_pkey primary key,
    instructions text,
    min_severity character varying(16),
    updated_at timestamp(6) with time zone
);
