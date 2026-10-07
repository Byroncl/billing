-- Moment the session became COMPLETED (set by the same database transaction that completes it). It bounds the window in
-- which the widget may still read the payment result. NULL for rows completed before this column existed: they are
-- treated as past the window.
ALTER TABLE checkout_sessions ADD COLUMN completed_at TIMESTAMP WITH TIME ZONE NULL;
