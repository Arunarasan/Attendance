-- A correction may change only the check-in or only the check-out, so either requested time can be empty.
ALTER TABLE attendance_correction_requests MODIFY requested_in TIMESTAMP NULL, MODIFY requested_out TIMESTAMP NULL;
