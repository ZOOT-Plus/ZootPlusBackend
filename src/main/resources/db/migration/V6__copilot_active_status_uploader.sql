CREATE INDEX IF NOT EXISTS idx_copilot_active_status_uploader_id
    ON copilot (status, uploader_id, copilot_id)
    WHERE "delete" = FALSE;
