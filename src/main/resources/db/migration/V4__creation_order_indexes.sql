CREATE INDEX records_kind_created ON records(kind, created_at DESC, id DESC) WHERE deleted_at IS NULL;
CREATE INDEX audit_events_created ON audit_events(created_at DESC, id DESC);
CREATE INDEX attachments_parent_created ON attachments(parent_id, created_at DESC, id DESC);
