-- A check-in can be made valid for a limited number of hours; the employee must then punch again. 0 = no limit.
ALTER TABLE general_settings ADD COLUMN punch_valid_hours INT NOT NULL DEFAULT 0;
-- How long before and after the end a re-punch still counts as continuous work.
ALTER TABLE general_settings ADD COLUMN repunch_window_minutes INT NOT NULL DEFAULT 15;
-- Fixed when the person checks in, so changing the setting never cuts short a punch that is already running. NULL = no limit.
ALTER TABLE attendance_sessions ADD COLUMN expires_at TIMESTAMP NULL;
-- Closed by the system because nobody punched again in time.
ALTER TABLE attendance_sessions ADD COLUMN expired BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX ix_sess_expires ON attendance_sessions (expires_at);
