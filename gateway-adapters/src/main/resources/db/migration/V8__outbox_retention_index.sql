-- Phase 8: the relay and retention arrive. The outbox columns they need (published_at, publish_attempts,
-- last_error) have existed since V2; this adds the index retention deletes by, so a weekly delete of published
-- rows does not scan every unpublished one.
-- Never edit this file after CI has applied it. Corrections ship as a new version.

CREATE INDEX idx_outbox_published ON outbox_event (published_at) WHERE published_at IS NOT NULL;

COMMENT ON COLUMN outbox_event.published_at IS
    'Durable publish marker. Set only after the broker acknowledged. Retention deletes a row only after this plus the replay window.';
COMMENT ON COLUMN outbox_event.last_error IS
    'An error class name or a policy code. Never a message: broker messages can quote record content.';
