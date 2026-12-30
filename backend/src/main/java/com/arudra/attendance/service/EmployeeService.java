package com.arudra.attendance.service;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@Service
public class EmployeeService {
    private static final Set<String> ROLES = Set.of("ADMIN", "HR", "EMPLOYEE");
    private static final Set<String> METHODS = Set.of("GEO", "OFFICE_DEVICE", "ANY");
    private static final Set<String> MODES = Set.of("OFF", "SOFT", "HARD");
    /** The password the first admin account is created with when none is configured. It is public (it is in the README). */
    public static final String DEFAULT_ADMIN_PASSWORD = "ChangeMe123!";

    public record Input(String employeeCode, String name, String email, String phone, String password, String role,
                        BigDecimal hourlyRate, BigDecimal baseSalary, String attendanceMethod, String deviceBindingMode,
                        Boolean active, LocalDate joinedOn) {}

    private static final String VIEW = "SELECT id, employee_code, name, email, phone, role, active, hourly_rate, base_salary, attendance_method, device_binding_mode, must_change_password, joined_on FROM employees";

    private final JdbcClient db;
    private final PasswordEncoder encoder;

    public EmployeeService(JdbcClient db, PasswordEncoder encoder) {
        this.db = db;
        this.encoder = encoder;
    }

    public List<M.EmpView> list() {
        return db.sql(VIEW + " ORDER BY name").query(M.EmpView.class).list();
    }

    /** The HR list: every employee with face / app / phone status flags. */
    public List<M.EmpRow> listRows() {
        return db.sql("""
                SELECT e.id, e.employee_code, e.name, e.email, e.phone, e.role, e.active, e.hourly_rate, e.base_salary,
                       e.attendance_method, e.device_binding_mode,
                       EXISTS (SELECT 1 FROM employee_face_templates f WHERE f.employee_id = e.id) AS face_enrolled,
                       EXISTS (SELECT 1 FROM app_tokens t WHERE t.employee_id = e.id AND t.revoked_at IS NULL) AS app_paired,
                       EXISTS (SELECT 1 FROM user_devices d WHERE d.employee_id = e.id AND d.status = 'APPROVED') AS phone_approved,
                       e.require_location, e.require_wifi, e.allow_kiosk, e.joined_on
                FROM employees e ORDER BY e.name""").query(M.EmpRow.class).list();
    }

    /** Per-employee switches: check location, check the office network, allow punching at a kiosk. Null leaves a switch as it is. */
    public void setChecks(long id, Boolean requireLocation, Boolean requireWifi, Boolean allowKiosk) {
        get(id);
        db.sql("UPDATE employees SET require_location = COALESCE(?, require_location), require_wifi = COALESCE(?, require_wifi), allow_kiosk = COALESCE(?, allow_kiosk) WHERE id = ?")
                .param(requireLocation).param(requireWifi).param(allowKiosk).param(id).update();
    }


    public M.EmpView get(long id) {
        return db.sql(VIEW + " WHERE id = ?").param(id).query(M.EmpView.class).optional().orElseThrow(() -> ApiException.notFound("Employee"));
    }

    public M.Emp byEmail(String email) {
        return db.sql("SELECT id, employee_code, name, email, phone, password_hash, role, active, hourly_rate, base_salary, attendance_method, device_binding_mode FROM employees WHERE LOWER(email) = LOWER(?)")
                .param(email == null ? "" : email.trim()).query(M.Emp.class).optional().orElse(null);
    }

    public M.Emp byCode(String code) {
        return db.sql("SELECT id, employee_code, name, email, phone, password_hash, role, active, hourly_rate, base_salary, attendance_method, device_binding_mode FROM employees WHERE LOWER(employee_code) = LOWER(?)")
                .param(code == null ? "" : code.trim()).query(M.Emp.class).optional().orElse(null);
    }

    /** Finds an employee by phone number (phones are unique); compares the last 10 digits. */
    public M.Emp byPhone(String phone) {
        if (digits(phone).length() < 7) return null;
        return db.sql("SELECT id, employee_code, name, email, phone, password_hash, role, active, hourly_rate, base_salary, attendance_method, device_binding_mode FROM employees")
                .query(M.Emp.class).list().stream().filter(e -> samePhone(e.phone(), phone)).findFirst().orElse(null);
    }

    /**
     * What failed sign-ins are counted against: the person, however their ID or phone number was typed. Otherwise every new
     * spelling of the same number would get a fresh set of attempts.
     */
    public String attemptKey(String identifier) {
        M.Emp e = byCode(identifier);
        if (e == null) e = byPhone(identifier);
        if (e != null) return "emp:" + e.id();
        String d = digits(identifier);
        return d.length() >= 7 ? "phone:" + d.substring(Math.max(0, d.length() - 10)) : identifier == null ? "" : identifier.trim();
    }

    /** Digits only, so "+91 98765-43210" and "9876543210" compare alike. */
    public static String digits(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    /** Compares the last 10 digits, so a country code typed or omitted does not matter. */
    public static boolean samePhone(String a, String b) {
        String x = digits(a), y = digits(b);
        if (x.length() < 7 || y.length() < 7) return false;
        int n = Math.min(10, Math.min(x.length(), y.length()));
        return x.substring(x.length() - n).equals(y.substring(y.length() - n));
    }

    /** An employee changing their own password; the current one must match. */
    public void changeOwnPassword(long id, String current, String next) {
        M.Emp e = db.sql("SELECT id, employee_code, name, email, phone, password_hash, role, active, hourly_rate, base_salary, attendance_method, device_binding_mode FROM employees WHERE id = ?")
                .param(id).query(M.Emp.class).optional().orElse(null);
        if (e == null || !passwordMatches(e, current)) throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "BAD_PASSWORD", "Current password is wrong");
        if (next == null || next.length() < 8) throw ApiException.bad("New password must be at least 8 characters");
        if (next.equals(current)) throw ApiException.bad("New password must be different from the current one");
        if (DEFAULT_ADMIN_PASSWORD.equals(next)) throw ApiException.bad("Choose a different password: that one is the well-known default");
        db.sql("UPDATE employees SET password_hash = ?, must_change_password = FALSE WHERE id = ?").param(encoder.encode(next)).param(id).update();
    }

    public boolean passwordMatches(M.Emp e, String raw) {
        return raw != null && encoder.matches(raw, e.passwordHash());
    }

    public M.EmpView create(Input in) {
        require(in.employeeCode(), "Employee code");
        require(in.name(), "Name");
        require(in.email(), "Email");
        validateFields(in);
        if (digits(in.phone()).length() < 7) throw ApiException.bad("A phone number is required (it is part of the employee login)");
        assertPhoneFree(in.phone(), null);
        if (in.password() == null || in.password().length() < 8) throw ApiException.bad("Password must be at least 8 characters");
        String role = in.role() == null ? "EMPLOYEE" : in.role();
        String method = in.attendanceMethod() == null ? "GEO" : in.attendanceMethod();
        check(role, ROLES, "role");
        check(method, METHODS, "attendanceMethod");
        if (in.deviceBindingMode() != null) check(in.deviceBindingMode(), MODES, "deviceBindingMode");
        try {
            var kh = new GeneratedKeyHolder();
            db.sql("INSERT INTO employees (employee_code, name, email, phone, password_hash, role, hourly_rate, base_salary, attendance_method, device_binding_mode, joined_on) VALUES (?,?,?,?,?,?,?,?,?,?,?)")
                    .param(in.employeeCode().trim()).param(in.name().trim()).param(in.email().trim().toLowerCase()).param(digits(in.phone()))
                    .param(encoder.encode(in.password())).param(role)
                    .param(in.hourlyRate() == null ? BigDecimal.ZERO : in.hourlyRate())
                    .param(in.baseSalary() == null ? BigDecimal.ZERO : in.baseSalary()).param(method).param(in.deviceBindingMode()).param(in.joinedOn())
                    .update(kh, "id");
            return get(kh.getKey().longValue());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("Employee code or email already exists");
        }
    }

    /** Permanently removes an employee and everything recorded for them (attendance, photos, face data, leave, pay, payslips). */
    @org.springframework.transaction.annotation.Transactional
    public void delete(long id, long actorId) {
        M.EmpView cur = get(id);
        if (id == actorId) throw ApiException.bad("You cannot delete your own account");
        if ("ADMIN".equals(cur.role()) && cur.active()) {
            Integer others = db.sql("SELECT COUNT(*) FROM employees WHERE role = 'ADMIN' AND active = TRUE AND id <> ?").param(id).query(Integer.class).single();
            if (others == 0) throw ApiException.bad("At least one active admin is required");
        }
        db.sql("DELETE FROM punch_photos WHERE session_id IN (SELECT id FROM attendance_sessions WHERE employee_id = ?)").param(id).update();
        for (String t : new String[]{"attendance_sessions", "attendance", "user_device_events", "user_devices", "app_tokens", "pairing_codes",
                "employee_face_templates", "attendance_correction_requests", "face_requests", "leave_requests", "employee_pay",
                "lop_overrides", "employee_off_rules", "off_day_requests", "payslips"}) {
            db.sql("DELETE FROM " + t + " WHERE employee_id = ?").param(id).update();
        }
        db.sql("DELETE FROM employees WHERE id = ?").param(id).update();
    }

    public M.EmpView update(long id, Input in, long actorId) {
        validateFields(in);
        M.EmpView cur = get(id);
        String role = in.role() == null ? cur.role() : in.role();
        String method = in.attendanceMethod() == null ? cur.attendanceMethod() : in.attendanceMethod();
        boolean newActive = in.active() == null ? cur.active() : in.active();
        if (id == actorId) {
            if (!newActive) throw ApiException.bad("You cannot deactivate your own account");
            if (!role.equals(cur.role())) throw ApiException.bad("You cannot change your own role");
        }
        boolean losesAdmin = "ADMIN".equals(cur.role()) && cur.active() && (!"ADMIN".equals(role) || !newActive);
        if (losesAdmin) {
            Integer others = db.sql("SELECT COUNT(*) FROM employees WHERE role = 'ADMIN' AND active = TRUE AND id <> ?")
                    .param(id).query(Integer.class).single();
            if (others == 0) throw ApiException.bad("At least one active admin is required");
        }
        check(role, ROLES, "role");
        check(method, METHODS, "attendanceMethod");
        if (in.deviceBindingMode() != null) check(in.deviceBindingMode(), MODES, "deviceBindingMode");
        String phone = cur.phone();
        if (in.phone() != null && !in.phone().isBlank()) {
            if (digits(in.phone()).length() < 7) throw ApiException.bad("Invalid phone number");
            assertPhoneFree(in.phone(), id);
            phone = digits(in.phone());
        }
        String code = cur.employeeCode();
        if (in.employeeCode() != null) {
            require(in.employeeCode(), "Employee code");
            code = in.employeeCode().trim();
        }
        String email = cur.email();
        if (in.email() != null) {
            require(in.email(), "Email");
            email = in.email().trim().toLowerCase();
        }
        try {
            db.sql("UPDATE employees SET employee_code = ?, email = ?, name = ?, phone = ?, role = ?, hourly_rate = ?, base_salary = ?, attendance_method = ?, device_binding_mode = ?, active = ?, joined_on = COALESCE(?, joined_on) WHERE id = ?")
                    .param(code).param(email)
                    .param(in.name() == null ? cur.name() : in.name().trim()).param(phone)
                    .param(role).param(in.hourlyRate() == null ? cur.hourlyRate() : in.hourlyRate())
                    .param(in.baseSalary() == null ? cur.baseSalary() : in.baseSalary()).param(method)
                    .param(in.deviceBindingMode() == null ? cur.deviceBindingMode() : in.deviceBindingMode())
                    .param(in.active() == null ? cur.active() : in.active()).param(in.joinedOn()).param(id).update();
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("Employee code or email already exists");
        }
        if (in.password() != null && !in.password().isBlank()) {
            if (in.password().length() < 8) throw ApiException.bad("Password must be at least 8 characters");
            db.sql("UPDATE employees SET password_hash = ? WHERE id = ?").param(encoder.encode(in.password())).param(id).update();
        }
        return get(id);
    }

    public List<M.RegisterRow> register(LocalDate date) {
        return db.sql("""
                SELECT e.id AS employee_id, e.name AS employee_name, e.employee_code, a.check_in, a.check_out,
                       a.worked_minutes, a.overtime_minutes,
                       (SELECT t.code FROM leave_requests r JOIN leave_types t ON t.id = r.leave_type_id
                         WHERE r.employee_id = e.id AND r.status = 'APPROVED' AND ? BETWEEN r.start_date AND r.end_date LIMIT 1) AS leave_type,
                       (SELECT h.name FROM holidays h WHERE h.holiday_date = ?) AS holiday
                FROM employees e LEFT JOIN attendance a ON a.employee_id = e.id AND a.work_date = ?
                WHERE e.active = TRUE ORDER BY e.name""").param(date).param(date).param(date).query(M.RegisterRow.class).list();
    }

    private void assertPhoneFree(String phone, Long exceptId) {
        for (M.EmpView e : list()) {
            if ((exceptId == null || e.id() != exceptId) && samePhone(e.phone(), phone)) {
                throw ApiException.conflict("That phone number already belongs to " + e.name());
            }
        }
    }

    private static final BigDecimal MAX_HOURLY_RATE = new BigDecimal("99999999.99");     // DECIMAL(10,2)
    private static final BigDecimal MAX_BASE_SALARY = new BigDecimal("9999999999.99");   // DECIMAL(12,2)

    /** Lengths and ranges that match the database columns, so bad input is a 400 instead of a database error (500). */
    private static void validateFields(Input in) {
        maxLength(in.employeeCode(), 32, "Employee code");
        maxLength(in.name(), 120, "Name");
        maxLength(in.email(), 160, "Email");
        if (in.phone() != null && digits(in.phone()).length() > 32) throw ApiException.bad("Phone number is too long");
        if (in.joinedOn() != null && (in.joinedOn().getYear() < 1950 || in.joinedOn().isAfter(LocalDate.now().plusYears(1))))
            throw ApiException.bad("Check the joining date");
        money(in.hourlyRate(), MAX_HOURLY_RATE, "Hourly rate");
        money(in.baseSalary(), MAX_BASE_SALARY, "Base salary");
    }

    private static void maxLength(String v, int max, String what) {
        if (v != null && v.trim().length() > max) throw ApiException.bad(what + " is too long (at most " + max + " characters)");
    }

    private static void money(BigDecimal v, BigDecimal max, String what) {
        if (v == null) return;
        if (v.signum() < 0) throw ApiException.bad(what + " cannot be negative");
        if (v.compareTo(max) > 0) throw ApiException.bad(what + " is too large");
    }

    private static void require(String v, String what) {
        if (v == null || v.isBlank()) throw ApiException.bad(what + " is required");
    }

    private static void check(String v, Set<String> allowed, String field) {
        if (!allowed.contains(v)) throw ApiException.bad(field + " must be one of " + allowed);
    }
}
