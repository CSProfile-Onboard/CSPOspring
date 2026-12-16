-- DM "Seen <time>": remember when each participant's read marker last moved forward.
-- spring.jpa.hibernate.ddl-auto=none, so Hibernate does not create this column. ModelInit adds it
-- at startup, so there is normally nothing to run. This file is for adding it by hand.
-- Nullable: rows saved before this change keep NULL and the page shows "Seen" with no time.
-- SQLite errors with "duplicate column name" if the column is already there.
ALTER TABLE direct_message_read_state ADD COLUMN last_read_at TIMESTAMP;
-- MySQL equivalent (production, if it runs MySQL):
--   ALTER TABLE direct_message_read_state ADD COLUMN last_read_at TIMESTAMP NULL;
