alter table email_outbox add column attempt_count int not null default 0;
alter table email_outbox add column next_attempt_at datetime(6) null;
alter table email_outbox add column failover_enabled boolean not null default true;
alter table email_outbox add column request_id varchar(36) null;

update email_outbox set request_id = concat('legacy-', email_outbox_id);

alter table email_outbox modify column request_id varchar(36) not null;

-- Existing requests retain their previous delivery behavior.
-- New application requests explicitly initialize next_attempt_at.

create index idx_email_outbox_due on email_outbox (status, next_attempt_at, email_outbox_id);
create index idx_email_outbox_request on email_outbox (request_id, status, next_attempt_at);
