package com.arudra.attendance.web;

import com.arudra.attendance.service.AppPairingService;
import com.arudra.attendance.service.DeviceService;
import com.arudra.attendance.service.FaceRequestService;
import com.arudra.attendance.service.KioskService;
import com.arudra.attendance.service.VerificationService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Unauthenticated entry points: app pairing and the kiosk device API (kiosk calls carry X-Kiosk-Token). */
@RestController
@RequestMapping("/api/public")
public class PublicController {
    public record PairApp(String code, String publicKey, String label, String bssid) {}
    public record PairKiosk(String code) {}
    public record Face(double[] descriptor, String action) {}
    public record Manual(String identifier, double[] descriptor, String action) {}
    public record FaceRequestBody(String employeeCode, String phone, String action, String photo, Double lat, Double lng, Double accuracy, String bssid) {}
    public record FacePunch(double[] descriptor, Double lat, Double lng, Double accuracy, String bssid, Boolean confirm, String note, String photo, String action) {}

    private final com.arudra.attendance.service.EmployeeService employees;
    private final AppPairingService pairing;
    private final KioskService kiosks;
    private final ClientIp clientIp;
    private final FacePunchThrottle faceThrottle;
    private final FaceRequestService faceRequests;
    private final LoginThrottle loginThrottle;
    private final com.arudra.attendance.service.GeneralSettingsService general;

    public PublicController(AppPairingService pairing, KioskService kiosks, ClientIp clientIp, FacePunchThrottle faceThrottle,
                            FaceRequestService faceRequests, LoginThrottle loginThrottle, com.arudra.attendance.service.GeneralSettingsService general,
                            com.arudra.attendance.service.EmployeeService employees) {
        this.employees = employees;
        this.general = general;
        this.faceRequests = faceRequests;
        this.loginThrottle = loginThrottle;
        this.faceThrottle = faceThrottle;
        this.pairing = pairing;
        this.kiosks = kiosks;
        this.clientIp = clientIp;
    }

    /** What the sign-in screen and the employee app need before anyone signs in. */
    @GetMapping("/config")
    public Map<String, String> config() {
        var g = general.get();
        return Map.of("companyName", g.companyName(), "defaultLanguage", g.defaultLanguage());
    }

    @PostMapping("/app/pair")
    public Map<String, Object> pairApp(@RequestBody PairApp b, jakarta.servlet.http.HttpServletRequest req) {
        return pairing.pair(b.code(), b.publicKey(), b.label(), new DeviceService.Proof(clientIp.of(req), b.bssid()));
    }

    @PostMapping("/kiosk/pair")
    public Map<String, String> pairKiosk(@RequestBody PairKiosk b) {
        return Map.of("token", kiosks.pair(b.code()));
    }

    @PostMapping("/kiosk/punch")
    public KioskService.PunchResult face(@RequestHeader(value = "X-Kiosk-Token", required = false) String token, @RequestBody Face b) {
        return kiosks.punchFace(token, b.descriptor(), b.action());
    }

    @PostMapping("/face-punch")
    public KioskService.PunchResult facePunch(@RequestBody FacePunch b, jakarta.servlet.http.HttpServletRequest req) {
        if (b.action() != null && !b.action().equals("IN") && !b.action().equals("OUT")) throw com.arudra.attendance.config.ApiException.bad("action must be IN or OUT");
        String ip = clientIp.of(req);
        faceThrottle.check(ip);
        var in = new VerificationService.PunchInput(b.lat(), b.lng(), b.accuracy(), null, null, null, null, b.bssid(), ip);
        var r = kiosks.punchFaceOpen(b.descriptor(), in, new com.arudra.attendance.service.TimeService.Decision(Boolean.TRUE.equals(b.confirm()), b.note(), b.photo()), b.action());
        if ("NOT_RECOGNISED".equals(r.outcome())) faceThrottle.fail(ip);
        return r;
    }

    /** The face would not match: employee ID + phone + a photo ask HR to approve the punch. Nothing is clocked until HR does. */
    @PostMapping("/face-request")
    public Map<String, Object> faceRequest(@RequestBody FaceRequestBody b, jakarta.servlet.http.HttpServletRequest req) {
        String ip = clientIp.of(req);
        String key = "fr:" + employees.attemptKey(b.employeeCode());
        loginThrottle.check(key, ip);
        var ctx = new VerificationService.PunchInput(b.lat(), b.lng(), b.accuracy(), null, null, null, null, b.bssid(), ip);
        try {
            long id = faceRequests.submit(b.employeeCode(), b.phone(), b.action(), b.photo(), ctx);
            loginThrottle.ok(key, ip);
            return Map.of("status", "PENDING", "id", id);
        } catch (com.arudra.attendance.config.ApiException e) {
            if ("BAD_DETAILS".equals(e.code())) loginThrottle.fail(key, ip);
            throw e;
        }
    }

    /** Paired kiosk: employee ID + photo ask HR to approve the punch (no phone needed; the kiosk token vouches for the device). */
    @PostMapping("/kiosk/photo-request")
    public Map<String, Object> kioskPhotoRequest(@RequestHeader(value = "X-Kiosk-Token", required = false) String token, @RequestBody FaceRequestBody b,
                                                 jakarta.servlet.http.HttpServletRequest req) {
        kiosks.authenticate(token);
        String ip = clientIp.of(req);
        String key = "kr:" + employees.attemptKey(b.employeeCode());
        loginThrottle.check(key, ip);
        var ctx = new VerificationService.PunchInput(null, null, null, null, null, null, null, null, ip);
        try {
            long id = faceRequests.submit(b.employeeCode(), null, b.action(), b.photo(), ctx, false);
            loginThrottle.ok(key, ip);
            return Map.of("status", "PENDING", "id", id);
        } catch (com.arudra.attendance.config.ApiException e) {
            if ("BAD_DETAILS".equals(e.code())) loginThrottle.fail(key, ip);
            throw e;
        }
    }

    @PostMapping("/kiosk/punch-manual")
    public KioskService.PunchResult manual(@RequestHeader(value = "X-Kiosk-Token", required = false) String token, @RequestBody Manual b) {
        return kiosks.punchManual(token, b.identifier(), b.descriptor(), b.action());
    }
}
