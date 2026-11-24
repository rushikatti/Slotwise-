CREATE TABLE waitlist_entries (
    id BIGSERIAL PRIMARY KEY,
    slot_id BIGINT NOT NULL REFERENCES slots(id),
    user_id BIGINT NOT NULL REFERENCES users(id),
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_waitlist_slot_status ON waitlist_entries (slot_id, status, id);
CREATE INDEX idx_waitlist_user ON waitlist_entries (user_id);

-- a user can wait for a given slot only once at a time
CREATE UNIQUE INDEX uq_waitlist_one_waiting_per_user_slot
    ON waitlist_entries (slot_id, user_id)
    WHERE status = 'WAITING';
