package com.arudra.attendance.web;

import com.arudra.attendance.config.Actor;
import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import com.arudra.attendance.service.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/hr")
public class HrController {
    public record LocationBody(String name, Double latitude, Double longitude, Integer radiusMeters, Boolean active) {}
    public record IdsBody(List<Long> ids) {}
    public record ApplyDate(Long employeeId, LocalDate date, LocalDateTime checkIn, LocalDateTime checkOut) {}
    public record ApplySession(Long sessionId, LocalDateTime checkIn, LocalDateTime checkOut) {}
    public record KioskBody(String name, String verifyMode) {}
    public record FaceBody(List<double[]> descriptors) {}
    public record PayrollBody(String period, String mode) {}
    public record AdjustBody(BigDecimal amount) {}

    private final EmployeeService employees;
    private final TimeService time;
    private final CorrectionService corrections;
    private final DeviceService devices;
    private final KioskService kiosks;
    private final AppPairingService pairing;
    private final PayrollService payroll;
    private final JdbcClient db;
    private final NetworkService networks;
    private final FaceRequestService faceRequests;
    private final ClientIp clientIp;
    private final ReportService reports;

    public HrController(EmployeeService employees, TimeService time, CorrectionService corrections, DeviceService devices,
                        KioskService kiosks, AppPairingService pairing, PayrollService payroll, JdbcClient db,
                        NetworkService networks, ClientIp clientIp, FaceRequestService faceRequests, ReportService reports) {
        this.reports = reports;
        this.faceRequests = faceRequests;
        this.networks = networks;
        this.clientIp = clientIp;
        this.employees = employees;
        this.time = time;
        this.corrections = corrections;
        this.devices = devices;
        this.kiosks = kiosks;
        this.pairing = pairing;
        this.payroll = payroll;
        this.db = db;
    }

    // employees
    @GetMapping("/employees") public List<M.EmpRow> employees(@RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset, jakarta.servlet.http.HttpServletResponse res) { return Paging.of(employees.listRows(), limit, offset, res); }
    /** Admin accounts (creating one, promoting to it, editing or resetting one, pairing a phone to one) are for admins only. */
    private static void adminOnly(Actor a, String role) {
        if ("ADMIN".equals(role) && !"ADMIN".equals(a.role())) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "FORBIDDEN", "Only an admin can create or change admin accounts");
        }
    }

    @PostMapping("/employees")
    public M.EmpView createEmployee(@AuthenticationPrincipal Actor a, @RequestBody EmployeeService.Input in) {
        adminOnly(a, in.role());
        return employees.create(in);
    }

    @PutMapping("/employees/{id}")
    public M.EmpView updateEmployee(@AuthenticationPrincipal Actor a, @PathVariable long id, @RequestBody EmployeeService.Input in) {
        adminOnly(a, in.role());
        adminOnly(a, employees.get(id).role());
        return employees.update(id, in, a.employeeId());
    }

    @DeleteMapping("/employees/{id}")
    public Map<String, String> deleteEmployee(@AuthenticationPrincipal Actor a, @PathVariable long id) {
        adminOnly(a, employees.get(id).role());
        employees.delete(id, a.employeeId());
        return Map.of("status", "DELETED");
    }

    public record ChecksBody(Boolean requireLocation, Boolean requireWifi, Boolean allowKiosk) {}

    @PutMapping("/employees/{id}/checks")
    public Map<String, String> checks(@AuthenticationPrincipal Actor a, @PathVariable long id, @RequestBody ChecksBody b) {
        adminOnly(a, employees.get(id).role());
        employees.setChecks(id, b.requireLocation(), b.requireWifi(), b.allowKiosk());
        return Map.of("status", "SAVED");
    }

    @PostMapping("/employees/{id}/app-code")
    public Map<String, String> appCode(@AuthenticationPrincipal Actor a, @PathVariable long id) {
        adminOnly(a, employees.get(id).role());
        return Map.of("code", pairing.createCode(id));
    }

    @PostMapping("/employees/{id}/app-revoke")
    public Map<String, String> appRevoke(@PathVariable long id) { pairing.revokeForEmployee(id); return Map.of("status", "REVOKED"); }

    /** Removes all face data (templates and photos) for one person. Admin accounts only by admins, like every other change to them. */
    @DeleteMapping("/employees/{id}/face")
    public Map<String, Object> deleteFace(@AuthenticationPrincipal Actor a, @PathVariable long id) {
        adminOnly(a, employees.get(id).role());
        return Map.of("status", "DELETED", "rowsRemoved", kiosks.deleteFace(id));
    }

    @PostMapping("/employees/{id}/face")
    public Map<String, String> enrolFace(@PathVariable long id, @RequestBody FaceBody b) { kiosks.enrolFace(id, b.descriptors()); return Map.of("status", "ENROLLED"); }

    // locations
    @GetMapping("/attendance/locations")
    public List<M.Location> locations() {
        return db.sql("SELECT id, name, latitude, longitude, radius_meters, active FROM attendance_locations ORDER BY id").query(M.Location.class).list();
    }

    @PostMapping("/attendance/locations")
    public Map<String, String> addLocation(@RequestBody LocationBody b) {
        if (b.name() == null || b.name().isBlank() || b.latitude() == null || b.longitude() == null || b.radiusMeters() == null || b.radiusMeters() < 10) {
            throw ApiException.bad("name, latitude, longitude and radiusMeters (>= 10) are required");
        }
        checkLocation(b);
        db.sql("INSERT INTO attendance_locations (name, latitude, longitude, radius_meters) VALUES (?,?,?,?)")
                .param(b.name()).param(b.latitude()).param(b.longitude()).param(b.radiusMeters()).update();
        return Map.of("status", "CREATED");
    }

    @PutMapping("/attendance/locations/{id}")
    public Map<String, String> updateLocation(@PathVariable long id, @RequestBody LocationBody b) {
        checkLocation(b);
        int n = db.sql("UPDATE attendance_locations SET name = COALESCE(?, name), latitude = COALESCE(?, latitude), longitude = COALESCE(?, longitude), radius_meters = COALESCE(?, radius_meters), active = COALESCE(?, active) WHERE id = ?")
                .param(b.name()).param(b.latitude()).param(b.longitude()).param(b.radiusMeters()).param(b.active()).param(id).update();
        if (n == 0) throw ApiException.notFound("Location");
        return Map.of("status", "UPDATED");
    }

    /** Ranges for whatever is present (an update may send only some fields). */
    private static void checkLocation(LocationBody b) {
        if (b.name() != null && b.name().trim().length() > 120) throw ApiException.bad("name is too long (at most 120 characters)");
        if (b.latitude() != null && !(b.latitude() >= -90 && b.latitude() <= 90)) throw ApiException.bad("latitude must be between -90 and 90");
        if (b.longitude() != null && !(b.longitude() >= -180 && b.longitude() <= 180)) throw ApiException.bad("longitude must be between -180 and 180");
        if (b.radiusMeters() != null && (b.radiusMeters() < 10 || b.radiusMeters() > 100_000)) throw ApiException.bad("radiusMeters must be between 10 and 100000");
    }

    // office networks (WiFi verification)
    public record NetworkBody(String name, String cidr, String bssid, Boolean active) {}

    @GetMapping("/networks") public List<NetworkService.Net> networks() { return networks.list(); }
    @GetMapping("/networks/my-ip") public Map<String, String> myIp(jakarta.servlet.http.HttpServletRequest req) { return Map.of("ip", clientIp.of(req)); }
    @PostMapping("/networks") public Map<String, String> addNetwork(@RequestBody NetworkBody b) { networks.add(b.name(), b.cidr(), b.bssid()); return Map.of("status", "CREATED"); }
    /** With a name: replaces the name and both addresses. With active: switches the check on or off. */
    @PutMapping("/networks/{id}") public Map<String, String> updateNetwork(@PathVariable long id, @RequestBody NetworkBody b) {
        if (b.name() == null && b.active() == null) throw ApiException.bad("name or active is required");
        if (b.name() != null) networks.update(id, b.name(), b.cidr(), b.bssid());
        if (b.active() != null) networks.setActive(id, b.active());
        return Map.of("status", "UPDATED");
    }
    @DeleteMapping("/networks/{id}") public Map<String, String> deleteNetwork(@PathVariable long id) { networks.delete(id); return Map.of("status", "DELETED"); }

    // photo approval requests (face did not match)
    @GetMapping("/face-requests") public List<M.FaceRequestView> faceRequests(@RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset, jakarta.servlet.http.HttpServletResponse res) { return Paging.of(faceRequests.pending(), limit, offset, res); }

    @GetMapping(value = "/face-requests/{id}/photo", produces = org.springframework.http.MediaType.IMAGE_JPEG_VALUE)
    public byte[] faceRequestPhoto(@PathVariable long id) { return faceRequests.photo(id); }

    @PostMapping("/face-requests/{id}/approve")
    public Map<String, String> approveFaceRequest(@AuthenticationPrincipal Actor a, @PathVariable long id) { faceRequests.approve(id, a.employeeId()); return Map.of("status", "APPROVED"); }

    @PostMapping("/face-requests/{id}/reject")
    public Map<String, String> rejectFaceRequest(@AuthenticationPrincipal Actor a, @PathVariable long id) { faceRequests.reject(id, a.employeeId()); return Map.of("status", "REJECTED"); }

    // approvals
    @GetMapping("/attendance/pending") public List<M.PendingSession> pending(@RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset, jakarta.servlet.http.HttpServletResponse res) { return Paging.of(time.pending(), limit, offset, res); }
    @GetMapping("/attendance/pending/count") public Map<String, Integer> pendingCount() { return Map.of("count", time.pendingCount()); }

    @PostMapping("/attendance/sessions/{id}/approve")
    public Map<String, String> approve(@AuthenticationPrincipal Actor a, @PathVariable long id) { time.approve(id, a.employeeId()); return Map.of("status", "APPROVED"); }

    @GetMapping(value = "/attendance/sessions/{id}/photo", produces = org.springframework.http.MediaType.IMAGE_JPEG_VALUE)
    public byte[] punchPhoto(@PathVariable long id, @RequestParam(defaultValue = "IN") String kind) {
        return time.punchPhoto(id, "OUT".equalsIgnoreCase(kind) ? "OUT" : "IN");
    }

    @PostMapping("/attendance/sessions/{id}/reject")
    public Map<String, String> reject(@AuthenticationPrincipal Actor a, @PathVariable long id) { time.reject(id, a.employeeId()); return Map.of("status", "REJECTED"); }

    @PostMapping("/attendance/sessions/approve-many")
    public Map<String, Object> approveMany(@AuthenticationPrincipal Actor a, @RequestBody IdsBody b) {
        int ok = 0;
        List<String> failed = new java.util.ArrayList<>();
        for (Long id : b.ids()) {
            try { time.approve(id, a.employeeId()); ok++; } catch (ApiException e) { failed.add(id + ": " + e.getMessage()); }
        }
        return Map.of("approved", ok, "failed", failed);
    }

    @GetMapping("/attendance/register")
    public List<M.RegisterRow> register(@RequestParam LocalDate date) { return employees.register(date); }

    @GetMapping("/attendance/sessions")
    public List<M.Session> sessionsOn(@RequestParam LocalDate date) { return time.sessionsOn(date); }

    // corrections
    /** Monthly register: every active employee, or one employee (any status) when employeeId is given. */
    @GetMapping("/attendance/report")
    public ReportService.Report report(@RequestParam String month, @RequestParam(required = false) Long employeeId) { return reports.month(month, employeeId); }

    @GetMapping("/attendance/corrections") public List<M.CorrectionView> pendingCorrections() { return corrections.pending(); }

    @PostMapping("/attendance/corrections/{id}/approve")
    public Map<String, String> approveCorrection(@AuthenticationPrincipal Actor a, @PathVariable long id) { corrections.approve(id, a.employeeId()); return Map.of("status", "APPROVED"); }

    @PostMapping("/attendance/corrections/{id}/reject")
    public Map<String, String> rejectCorrection(@AuthenticationPrincipal Actor a, @PathVariable long id) { corrections.reject(id, a.employeeId()); return Map.of("status", "REJECTED"); }

    @PostMapping("/attendance/corrections/apply")
    public M.Session apply(@AuthenticationPrincipal Actor a, @RequestBody ApplyDate b) {
        return time.applyForDate(b.employeeId(), b.date(), b.checkIn(), b.checkOut(), a.employeeId());
    }

    @PostMapping("/attendance/corrections/apply-session")
    public M.Session applySession(@AuthenticationPrincipal Actor a, @RequestBody ApplySession b) {
        return time.applyToSession(b.sessionId(), b.checkIn(), b.checkOut(), a.employeeId());
    }

    // devices
    @GetMapping("/attendance/devices") public List<M.Device> devices() { return devices.list(null); }
    @PostMapping("/attendance/devices/{id}/approve") public Map<String, String> approveDevice(@PathVariable long id) { devices.approve(id); return Map.of("status", "APPROVED"); }
    @PostMapping("/attendance/devices/{id}/revoke") public Map<String, String> revokeDevice(@PathVariable long id) { devices.revoke(id); return Map.of("status", "REVOKED"); }

    // kiosks
    @GetMapping("/kiosks") public List<M.Kiosk> kiosks() { return kiosks.list(); }
    @PostMapping("/kiosks") public Map<String, Object> createKiosk(@RequestBody KioskBody b) {
        if (b.name() == null || b.name().isBlank()) throw ApiException.bad("name is required");
        return kiosks.create(b.name(), b.verifyMode());
    }
    @PostMapping("/kiosks/{id}/pair-code") public Map<String, String> pairCode(@PathVariable long id) { return Map.of("code", kiosks.newPairCode(id)); }
    @DeleteMapping("/kiosks/{id}") public Map<String, String> deactivateKiosk(@PathVariable long id) { kiosks.deactivate(id); return Map.of("status", "DEACTIVATED"); }

    // payroll
    @PostMapping("/payroll/generate")
    public Map<String, Object> generate(@AuthenticationPrincipal Actor a, @RequestBody PayrollBody b) {
        return Map.of("runId", payroll.generate(b.period(), b.mode(), a.employeeId()));
    }
    @GetMapping("/payroll/runs") public List<M.Run> runs(@RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset, jakarta.servlet.http.HttpServletResponse res) { return Paging.of(payroll.runs(), limit, offset, res); }
    @GetMapping("/payroll/runs/{id}/payslips") public List<M.PayslipView> payslips(@PathVariable long id, @RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset, jakarta.servlet.http.HttpServletResponse res) { return Paging.of(payroll.payslips(id), limit, offset, res); }
    @DeleteMapping("/payroll/runs/{id}")
    public Map<String, String> deleteRun(@PathVariable long id) {
        payroll.deleteRun(id);
        return Map.of("status", "DELETED");
    }
    @PutMapping("/payroll/payslips/{id}")
    public Map<String, String> editPayslip(@PathVariable long id, @RequestBody PayrollService.Edit b) {
        payroll.edit(id, b);
        return Map.of("status", "UPDATED");
    }
    @PostMapping("/payroll/payslips/{id}/adjust")
    public Map<String, String> adjust(@PathVariable long id, @RequestBody AdjustBody b) {
        if (b.amount() == null) throw ApiException.bad("amount is required");
        payroll.adjust(id, b.amount());
        return Map.of("status", "ADJUSTED");
    }
}
