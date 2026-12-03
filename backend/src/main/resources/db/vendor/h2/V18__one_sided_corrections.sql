-- A correction may change only the check-in or only the check-out, so either requested time can be empty.
ALTER TABLE attendance_correction_requests ALTER COLUMN requested_in DROP NOT NULL;
ALTER TABLE attendance_correction_requests ALTER COLUMN requested_out DROP NOT NULL;
