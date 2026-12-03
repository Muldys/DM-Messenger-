ALTER TABLE reports ADD COLUMN target_uuid TEXT CHECK(length(target_uuid) = 36);
ALTER TABLE reports ADD COLUMN target_name TEXT CHECK(
    (target_uuid IS NULL) = (target_name IS NULL) AND (target_name IS NULL OR length(target_name) > 0)
);
ALTER TABLE reports ADD COLUMN assigned_moderator_uuid TEXT CHECK(length(assigned_moderator_uuid) = 36);
ALTER TABLE reports ADD COLUMN assigned_moderator_name TEXT;
ALTER TABLE reports ADD COLUMN resolved_moderator_uuid TEXT CHECK(length(resolved_moderator_uuid) = 36);
ALTER TABLE reports ADD COLUMN resolved_moderator_name TEXT;

-- A transition back to OPEN starts a new cycle. Use history IDs to order transitions.
UPDATE reports
SET (assigned_moderator_uuid, assigned_moderator_name) = (
    SELECT actor_uuid, actor_name
    FROM report_status_history
    WHERE report_id = reports.id
        AND to_status = 'IN_PROGRESS'
        AND id > COALESCE((
            SELECT id FROM report_status_history
            WHERE report_id = reports.id AND to_status = 'OPEN'
            ORDER BY id DESC LIMIT 1
        ), 0)
    ORDER BY id DESC LIMIT 1
)
WHERE status IN ('IN_PROGRESS', 'RESOLVED');

UPDATE reports
SET (resolved_moderator_uuid, resolved_moderator_name) = (
    SELECT CASE to_status WHEN 'RESOLVED' THEN actor_uuid END,
        CASE to_status WHEN 'RESOLVED' THEN actor_name END
    FROM report_status_history
    WHERE report_id = reports.id
    ORDER BY id DESC LIMIT 1
)
WHERE status = 'RESOLVED';
