package com.arudra.attendance.service;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import com.arudra.attendance.service.VerificationService.Eval;
import com.arudra.attendance.service.VerificationService.PunchInput;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Sessions, per-day aggregate, approvals and HR time fixes. */
@Service
public class TimeService {
    private static final String SESSION_COLS = """
            id, employee_id, work_date, clock_in, clock_out, break_started, break_minutes, source, verification_method,
            verified, flagged, flag_reason, distance_meters, device_id, device_verified, kiosk_id, face_distance,
            approval_status, approved_by, approved_at, employee_note, expires_at, expired""";

    private final JdbcClient db;
    private final VerificationService verification;
    private final Clock clock;
    private final SettingsService settings;
    private final GeneralSettingsService general;

    public TimeService(JdbcClient db, VerificationService verification, Clock clock, SettingsService settings, GeneralSettingsService general) {
        this.general = general;
        this.db = db;
        this.verification = verification;
        this.clock = clock;
        this.settings = settings;
    }

    // ---------- lookups ----------

    public M.Emp employee(long id) {
        return db.sql("SELECT id, employee_code, name, email, phone, password_hash, role, active, hourly_rate, base_salary, attendance_method, device_binding_mode FROM employees WHERE id = ?")
                .param(id).query(M.Emp.class).optional().orElseThrow(() -> ApiException.notFound("Employee"));
    }

    public M.Session session(long id) {
        return db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE id = ?").param(id)
                .query(M.Session.class).optional().orElseThrow(() -> ApiException.notFound("Session"));
    }

    /** Today's open session. A forgotten check-out on an earlier day does not count: HR fixes it, and today carries on. */
    public M.Session openSession(long employeeId) {
        return openSession(employeeId, now().toLocalDate());
    }

    public M.Session openSession(long employeeId, LocalDate date) {
        return db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE employee_id = ? AND work_date = ? AND clock_out IS NULL AND approval_status <> 'REJECTED' ORDER BY clock_in DESC LIMIT 1")
                .param(employeeId).param(date).query(M.Session.class).optional().orElse(null);
    }

    public List<M.Session> sessionsFor(long employeeId, LocalDate from, LocalDate to) {
        return db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE employee_id = ? AND work_date BETWEEN ? AND ? ORDER BY clock_in")
                .param(employeeId).param(from).param(to).query(M.Session.class).list();
    }

    /** Every employee's sessions on one date, for the attendance register. */
    public List<M.Session> sessionsOn(LocalDate date) {
        return db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE work_date = ? ORDER BY employee_id, clock_in")
                .param(date).query(M.Session.class).list();
    }

    /** Days with a punch that counts. A day whose punches were all rejected keeps its row but has no check-in. */
    public List<M.Day> days(long employeeId, LocalDate from, LocalDate to) {
        return db.sql("SELECT employee_id, work_date, check_in, check_out, break_minutes, worked_minutes, overtime_minutes FROM attendance WHERE employee_id = ? AND work_date BETWEEN ? AND ? AND check_in IS NOT NULL ORDER BY work_date")
                .param(employeeId).param(from).param(to).query(M.Day.class).list();
    }

    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    // ---------- punches ----------

    /** The employee's answer when a punch failed a check: they agree to send it to HR, with a note. */
    public record Decision(boolean confirm, String note, String photo) {
        public static final Decision NONE = new Decision(false, null, null);
        public Decision(boolean confirm, String note) { this(confirm, note, null); }
    }

    /** Keeps the camera frame that came with a punch sent to HR, so HR can check who it is. Ignored when there is none. */
    public void savePhoto(long sessionId, String kind, String dataUrl) {
        if (dataUrl == null || dataUrl.isBlank()) return;
        byte[] bytes = FaceRequestService.decodePhoto(dataUrl);
        db.sql("DELETE FROM punch_photos WHERE session_id = ? AND kind = ?").param(sessionId).param(kind).update();
        db.sql("INSERT INTO punch_photos (session_id, kind, photo) VALUES (?,?,?)").param(sessionId).param(kind).param(bytes).update();
    }

    public byte[] punchPhoto(long sessionId, String kind) {
        return db.sql("SELECT photo FROM punch_photos WHERE session_id = ? AND kind = ?").param(sessionId).param(kind).query(byte[].class).optional()
                .orElseThrow(() -> ApiException.notFound("Photo"));
    }

    /** Photos of decided punches are deleted 30 days after HR decides. */
    public int purgePhotos() {
        return db.sql("DELETE FROM punch_photos WHERE session_id IN (SELECT id FROM attendance_sessions WHERE approval_status <> 'PENDING' AND approved_at < ?)")
                .param(now().minusDays(30)).update();
    }

    /**
     * What happens when a punch fails a check, by the company setting: ASK stops until the employee agrees to send it to HR
     * (with a note); BLOCK refuses it; FLAG records it and flags it for HR. Nothing is recorded or shown to HR before that.
     * Returns the note to store (or null).
     */
    public String gate(List<VerificationService.Issue> issues, boolean flagged, Decision d) {
        String note = d == null || d.note() == null || d.note().isBlank() ? null : d.note().trim();
        if (note != null && note.length() > 300) throw ApiException.bad("The note is too long (at most 300 characters)");
        if (!flagged) return null;
        String mode = general.get().onCheckFail();
        if ("BLOCK".equals(mode)) throw ApiException.checksFailed("PUNCH_BLOCKED", "This punch can't be recorded because a check failed. Fix it and try again, or ask HR.", issues);
        if ("ASK".equals(mode)) {
            if (d == null || !d.confirm()) throw ApiException.checksFailed("NEEDS_CONFIRMATION", "A check failed. Fix it and try again, or send it to HR for approval.", issues);
            if (note == null) throw ApiException.bad("Add a short reason for HR");
        }
        return note;
    }

    // ---------- punches that expire ----------

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    public static String hhmm(LocalDateTime t) { return t.format(CLOCK); }

    /** When a punch must be renewed; null when HR set no limit (then or now). */
    public LocalDateTime expiresAt(M.Session s) {
        return s == null || general.get().punchValidHours() == 0 ? null : s.expiresAt();
    }

    public LocalDateTime repunchFrom(M.Session s) {
        LocalDateTime e = expiresAt(s);
        return e == null ? null : e.minusMinutes(general.get().repunchWindowMinutes());
    }

    public LocalDateTime repunchUntil(M.Session s) {
        LocalDateTime e = expiresAt(s);
        return e == null ? null : e.plusMinutes(general.get().repunchWindowMinutes());
    }

    /** Close enough to its end for the person to punch again and carry on without a gap. */
    public boolean canRepunch(M.Session open) { return canRepunchAt(open, now()); }

    private boolean canRepunchAt(M.Session s, LocalDateTime t) {
        LocalDateTime from = repunchFrom(s);
        return from != null && !t.isBefore(from) && !t.isAfter(repunchUntil(s));
    }

    /**
     * End of a punch that starts at {@code in}. Null when there is no limit, or when HR approves the check-in so late that
     * the limit has already passed: the employee never had the chance to punch again.
     */
    LocalDateTime expiryFor(LocalDateTime in) {
        var g = general.get();
        if (g.punchValidHours() == 0) return null;
        LocalDateTime e = in.plusHours(g.punchValidHours());
        return e.plusMinutes(g.repunchWindowMinutes()).isAfter(now()) ? e : null;
    }

    private List<Long> overdue(Long employeeId) {
        var g = general.get();
        if (g.punchValidHours() == 0) return List.of();
        var q = db.sql("SELECT DISTINCT employee_id FROM attendance_sessions WHERE clock_out IS NULL AND approval_status <> 'REJECTED' AND expires_at < ?"
                + (employeeId == null ? "" : " AND employee_id = ?")).param(now().minusMinutes(g.repunchWindowMinutes()));
        if (employeeId != null) q = q.param(employeeId);
        return q.query(Long.class).list();
    }

    /** Employees whose punch ran out and was not renewed, for the scheduled job. */
    public List<Long> overdueEmployees() { return overdue(null); }

    /** Closes this employee's run-out punch, if any. Called before their state is shown, so it is right even if the job has not run. */
    @Transactional
    public void expire(long employeeId) {
        if (!overdue(employeeId).isEmpty()) lockEmployee(employeeId);
    }

    /**
     * Ends the punch at the moment it ran out, not when this happens to run, and sends it to HR: nothing shows the person was
     * still there, so those hours stay unpaid until HR approves them.
     */
    private void closeOverdue(long employeeId) {
        if (overdue(employeeId).isEmpty()) return;
        LocalDateTime cutoff = now().minusMinutes(general.get().repunchWindowMinutes());
        for (M.Session s : db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE employee_id = ? AND clock_out IS NULL AND approval_status <> 'REJECTED' AND expires_at < ?")
                .param(employeeId).param(cutoff).query(M.Session.class).list()) {
            // HR may have moved the check-in past the old end; never end before the start.
            LocalDateTime end = s.expiresAt().isAfter(s.clockIn()) ? s.expiresAt() : s.clockIn();
            int extraBreak = s.breakStarted() == null ? 0 : (int) Math.max(0, Duration.between(s.breakStarted(), end).toMinutes());
            db.sql("""
                    UPDATE attendance_sessions SET clock_out = ?, break_started = NULL, break_minutes = break_minutes + ?, expired = TRUE,
                      flagged = TRUE, verified = FALSE, flag_reason = ?, approval_status = 'PENDING' WHERE id = ? AND clock_out IS NULL""")
                    .param(end).param(extraBreak).param(join(s.flagReason(), noRepunch(end))).param(s.id()).update();
            recompute(employeeId, s.workDate());
        }
    }

    private static String noRepunch(LocalDateTime end) { return "No re-punch by " + hhmm(end); }

    /** The day's latest punch, when it ran out, still waits for HR and nothing was punched after it. Otherwise null. */
    public M.Session lastExpired(long employeeId, LocalDate date) {
        List<M.Session> live = sessionsFor(employeeId, date, date).stream().filter(s -> !"REJECTED".equals(s.approvalStatus())).toList();
        M.Session last = live.isEmpty() ? null : live.get(live.size() - 1);
        return last != null && last.expired() && "PENDING".equals(last.approvalStatus()) ? last : null;
    }

    public static String expiredMessage(M.Session s) {
        return "Your punch ended at " + hhmm(s.clockOut()) + " because you did not punch again. It was sent to HR.";
    }

    /** Punch again before the current punch runs out: it ends now and a new one starts now, so no time is lost. */
    @Transactional
    public M.Session repunch(long employeeId, PunchInput in, Decision decision) {
        lockEmployee(employeeId);
        M.Emp emp = activeEmployee(employeeId);
        M.Session open = openSession(employeeId);
        if (open == null) return clockIn(employeeId, in, decision);   // it ran out a moment ago: simply a new check-in
        if (!canRepunch(open)) {
            LocalDateTime from = repunchFrom(open);
            throw ApiException.conflict(from == null ? "Already clocked in" : "You can punch again from " + hhmm(from));
        }
        Eval ev = verification.evaluate(emp, in);
        String note = gate(ev.issues(), ev.flagged(), decision);
        String photo = ev.flagged() && decision != null && decision.confirm() ? decision.photo() : null;
        if (photo != null && !photo.isBlank()) FaceRequestService.decodePhoto(photo);
        return renew(open, ev, "PORTAL", null, null, in.deviceId(), note, photo);
    }

    @Transactional
    public M.Session renew(M.Session open, Eval ev, String source, Long kioskId, Double faceDistance, Long deviceId, String note, String photo) {
        savePhoto(endSession(open, ev, note).id(), "OUT", photo);
        M.Session s = startSession(open.employeeId(), ev, source, kioskId, faceDistance, deviceId, note);
        savePhoto(s.id(), "IN", photo);
        return s;
    }

    /**
     * HR approved a photo check-in made at {@code at} because the face did not match. If the person was punching again in time,
     * their previous punch ends there and is not held against them.
     */
    void repunchApproved(long employeeId, LocalDateTime at, long hrId) {
        LocalDate d = at.toLocalDate();
        M.Session s = openSession(employeeId, d);
        if (s == null) s = lastExpired(employeeId, d);
        if (s == null || !at.isAfter(s.clockIn()) || !canRepunchAt(s, at)) return;
        int extraBreak = s.breakStarted() == null ? 0 : (int) Math.max(0, Duration.between(s.breakStarted(), at).toMinutes());
        db.sql("UPDATE attendance_sessions SET clock_out = ?, break_started = NULL, break_minutes = break_minutes + ?, expired = FALSE WHERE id = ?")
                .param(at).param(extraBreak).param(s.id()).update();
        // Only the missed re-punch kept it waiting: that is now answered. Any other failed check still needs HR.
        if (s.expired() && noRepunch(s.clockOut()).equals(s.flagReason())) {
            db.sql("UPDATE attendance_sessions SET approval_status = 'APPROVED', flagged = FALSE, verified = TRUE, flag_reason = NULL, approved_by = ?, approved_at = ? WHERE id = ?")
                    .param(hrId).param(now()).param(s.id()).update();
        }
        recompute(employeeId, d);
    }

    /**
     * Serialises everything that reads and then changes one employee's sessions. Call it first inside a transaction:
     * the row lock is held until commit, so two simultaneous punches for the same person run one after the other and the
     * second one sees the first one's result (otherwise both pass the "not clocked in" check and both insert).
     */
    public void lockEmployee(long employeeId) {
        db.sql("SELECT id FROM employees WHERE id = ? FOR UPDATE").param(employeeId).query(Long.class).optional();
        closeOverdue(employeeId);
    }

    @Transactional
    public M.Session clockIn(long employeeId, PunchInput in, Decision decision) {
        lockEmployee(employeeId);
        M.Emp emp = activeEmployee(employeeId);
        requireNoOpen(employeeId);
        Eval ev = verification.evaluate(emp, in);
        String note = gate(ev.issues(), ev.flagged(), decision);
        if (decision != null && decision.photo() != null && !decision.photo().isBlank()) FaceRequestService.decodePhoto(decision.photo());
        M.Session s = startSession(emp.id(), ev, "PORTAL", null, null, in.deviceId(), note);
        if (ev.flagged() && decision != null && decision.confirm()) savePhoto(s.id(), "IN", decision.photo());
        return s;
    }

    @Transactional
    public M.Session clockOut(long employeeId, PunchInput in, Decision decision) {
        lockEmployee(employeeId);
        M.Emp emp = activeEmployee(employeeId);
        M.Session open = requireOpen(employeeId);
        Eval ev = verification.evaluate(emp, in);
        String note = gate(ev.issues(), ev.flagged(), decision);
        if (decision != null && decision.photo() != null && !decision.photo().isBlank()) FaceRequestService.decodePhoto(decision.photo());
        M.Session s = endSession(open, ev, note);
        if (ev.flagged() && decision != null && decision.confirm()) savePhoto(s.id(), "OUT", decision.photo());
        return s;
    }

    @Transactional
    public M.Session startBreak(long employeeId) {
        lockEmployee(employeeId);
        M.Session s = requireOpen(employeeId);
        if (s.breakStarted() != null) throw ApiException.conflict("Break already started");
        db.sql("UPDATE attendance_sessions SET break_started = ? WHERE id = ?").param(now()).param(s.id()).update();
        return session(s.id());
    }

    @Transactional
    public M.Session endBreak(long employeeId) {
        lockEmployee(employeeId);
        M.Session s = requireOpen(employeeId);
        if (s.breakStarted() == null) throw ApiException.conflict("No break in progress");
        int mins = (int) Math.max(0, Duration.between(s.breakStarted(), now()).toMinutes());
        db.sql("UPDATE attendance_sessions SET break_started = NULL, break_minutes = break_minutes + ? WHERE id = ?")
                .param(mins).param(s.id()).update();
        return session(s.id());
    }

    /** Shared by portal, app and kiosk paths. */
    @Transactional
    public M.Session startSession(long employeeId, Eval ev, String source, Long kioskId, Double faceDistance, Long deviceId) {
        return startSession(employeeId, ev, source, kioskId, faceDistance, deviceId, null);
    }

    @Transactional
    public M.Session startSession(long employeeId, Eval ev, String source, Long kioskId, Double faceDistance, Long deviceId, String note) {
        LocalDateTime t = now();
        if (faceDistance == null) faceDistance = ev.faceDistance();
        String status = ev.flagged() ? "PENDING" : "APPROVED";
        var kh = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO attendance_sessions (employee_id, work_date, clock_in, source, verification_method, verified, flagged,
                  flag_reason, latitude, longitude, accuracy_meters, distance_meters, office_location_id, device_id, device_verified,
                  kiosk_id, face_distance, approval_status, employee_note, expires_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")
                .param(employeeId).param(t.toLocalDate()).param(t).param(source).param(ev.method()).param(!ev.flagged())
                .param(ev.flagged()).param(ev.reason()).param(ev.lat()).param(ev.lng()).param(ev.accuracy())
                .param(ev.distance()).param(ev.locationId()).param(deviceId).param(ev.deviceVerified())
                .param(kioskId).param(faceDistance).param(status).param(note).param(expiryFor(t)).update(kh, "id");
        long id = kh.getKey().longValue();
        recompute(employeeId, t.toLocalDate());
        return session(id);
    }

    @Transactional
    public M.Session endSession(M.Session open, Eval ev) {
        return endSession(open, ev, null);
    }

    @Transactional
    public M.Session endSession(M.Session open, Eval ev, String note) {
        LocalDateTime t = now();
        if (open.workDate().isBefore(t.toLocalDate())) {
            throw ApiException.conflict("A previous day's session is still open. Ask HR to set the check-out time.");
        }
        int extraBreak = open.breakStarted() != null ? (int) Math.max(0, Duration.between(open.breakStarted(), t).toMinutes()) : 0;
        boolean flagged = open.flagged() || ev.flagged();
        String reason = join(open.flagReason(), ev.reason());
        db.sql("""
                UPDATE attendance_sessions SET clock_out = ?, break_started = NULL, break_minutes = break_minutes + ?,
                  flagged = ?, verified = ?, flag_reason = ?, approval_status = ?, employee_note = ? WHERE id = ?""")
                .param(t).param(extraBreak).param(flagged).param(!flagged).param(reason)
                // Only a failed check-out reopens an approval: HR may already have approved a flagged check-in.
                .param(ev.flagged() && "APPROVED".equals(open.approvalStatus()) ? "PENDING" : open.approvalStatus())
                .param(join(open.employeeNote(), note)).param(open.id()).update();
        recompute(open.employeeId(), open.workDate());
        return session(open.id());
    }

    private static String join(String a, String b) {
        if (a == null) return b;
        if (b == null) return a;
        return a + "; " + b;
    }

    private M.Emp activeEmployee(long id) {
        M.Emp e = employee(id);
        if (!e.active()) throw ApiException.conflict("Employee is inactive");
        return e;
    }

    private void requireNoOpen(long employeeId) {
        if (openSession(employeeId) != null) throw ApiException.conflict("Already clocked in");
    }

    private M.Session requireOpen(long employeeId) {
        M.Session s = openSession(employeeId);
        if (s == null) {
            M.Session ended = lastExpired(employeeId, now().toLocalDate());
            if (ended != null) throw ApiException.conflict(expiredMessage(ended));
            if (openSession(employeeId, now().toLocalDate().minusDays(1)) != null) {
                throw ApiException.conflict("A previous day's session is still open. Ask HR to set the check-out time.");
            }
            throw ApiException.conflict("Not clocked in");
        }
        return s;
    }

    // ---------- aggregate ----------

    /** Only APPROVED, closed sessions are payable. Overtime applies to the daily total past the standard hours. */
    @Transactional
    public void recompute(long employeeId, LocalDate date) {
        List<M.Session> all = sessionsFor(employeeId, date, date);
        int total = 0, breaks = 0;
        LocalDateTime first = null, last = null, paidUntil = null;
        boolean anyOpen = false;
        for (M.Session s : all) {
            if ("REJECTED".equals(s.approvalStatus())) continue;
            breaks += s.breakMinutes();
            if (first == null || s.clockIn().isBefore(first)) first = s.clockIn();
            if (s.clockOut() == null) { anyOpen = true; continue; }
            if (last == null || s.clockOut().isAfter(last)) last = s.clockOut();
            if ("APPROVED".equals(s.approvalStatus())) {
                // Sessions come in clock-in order. Time covered by an earlier one is not paid twice.
                LocalDateTime start = paidUntil != null && paidUntil.isAfter(s.clockIn()) ? paidUntil : s.clockIn();
                total += (int) Math.max(0, Duration.between(start, s.clockOut()).toMinutes() - s.breakMinutes());
                if (paidUntil == null || s.clockOut().isAfter(paidUntil)) paidUntil = s.clockOut();
            }
        }
        int ot = Math.max(0, total - settings.get().standardDailyHours() * 60);
        LocalDateTime checkOut = anyOpen ? null : last;
        if (first != null) {
            // One atomic statement. The old "UPDATE, and INSERT if nothing was updated" took gap locks on MySQL that made
            // two different employees punching at the same moment deadlock (found under load: rare HTTP 500s).
            db.sql("INSERT INTO attendance (employee_id, work_date, check_in, check_out, break_minutes, worked_minutes, overtime_minutes) VALUES (?,?,?,?,?,?,?) "
                    + "ON DUPLICATE KEY UPDATE check_in = VALUES(check_in), check_out = VALUES(check_out), break_minutes = VALUES(break_minutes), "
                    + "worked_minutes = VALUES(worked_minutes), overtime_minutes = VALUES(overtime_minutes)")
                    .param(employeeId).param(date).param(first).param(checkOut).param(breaks).param(total).param(ot).update();
        } else {
            // No live session left for the day: keep the day row if there is one, but there is nothing to create.
            db.sql("UPDATE attendance SET check_in = ?, check_out = ?, break_minutes = ?, worked_minutes = ?, overtime_minutes = ? WHERE employee_id = ? AND work_date = ?")
                    .param(null).param(checkOut).param(breaks).param(total).param(ot).param(employeeId).param(date).update();
        }
    }

    // ---------- approvals ----------

    /** How many sessions wait for HR. A count, not the list: the HR console asks for this on every page. */
    public int pendingCount() {
        return db.sql("SELECT COUNT(*) FROM attendance_sessions WHERE approval_status = 'PENDING'").query(Integer.class).single();
    }

    public List<M.PendingSession> pending() {
        return db.sql("""
                SELECT s.id, s.employee_id, e.name AS employee_name, e.employee_code, s.work_date, s.clock_in, s.clock_out,
                       s.source, s.flag_reason, s.distance_meters, s.face_distance, s.employee_note,
                       EXISTS (SELECT 1 FROM punch_photos p WHERE p.session_id = s.id AND p.kind = 'IN') AS has_photo_in,
                       EXISTS (SELECT 1 FROM punch_photos p WHERE p.session_id = s.id AND p.kind = 'OUT') AS has_photo_out
                FROM attendance_sessions s JOIN employees e ON e.id = s.employee_id
                WHERE s.approval_status = 'PENDING' ORDER BY s.clock_in DESC""").query(M.PendingSession.class).list();
    }

    @Transactional
    public void approve(long sessionId, long hrId) {
        M.Session s = session(sessionId);
        if ("PENDING".equals(s.approvalStatus()) && s.clockOut() == null && s.workDate().isBefore(now().toLocalDate())) {
            throw ApiException.conflict("Open past session: set the check-out time first");
        }
        decide(s, "APPROVED", hrId);
    }

    @Transactional
    public void reject(long sessionId, long hrId) {
        decide(session(sessionId), "REJECTED", hrId);
    }

    /** Only a waiting session can be decided, so a stale screen cannot overturn an earlier decision. */
    private void decide(M.Session s, String status, long hrId) {
        int n = db.sql("UPDATE attendance_sessions SET approval_status = ?, approved_by = ?, approved_at = ? WHERE id = ? AND approval_status = 'PENDING'")
                .param(status).param(hrId).param(now()).param(s.id()).update();
        if (n == 0) throw ApiException.conflict("Already decided");
        recompute(s.employeeId(), s.workDate());
    }

    // ---------- HR time fixes ----------

    /** Sets in/out on an existing session; the fix approves it. */
    @Transactional
    public M.Session applyToSession(long sessionId, LocalDateTime in, LocalDateTime out, long hrId) {
        validate(in, out);
        M.Session s = session(sessionId);
        lockEmployee(s.employeeId());
        // FOR UPDATE reads what is saved now, including a punch made while this waited for the lock.
        db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE employee_id = ? AND id <> ? AND approval_status <> 'REJECTED' "
                        + "AND clock_in < ? AND (clock_out IS NULL OR clock_out > ?) ORDER BY clock_in FOR UPDATE")
                .param(s.employeeId()).param(sessionId).param(out).param(in).query(M.Session.class).list().stream().findFirst().ifPresent(o -> {
                    throw ApiException.conflict("Those times overlap another punch (" + hhmm(o.clockIn()) + (o.clockOut() == null ? ", still open" : " to " + hhmm(o.clockOut()))
                            + "). Change or reject that one first.");
                });
        write(sessionId, in, out, hrId);
        recompute(s.employeeId(), s.workDate());
        recompute(s.employeeId(), in.toLocalDate());
        return session(sessionId);
    }

    private void write(long sessionId, LocalDateTime in, LocalDateTime out, long hrId) {
        db.sql("""
                UPDATE attendance_sessions SET clock_in = ?, clock_out = ?, work_date = ?, break_started = NULL,
                  approval_status = 'APPROVED', approved_by = ?, approved_at = ?, flagged = FALSE, verified = TRUE WHERE id = ?""")
                .param(in).param(out).param(in.toLocalDate()).param(hrId).param(now()).param(sessionId).update();
    }

    /**
     * Sets the day's check-in and check-out, or creates a MANUAL verified session for a fully missed day.
     * With several sessions the first one starts at {@code in}, the last one ends at {@code out} and the gaps between
     * them stay unpaid. Sessions wholly outside the new times are rejected, so no hour is counted twice.
     */
    @Transactional
    public M.Session applyForDate(long employeeId, LocalDate date, LocalDateTime in, LocalDateTime out, long hrId) {
        validate(in, out);
        if (date == null || !in.toLocalDate().equals(date)) throw ApiException.bad("Check-in must be on the chosen date");
        employee(employeeId);
        lockEmployee(employeeId);
        List<M.Session> live = sessionsFor(employeeId, date, date).stream().filter(s -> !"REJECTED".equals(s.approvalStatus())).toList();
        if (live.isEmpty()) {
            var kh = new GeneratedKeyHolder();
            db.sql("""
                    INSERT INTO attendance_sessions (employee_id, work_date, clock_in, clock_out, source, verification_method, verified,
                      flagged, approval_status, approved_by, approved_at)
                    VALUES (?,?,?,?,'MANUAL','HR',TRUE,FALSE,'APPROVED',?,?)""")
                    .param(employeeId).param(date).param(in).param(out).param(hrId).param(now()).update(kh, "id");
            recompute(employeeId, date);
            return session(kh.getKey().longValue());
        }
        List<M.Session> overlapping = live.stream()
                .filter(s -> s.clockIn().isBefore(out) && (s.clockOut() == null || s.clockOut().isAfter(in))).toList();
        List<M.Session> kept = overlapping.isEmpty() ? List.of(live.get(0)) : overlapping;
        for (M.Session s : live) {
            if (kept.stream().anyMatch(k -> k.id() == s.id())) continue;
            db.sql("UPDATE attendance_sessions SET approval_status = 'REJECTED', break_started = NULL, approved_by = ?, approved_at = ? WHERE id = ?")
                    .param(hrId).param(now()).param(s.id()).update();
        }
        for (int i = 0; i < kept.size(); i++) {
            M.Session s = kept.get(i);
            boolean last = i == kept.size() - 1;
            LocalDateTime start = i == 0 ? in : s.clockIn();
            LocalDateTime end = last ? out : s.clockOut() != null ? s.clockOut() : kept.get(i + 1).clockIn();
            write(s.id(), start, end, hrId);
        }
        recompute(employeeId, date);
        return session(kept.get(0).id());
    }

    /**
     * The session a one-sided correction would change: exactly one of {@code in} and {@code out} is given. Returns null
     * only for a check-in on today with nothing recorded yet. Throws when the correction cannot apply.
     */
    M.Session correctionTarget(long employeeId, LocalDate date, LocalDateTime in, LocalDateTime out) {
        LocalDateTime given = in != null ? in : out;
        if (date == null || !given.toLocalDate().equals(date)) throw ApiException.bad("The time must be on the chosen date");
        if (given.isAfter(now().plusMinutes(5))) throw ApiException.bad("Times cannot be in the future");
        List<M.Session> live = sessionsFor(employeeId, date, date).stream().filter(s -> !"REJECTED".equals(s.approvalStatus())).toList();
        if (in != null) {
            if (live.isEmpty()) {
                if (!date.equals(now().toLocalDate())) throw ApiException.bad("Nothing is recorded on that day: give both check-in and check-out");
                return null;
            }
            M.Session first = live.get(0);
            if (first.clockOut() != null && !in.isBefore(first.clockOut())) throw ApiException.bad("Check-in must be before check-out");
            return first;
        }
        // A punch that ran out counts as open here: the person forgot to punch again and says when they really left.
        M.Session open = live.stream().filter(s -> s.clockOut() == null).findFirst().orElseGet(() -> lastExpired(employeeId, date));
        if (open == null) throw ApiException.bad("There is no open check-in on that day");
        if (!out.isAfter(open.clockIn())) throw ApiException.bad("Check-out must be after check-in");
        return open;
    }

    /** Applies an approved correction request. Either time may be null, meaning "leave that side as it is". */
    @Transactional
    public void applyCorrection(long employeeId, LocalDate date, LocalDateTime in, LocalDateTime out, long hrId) {
        if (in != null && out != null) {
            applyForDate(employeeId, date, in, out, hrId);
            return;
        }
        lockEmployee(employeeId);
        M.Session s = correctionTarget(employeeId, date, in, out);
        if (s == null) {
            db.sql("""
                    INSERT INTO attendance_sessions (employee_id, work_date, clock_in, source, verification_method, verified,
                      flagged, approval_status, approved_by, approved_at, expires_at)
                    VALUES (?,?,?,'MANUAL','HR',TRUE,FALSE,'APPROVED',?,?,?)""")
                    .param(employeeId).param(date).param(in).param(hrId).param(now()).param(expiryFor(in)).update();
        } else if (in != null) {
            // Keeps a break in progress: only the start of the session moves.
            db.sql("UPDATE attendance_sessions SET clock_in = ?, approval_status = 'APPROVED', approved_by = ?, approved_at = ?, flagged = FALSE, verified = TRUE WHERE id = ?")
                    .param(in).param(hrId).param(now()).param(s.id()).update();
        } else {
            int extraBreak = s.breakStarted() != null ? (int) Math.max(0, Duration.between(s.breakStarted(), out).toMinutes()) : 0;
            db.sql("UPDATE attendance_sessions SET break_minutes = break_minutes + ? WHERE id = ?").param(extraBreak).param(s.id()).update();
            write(s.id(), s.clockIn(), out, hrId);
        }
        recompute(employeeId, date);
    }

    void validate(LocalDateTime in, LocalDateTime out) {
        if (in == null || out == null || !out.isAfter(in)) throw ApiException.bad("Check-out must be after check-in");
        LocalDateTime limit = now().plusMinutes(5); // small allowance for clock differences
        if (in.isAfter(limit) || out.isAfter(limit)) throw ApiException.bad("Times cannot be in the future");
        if (Duration.between(in, out).toHours() > 24) throw ApiException.bad("A session cannot exceed 24 hours");
    }

    // ---------- scheduled checks ----------

    /** Added to an approved session that was never checked out; it then waits for HR again. */
    static final String NO_CHECK_OUT = "No check-out";

    /** Open sessions on past days are not paid: flag them for HR. Returns number flagged. */
    @Transactional
    public int flagMissedCheckouts() {
        LocalDate today = now().toLocalDate();
        LocalDate from = today.minusDays(31);
        List<M.Session> stale = db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE clock_out IS NULL AND work_date < ? AND work_date >= ? AND approval_status = 'APPROVED' "
                // A punch with a limit that runs past midnight is closed when it runs out.
                + "AND (expires_at IS NULL OR expires_at < ?)")
                .param(today).param(from).param(now().minusHours(2)).query(M.Session.class).list();
        for (M.Session s : stale) {
            db.sql("UPDATE attendance_sessions SET approval_status = 'PENDING', flagged = TRUE, verified = FALSE, flag_reason = ? WHERE id = ?")
                    .param(join(s.flagReason(), NO_CHECK_OUT)).param(s.id()).update();
        }
        return stale.size();
    }

    /** Sessions open longer than the threshold; each is reported once. */
    @Transactional
    public List<M.Session> longOpenSessions(int hours) {
        LocalDateTime cutoff = now().minusHours(hours);
        List<M.Session> list = db.sql("SELECT " + SESSION_COLS + " FROM attendance_sessions WHERE clock_out IS NULL AND clock_in < ? AND overtime_alert_sent = FALSE")
                .param(cutoff).query(M.Session.class).list();
        for (M.Session s : list) db.sql("UPDATE attendance_sessions SET overtime_alert_sent = TRUE WHERE id = ?").param(s.id()).update();
        return list;
    }
}
