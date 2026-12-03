package com.arudra.attendance.service;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class CorrectionService {
    private final JdbcClient db;
    private final TimeService time;

    public CorrectionService(JdbcClient db, TimeService time) {
        this.db = db;
        this.time = time;
    }

    @Transactional
    public void request(long employeeId, LocalDate date, LocalDateTime in, LocalDateTime out, String reason) {
        if (in == null && out == null) throw ApiException.bad("Give a check-in or a check-out time");
        if (in != null && out != null) time.validate(in, out);
        if (reason == null || reason.isBlank()) throw ApiException.bad("Reason is required");
        time.lockEmployee(employeeId);
        if (in == null || out == null) time.correctionTarget(employeeId, date, in, out);
        else if (date == null || !in.toLocalDate().equals(date)) throw ApiException.bad("Check-in must be on the chosen date");
        int waiting = db.sql("SELECT COUNT(*) FROM attendance_correction_requests WHERE employee_id = ? AND work_date = ? AND status = 'PENDING'")
                .param(employeeId).param(date).query(Integer.class).single();
        if (waiting > 0) throw ApiException.conflict("You already have a request waiting for this day");
        // "Original" is the whole day: first check-in to last check-out (none while a session is still open).
        List<M.Session> live = time.sessionsFor(employeeId, date, date).stream().filter(s -> !"REJECTED".equals(s.approvalStatus())).toList();
        LocalDateTime wasIn = live.isEmpty() ? null : live.get(0).clockIn();
        LocalDateTime wasOut = live.stream().anyMatch(s -> s.clockOut() == null) ? null
                : live.stream().map(M.Session::clockOut).max(LocalDateTime::compareTo).orElse(null);
        db.sql("""
                INSERT INTO attendance_correction_requests (employee_id, work_date, original_in, original_out, requested_in, requested_out, reason)
                VALUES (?,?,?,?,?,?,?)""")
                .param(employeeId).param(date).param(wasIn).param(wasOut)
                .param(in).param(out).param(reason.trim()).update();
    }

    public List<M.Correction> mine(long employeeId) {
        return db.sql("SELECT id, employee_id, work_date, original_in, original_out, requested_in, requested_out, reason, status FROM attendance_correction_requests WHERE employee_id = ? ORDER BY id DESC")
                .param(employeeId).query(M.Correction.class).list();
    }

    public List<M.CorrectionView> pending() {
        return db.sql("""
                SELECT c.id, c.employee_id, e.name AS employee_name, c.work_date, c.original_in, c.original_out,
                       c.requested_in, c.requested_out, c.reason, c.status
                FROM attendance_correction_requests c JOIN employees e ON e.id = c.employee_id
                WHERE c.status = 'PENDING' ORDER BY c.id""").query(M.CorrectionView.class).list();
    }

    @Transactional
    public void approve(long id, long hrId) {
        M.Correction c = load(id);
        if (!"PENDING".equals(c.status())) throw ApiException.conflict("Already decided");
        time.applyCorrection(c.employeeId(), c.workDate(), c.requestedIn(), c.requestedOut(), hrId);
        db.sql("UPDATE attendance_correction_requests SET status = 'APPROVED', decided_by = ?, decided_at = ? WHERE id = ?")
                .param(hrId).param(time.now()).param(id).update();
    }

    @Transactional
    public void reject(long id, long hrId) {
        M.Correction c = load(id);
        if (!"PENDING".equals(c.status())) throw ApiException.conflict("Already decided");
        db.sql("UPDATE attendance_correction_requests SET status = 'REJECTED', decided_by = ?, decided_at = ? WHERE id = ?")
                .param(hrId).param(time.now()).param(id).update();
    }

    private M.Correction load(long id) {
        return db.sql("SELECT id, employee_id, work_date, original_in, original_out, requested_in, requested_out, reason, status FROM attendance_correction_requests WHERE id = ?")
                .param(id).query(M.Correction.class).optional().orElseThrow(() -> ApiException.notFound("Correction"));
    }
}
