package com.arudra.attendance.service;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * Pay comes from approved attendance hours, plus a day of standard hours for each paid holiday and each paid leave day.
 * HOURLY = hours x rate. MONTHLY = base / (standard hours x scheduled days) x hours, capped at base.
 * Overtime is paid at rate x multiplier in both modes. Active deduction rules are taken from gross.
 * Scheduled days are the month's days minus weekly offs; holidays stay in that count because they are paid back as credit.
 */
@Service
public class PayrollService {
    private final JdbcClient db;
    private final SettingsService settings;
    private final CalendarService calendar;
    private final LeaveService leave;
    private final DeductionService deductions;
    private final PolicyService policies;
    private final DayRulesService days;
    private final java.time.Clock clock;

    public PayrollService(JdbcClient db, SettingsService settings, CalendarService calendar, LeaveService leave, DeductionService deductions,
                          PolicyService policies, DayRulesService days, java.time.Clock clock) {
        this.clock = clock;
        this.policies = policies;
        this.days = days;
        this.db = db;
        this.settings = settings;
        this.calendar = calendar;
        this.leave = leave;
        this.deductions = deductions;
    }

    public record Calc(BigDecimal regularHours, BigDecimal overtimeHours, BigDecimal gross) {}

    /** The pay maths, free of any lookups so it can be tested on its own. */
    public static Calc calculate(String mode, int regularMinutes, int overtimeMinutes, BigDecimal hourlyRate, BigDecimal baseSalary,
                                 int scheduledDays, int standardDailyHours, BigDecimal overtimeMultiplier) {
        BigDecimal reg = hours(regularMinutes);
        BigDecimal ot = hours(overtimeMinutes);
        BigDecimal rate = hourlyRate;
        BigDecimal regularPay;
        if ("MONTHLY".equals(mode)) {
            BigDecimal denom = BigDecimal.valueOf((long) standardDailyHours * Math.max(1, scheduledDays));
            rate = baseSalary.divide(denom, 6, RoundingMode.HALF_UP);
            regularPay = rate.multiply(reg).min(baseSalary);
        } else {
            regularPay = hourlyRate.multiply(reg);
        }
        BigDecimal otPay = rate.multiply(ot).multiply(overtimeMultiplier);
        return new Calc(reg, ot, regularPay.add(otPay).setScale(2, RoundingMode.HALF_UP));
    }

    private static BigDecimal hours(int minutes) {
        return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
    }

    /** One employee's pay for a month, before it is saved as a payslip. */
    public record Line(long employeeId, String employeeName, String mode, BigDecimal regularHours, BigDecimal overtimeHours, BigDecimal gross,
                       BigDecimal deductions, String deductionDetail, BigDecimal net, double paidLeaveDays, double unpaidLeaveDays, int holidayDays,
                       BigDecimal creditHours, BigDecimal lopDays, BigDecimal lopAmount, BigDecimal allowances, BigDecimal bonus, Integer score, boolean lopApplied,
                       String shortfallMethod, BigDecimal requiredHours, BigDecimal shortfallHours, BigDecimal shortfallAmount, BigDecimal extraHours, BigDecimal extraAmount,
                       /** Something HR should look at before generating (for example pay of 0 for someone who worked), or null. */
                       String warning) {}

    /**
     * Pay of 0 for someone who worked is almost always a setup mistake (no rate for the pay mode that applies), so say so in the
     * preview instead of letting HR generate a run full of zeros.
     */
    static String payWarning(BigDecimal hourlyRate, BigDecimal baseSalary, String mode, BigDecimal workedHours, boolean hasCredit, BigDecimal gross) {
        if (gross.signum() != 0 || (workedHours.signum() <= 0 && !hasCredit)) return null;
        boolean hourly = "HOURLY".equals(mode);
        BigDecimal rate = hourly ? hourlyRate : baseSalary;
        if (rate != null && rate.signum() != 0) return null;
        BigDecimal other = hourly ? baseSalary : hourlyRate;
        if (other != null && other.signum() != 0) {
            return "Pay mode is " + (hourly ? "hourly" : "monthly") + " but only a " + (hourly ? "monthly salary" : "hourly rate") + " is set, so pay is 0. Change this employee's pay mode (Employees, Pay) or enter a " + (hourly ? "rate per hour" : "monthly salary") + ".";
        }
        return "No " + (hourly ? "hourly rate" : "monthly salary") + " is set, so pay is 0. Set one under Employees before generating.";
    }

    /** Working days used as the monthly divisor, by the company's chosen basis. */
    public static int workingDays(String basis, YearMonth ym, int scheduledDays) {
        return switch (basis == null ? "SCHEDULED" : basis) {
            case "CALENDAR" -> ym.lengthOfMonth();
            case "FIXED_26" -> 26;
            case "FIXED_30" -> 30;
            default -> scheduledDays;
        };
    }

    /** Overtime that counts for pay on one day: only what is beyond the threshold, and no more than the daily cap (0 = no cap). */
    public static int effectiveOvertime(int overtimeMinutes, int afterMinutes, int capMinutes) {
        int ot = Math.max(0, overtimeMinutes - Math.max(0, afterMinutes));
        return capMinutes > 0 ? Math.min(ot, capMinutes) : ot;
    }

    /** Monthly pay when loss-of-pay rules are on: base minus a day's pay per loss-of-pay day, plus overtime. Allowances shrink the same way. */
    public static Calc calculateMonthlyLop(BigDecimal baseSalary, BigDecimal allowances, double lopDays, int workingDays, int overtimeMinutes,
                                           int standardDailyHours, BigDecimal overtimeMultiplier, boolean otEligible) {
        int wd = Math.max(1, workingDays);
        BigDecimal dayPay = baseSalary.divide(BigDecimal.valueOf(wd), 6, RoundingMode.HALF_UP);
        BigDecimal lopCut = dayPay.multiply(BigDecimal.valueOf(Math.min(lopDays, wd)));
        BigDecimal regular = baseSalary.subtract(lopCut).max(BigDecimal.ZERO);
        BigDecimal rate = baseSalary.divide(BigDecimal.valueOf((long) standardDailyHours * wd), 6, RoundingMode.HALF_UP);
        BigDecimal otPay = otEligible ? rate.multiply(hours(overtimeMinutes)).multiply(overtimeMultiplier) : BigDecimal.ZERO;
        double keep = Math.max(0, (wd - Math.min(lopDays, wd)) / wd);
        BigDecimal al = allowances.multiply(BigDecimal.valueOf(keep));
        return new Calc(BigDecimal.ZERO, hours(overtimeMinutes), regular.add(otPay).add(al).setScale(2, RoundingMode.HALF_UP));
    }

    /** Monthly pay by hours. */
    public record HoursCalc(BigDecimal requiredHours, BigDecimal countedHours, BigDecimal shortfallHours, BigDecimal shortfallAmount,
                            BigDecimal extraHours, BigDecimal extraAmount, BigDecimal salaryPaid, BigDecimal gross) {}

    /**
     * Monthly salary paid by hours. The salary covers (working days - free off days) x standard hours, so the hourly rate is
     * salary / those hours. Fewer hours than that (worked plus paid leave and paid holidays) cost the missing hours at the rate;
     * more hours earn extra pay at the rate x the overtime multiplier (only for overtime-eligible people). Allowances are paid in full.
     */
    public static HoursCalc calculateMonthlyHours(BigDecimal baseSalary, BigDecimal allowances, int workingDays, int freeOffDays, int standardDailyHours,
                                                  int workedMinutes, int creditMinutes, BigDecimal overtimeMultiplier, boolean otEligible) {
        return calculateMonthlyHours(baseSalary, allowances, workingDays, freeOffDays, standardDailyHours, workedMinutes, creditMinutes, overtimeMultiplier, otEligible, 1);
    }

    /** share is the part of the month the person was employed: a joiner gets that part of the salary for that part of the hours. */
    static HoursCalc calculateMonthlyHours(BigDecimal fullSalary, BigDecimal fullAllowances, int workingDays, int freeOffDays, int standardDailyHours,
                                           int workedMinutes, int creditMinutes, BigDecimal overtimeMultiplier, boolean otEligible, double share) {
        int requiredDays = Math.max(1, workingDays - Math.max(0, freeOffDays));
        int fullMin = requiredDays * standardDailyHours * 60;
        int requiredMin = (int) Math.round(fullMin * share);
        BigDecimal rate = fullSalary.divide(BigDecimal.valueOf(fullMin), 8, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(60));
        BigDecimal baseSalary = part(fullSalary, share), allowances = part(fullAllowances, share);
        int counted = workedMinutes + creditMinutes;
        int diff = counted - requiredMin;
        BigDecimal shortHours = BigDecimal.ZERO, shortAmt = BigDecimal.ZERO, extraHours = BigDecimal.ZERO, extraAmt = BigDecimal.ZERO;
        if (diff < 0) {
            shortHours = hours(-diff);
            shortAmt = rate.multiply(BigDecimal.valueOf(-diff)).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP).min(baseSalary);
        } else if (diff > 0 && otEligible) {
            extraHours = hours(diff);
            extraAmt = rate.multiply(BigDecimal.valueOf(diff)).divide(BigDecimal.valueOf(60), 8, RoundingMode.HALF_UP).multiply(overtimeMultiplier).setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal salaryPaid = baseSalary.subtract(shortAmt);
        BigDecimal gross = salaryPaid.add(extraAmt).add(allowances).setScale(2, RoundingMode.HALF_UP);
        return new HoursCalc(hours(requiredMin), hours(counted), shortHours, shortAmt, extraHours, extraAmt, salaryPaid, gross);
    }

    /** What loss of pay cost in money: the base and allowances that were not paid. */
    public static BigDecimal lopAmount(BigDecimal baseSalary, BigDecimal allowances, double lopDays, int workingDays) {
        int wd = Math.max(1, workingDays);
        BigDecimal frac = BigDecimal.valueOf(Math.min(lopDays, wd)).divide(BigDecimal.valueOf(wd), 6, RoundingMode.HALF_UP);
        return baseSalary.add(allowances).multiply(frac).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal part(BigDecimal amount, double share) {
        return share >= 1 ? amount : amount.multiply(BigDecimal.valueOf(share)).setScale(2, RoundingMode.HALF_UP);
    }

    /** Without a joining date a monthly salary is cut on a guess, so HR is told which date was used. */
    static String startWarning(CalendarService.Start start, String mode, BigDecimal baseSalary, double share) {
        if (baseSalary.signum() == 0 || start.known() || share >= 1 || !"MONTHLY".equals(mode)) return null;
        return "No joining date is set, so salary is counted only from " + start.date() + ", their first day in the app. If they joined earlier, set the joining date under Employees, Profile, and enter the earlier days they worked under Attendance, Fix a time: days with nothing recorded count as absent.";
    }

    /** Works out every active employee's pay for the month without saving anything. */
    public List<Line> preview(String period, String mode) {
        return preview(period, mode, null);
    }

    /** As {@link #preview(String, String)}, optionally for one employee only. */
    public List<Line> preview(String period, String mode, Long onlyEmployee) {
        // One preview reads the same policy, holidays and off-day rules for every employee: read them once (see RequestCache).
        return RequestCache.scope(() -> previewUncached(period, mode, onlyEmployee));
    }

    private List<Line> previewUncached(String period, String mode, Long onlyEmployee) {
        if (mode == null) mode = settings.get().defaultMode();
        if (!"HOURLY".equals(mode) && !"MONTHLY".equals(mode)) throw ApiException.bad("mode must be HOURLY or MONTHLY");
        YearMonth ym;
        try { ym = YearMonth.parse(period); } catch (Exception e) { throw ApiException.bad("period must look like 2026-10"); }
        LocalDate from = ym.atDay(1), to = ym.atEndOfMonth();
        if (from.isAfter(LocalDate.now(clock))) throw ApiException.bad("That month has not started yet, so there is nothing to pay");
        SettingsService.Settings st = settings.get();
        PolicyService.Policy pol = policies.get();
        List<M.DeductionRule> rules = deductions.rules();
        List<Line> out = new ArrayList<>();

        List<M.Emp> emps = db.sql("SELECT id, employee_code, name, email, phone, password_hash, role, active, hourly_rate, base_salary, attendance_method, device_binding_mode FROM employees WHERE active = TRUE ORDER BY name")
                .query(M.Emp.class).list();
        record Att(int workedMinutes, int overtimeMinutes) {}
        for (M.Emp e : emps) {
            if (onlyEmployee != null && e.id() != onlyEmployee) continue;
            PolicyService.EmpPay ep = policies.empPay(e.id());
            CalendarService.Start start = calendar.start(e.id());
            if (start.known() && start.date().isAfter(to)) continue;   // joined after this month
            LocalDate employedFrom = start.date().isAfter(from) ? start.date() : from;
            // Each employee's own weekly off decides their working days and which holidays fall on a working day.
            int scheduled = calendar.scheduledDaysIn(e.id(), ym);
            int wd = workingDays(pol.workingDaysBasis(), ym, scheduled);
            // Someone who joined during the month is paid their part of it: a day's pay is always salary / the full month's working days.
            int employedDays = employedFrom.isAfter(to) ? 0 : calendar.scheduledDaysIn(e.id(), ym, employedFrom.getDayOfMonth());
            double share = scheduled == 0 ? 1 : (double) employedDays / scheduled;
            int holidayDays = calendar.paidHolidayWorkdays(e.id(), employedFrom, to);
            String empMode = ep.payMode() != null ? ep.payMode() : mode;
            int worked = 0, ot = 0;
            for (Att a : db.sql("SELECT worked_minutes, overtime_minutes FROM attendance WHERE employee_id = ? AND work_date BETWEEN ? AND ?")
                    .param(e.id()).param(from).param(to).query(Att.class).list()) {
                worked += a.workedMinutes();
                ot += ep.otEligible() ? effectiveOvertime(a.overtimeMinutes(), pol.otAfterMinutes(), pol.otDailyCapMinutes()) : 0;
            }
            LeaveService.Days leaveDays = leave.leaveDays(e.id(), employedFrom, to);
            double paidDays = leaveDays.paid() + holidayDays;
            int creditMinutes = (int) Math.round(paidDays * st.standardDailyHours() * 60);

            DayRulesService.Month dm = days.month(e.id(), ym);
            boolean byHours = "HOURS".equals(pol.shortfallMethod()) && "MONTHLY".equals(empMode);
            boolean lopApplied = !byHours && pol.lopEnabled() && "MONTHLY".equals(empMode);
            BigDecimal allowances = "MONTHLY".equals(empMode) ? part(ep.allowances(), share) : ep.allowances();
            Calc c;
            BigDecimal lopAmt = BigDecimal.ZERO;
            HoursCalc hc = null;
            if (byHours) {
                hc = calculateMonthlyHours(e.baseSalary(), ep.allowances(), wd, pol.freeOffDays(), st.standardDailyHours(), worked, creditMinutes, st.overtimeMultiplier(), ep.otEligible(), share);
                c = new Calc(hours(worked), hc.extraHours(), hc.gross());
            } else if (lopApplied) {
                c = calculateMonthlyLop(e.baseSalary(), ep.allowances(), dm.lopDays() + wd * (1 - share), wd, ot, st.standardDailyHours(), st.overtimeMultiplier(), ep.otEligible());
                c = new Calc(hours(Math.max(0, worked - ot)), c.overtimeHours(), c.gross());
                lopAmt = lopAmount(e.baseSalary(), ep.allowances(), dm.lopDays(), wd);
            } else {
                c = calculate(empMode, worked - ot + creditMinutes, ot, e.hourlyRate(), e.baseSalary(), wd, st.standardDailyHours(), st.overtimeMultiplier());
                c = new Calc(c.regularHours(), c.overtimeHours(), c.gross().add(allowances).setScale(2, RoundingMode.HALF_UP));
            }
            DayRulesService.Score sc = days.score(e.id(), ym);
            BigDecimal bonus = pol.bonusMinScore() > 0 && sc.score() != null && sc.score() >= pol.bonusMinScore() ? pol.bonusAmount() : BigDecimal.ZERO;
            BigDecimal gross = c.gross().add(bonus).setScale(2, RoundingMode.HALF_UP);
            DeductionService.Applied ded = DeductionService.apply(rules, gross);
            String warning = payWarning(e.hourlyRate(), e.baseSalary(), empMode, c.regularHours().add(c.overtimeHours()), creditMinutes > 0, gross);
            out.add(new Line(e.id(), e.name(), empMode, c.regularHours(), c.overtimeHours(), gross, ded.total(), ded.detail().isEmpty() ? null : ded.detail(),
                    gross.subtract(ded.total()), leaveDays.paid(), leaveDays.unpaid(), holidayDays, hours(creditMinutes),
                    BigDecimal.valueOf(lopApplied ? dm.lopDays() : 0).setScale(1, RoundingMode.HALF_UP), lopAmt, allowances, bonus, sc.score(), lopApplied,
                    byHours ? "HOURS" : null, hc == null ? BigDecimal.ZERO : hc.requiredHours(), hc == null ? BigDecimal.ZERO : hc.shortfallHours(),
                    hc == null ? BigDecimal.ZERO : hc.shortfallAmount(), hc == null ? BigDecimal.ZERO : hc.extraHours(), hc == null ? BigDecimal.ZERO : hc.extraAmount(),
                    warning != null ? warning : startWarning(start, empMode, e.baseSalary(), share)));
        }
        return out;
    }

    @Transactional
    public long generate(String period, String mode, long hrId) {
        if (mode == null) mode = settings.get().defaultMode();
        // Check first: a repeated request fails at once instead of after a long preview. (The unique index still decides races.)
        Integer exists = db.sql("SELECT COUNT(*) FROM payroll_runs WHERE period = ?").param(period).query(Integer.class).single();
        if (exists > 0) throw ApiException.conflict("Payroll for " + period + " was already generated");
        List<Line> lines = preview(period, mode);
        var kh = new GeneratedKeyHolder();
        try {
            db.sql("INSERT INTO payroll_runs (period, mode, created_by) VALUES (?,?,?)").param(period).param(mode).param(hrId).update(kh, "id");
        } catch (org.springframework.dao.DuplicateKeyException e) { // a simultaneous request got there first (uq_payroll_period)
            throw ApiException.conflict("Payroll for " + period + " was already generated");
        }
        long runId = kh.getKey().longValue();
        for (Line l : lines) {
            db.sql("""
                    INSERT INTO payslips (run_id, employee_id, period, regular_hours, overtime_hours, gross, adjustments, net,
                      paid_leave_days, unpaid_leave_days, holiday_days, credit_hours, deductions, deduction_detail,
                      lop_days, lop_amount, allowances, bonus, pay_mode, score,
                      shortfall_method, required_hours, shortfall_hours, shortfall_amount, extra_hours, extra_amount)
                    VALUES (?,?,?,?,?,?,0,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")
                    .param(runId).param(l.employeeId()).param(period).param(l.regularHours()).param(l.overtimeHours()).param(l.gross()).param(l.net())
                    .param(BigDecimal.valueOf(l.paidLeaveDays())).param(BigDecimal.valueOf(l.unpaidLeaveDays())).param(BigDecimal.valueOf(l.holidayDays()))
                    .param(l.creditHours()).param(l.deductions()).param(l.deductionDetail())
                    .param(l.lopDays()).param(l.lopAmount()).param(l.allowances()).param(l.bonus()).param(l.mode()).param(l.score())
                    .param(l.shortfallMethod()).param(l.requiredHours()).param(l.shortfallHours()).param(l.shortfallAmount()).param(l.extraHours()).param(l.extraAmount()).update();
        }
        return runId;
    }

    /** Removes a whole run and its payslips so the month can be generated again. */
    @Transactional
    public void deleteRun(long runId) {
        if (db.sql("SELECT COUNT(*) FROM payroll_runs WHERE id = ?").param(runId).query(Integer.class).single() == 0)
            throw ApiException.notFound("Payroll run");
        db.sql("DELETE FROM payslips WHERE run_id = ?").param(runId).update();
        db.sql("DELETE FROM payroll_runs WHERE id = ?").param(runId).update();
    }

    public List<M.Run> runs() {
        return db.sql("SELECT id, period, mode, created_at FROM payroll_runs ORDER BY id DESC").query(M.Run.class).list();
    }

    private static final String SLIP_COLS = "p.id, p.run_id, p.employee_id, p.period, p.regular_hours, p.overtime_hours, p.gross, p.adjustments, p.net, "
            + "p.paid_leave_days, p.unpaid_leave_days, p.holiday_days, p.credit_hours, p.deductions, p.deduction_detail, "
            + "p.lop_days, p.lop_amount, p.allowances, p.bonus, p.pay_mode, p.score, "
            + "p.shortfall_method, p.required_hours, p.shortfall_hours, p.shortfall_amount, p.extra_hours, p.extra_amount";

    public List<M.PayslipView> payslips(long runId) {
        return db.sql("SELECT " + SLIP_COLS.replace("p.employee_id,", "p.employee_id, e.name AS employee_name,")
                        + " FROM payslips p JOIN employees e ON e.id = p.employee_id WHERE p.run_id = ? ORDER BY e.name")
                .param(runId).query(M.PayslipView.class).list();
    }

    public List<M.Payslip> mine(long employeeId) {
        return db.sql("SELECT " + SLIP_COLS + " FROM payslips p WHERE p.employee_id = ? ORDER BY p.period DESC")
                .param(employeeId).query(M.Payslip.class).list();
    }

    /** An adjustment is added to (or, if negative, taken from) net after deductions. */
    @Transactional
    public void adjust(long payslipId, BigDecimal amount) {
        if (amount.abs().compareTo(new BigDecimal("9999999999.99")) > 0) throw ApiException.bad("The adjustment is too large");
        amount = amount.setScale(2, java.math.RoundingMode.HALF_UP);
        int n = db.sql("UPDATE payslips SET adjustments = ?, net = gross - deductions + ? WHERE id = ?").param(amount).param(amount).param(payslipId).update();
        if (n == 0) throw ApiException.notFound("Payslip");
    }

    /** HR's hand edit of one payslip: gross = base + allowances + bonus, net = gross - deductions + adjustments. Hours and leave days are left as they were. */
    public record Edit(BigDecimal basePay, BigDecimal allowances, BigDecimal bonus, BigDecimal deductions, BigDecimal adjustments) {}

    @Transactional
    public void edit(long payslipId, Edit e) {
        BigDecimal base = money(e.basePay(), "Pay", false), allow = money(e.allowances(), "Allowances", false), bonus = money(e.bonus(), "Bonus", false);
        BigDecimal ded = money(e.deductions(), "Deductions", false), adj = money(e.adjustments(), "Adjustment", true);
        BigDecimal gross = base.add(allow).add(bonus);
        BigDecimal net = gross.subtract(ded).add(adj);
        if (net.signum() < 0) throw ApiException.bad("Net pay cannot be below 0");
        if (net.compareTo(new BigDecimal("9999999999.99")) > 0) throw ApiException.bad("The amounts are too large");
        int n = db.sql("UPDATE payslips SET gross = ?, allowances = ?, bonus = ?, deductions = ?, adjustments = ?, net = ? WHERE id = ?")
                .param(gross).param(allow).param(bonus).param(ded).param(adj).param(net).param(payslipId).update();
        if (n == 0) throw ApiException.notFound("Payslip");
    }

    private static BigDecimal money(BigDecimal v, String what, boolean mayBeNegative) {
        if (v == null) throw ApiException.bad(what + " is required");
        if (!mayBeNegative && v.signum() < 0) throw ApiException.bad(what + " cannot be negative");
        if (v.abs().compareTo(new BigDecimal("9999999999.99")) > 0) throw ApiException.bad(what + " is too large");
        return v.setScale(2, java.math.RoundingMode.HALF_UP);
    }
}
