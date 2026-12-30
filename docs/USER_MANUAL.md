# Arudra Attender: User Manual

*Screenshots use sample data (fictional employees).*

Attendance, leave and payroll in one app. This manual is for three groups of people:

| You are… | Read |
|---|---|
| An **employee** | Parts 1, 2 and 3 |
| **HR or an admin** | Parts 1 and 4, plus 5 for the office kiosk |
| Setting up the **server** | Part 6 and `docs/operations.md` |

---

## Part 1. The basics

### What the app does
- Employees **clock in and out** with their face, a typed ID, a personal phone, or the office kiosk.
- Every clock-in to clock-out pair is a **session**. Sessions add up to a **day**, and **payroll is calculated from approved days only**.
- Checks (location, office WiFi, face match, registered phone) are **soft**: if one fails, the punch is not refused. It is **flagged for HR**, who approve or reject it.
- Employees can send **leave requests**, **time corrections** and **weekly-off requests**, and view their **payslips**.
- HR runs everything from the **HR console**, including payroll.

### Ways to open the app
| Screen | Address (added to your company's app web address on Render) | Used for |
|---|---|---|
| Sign-in | `/login` | Timesheet, leave, payslips, HR console |
| Face punch | `/punch` (also the Android app's start screen) | Clock in/out with your face, no sign-in |
| Office kiosk | `/kiosk` | Shared tablet at the office entrance |
| App pairing | `/app/pair` | Optional one-time phone pairing with an HR code |

### Roles
- **Employee**: portal (home, attendance, leave, profile).
- **HR**: everything an employee has, plus the HR console.
- **Admin**: same as HR, plus can manage HR accounts.

### Language
The app is available in **English, Tamil (தமிழ்) and Hindi (हिन्दी)**. Employees pick their language in the app (Profile → Settings). HR picks the admin-screen language and the **company default** under Settings → Language.

### Signing in

![Sign-in screen. Employees use ID or phone; the face-punch button is below.](images/01_login.png)

- **Employees:** enter your **employee ID** *or* your **phone number**, plus your password. (If you type an ID, the phone is ignored. Phones are compared by their last 10 digits.)
- **HR / admin:** you can also sign in with **email + password**.
- **Lock-out:** 5 wrong attempts lock that ID for 15 minutes. The error never says whether the ID or the password was wrong.
- **First sign-in:** if your password is a default or was set by HR, you are asked to **change it** before anything else works.
- Time zone: all punch times are **Indian Standard Time (IST)**.

---

## Part 2. Employees: clocking in and out

### 2.1 Face punch (no sign-in needed)

![Face punch screen: look at the camera, then turn your head slightly.](images/02_face_punch.png)

1. Open the app's `/punch` address (or the Android app). The camera appears on the Face punch screen.
2. **Look at the camera**, then **turn your head slightly** (this proves a real person is in front of it).
3. The app recognises you and toggles **in** or **out**.
4. In a dark room the screen turns white to light your face.

**First, enrol your face once.** Portal → Profile → **My face** (after signing in), or ask HR to enrol it. Enrolment takes 8 varied shots. Only HR can change an enrolled face, so nobody can swap in someone else's.

**Tips for fast recognition:** face the light, remove masks or sunglasses, hold the phone steady at eye level.

### 2.2 If your face is not recognised
After **three failed scans** in a row, the screen offers **“We could not recognise you”**:
1. Type your **employee ID** and **phone number**.
2. Choose **Clocking in** or **Clocking out**.
3. Tap **Take photo** (retake if needed).
4. Tap **Send for approval**.

Nothing is clocked yet. HR sees your photo, the time and the location/WiFi result under **Approvals → Photo requests**. If they approve, you are clocked in or out **at the time you requested**.

Limits: a wrong ID/phone locks that ID for 15 minutes; at most **3 requests** can wait per person; photos are deleted 30 days after HR decides.

### 2.3 Clocking in on the portal (any browser)
Sign in, then use the **Check in / Check out** button on Home. Location and phone checks run. A failed check **flags** your punch for HR but does not block it. Allow **location** and **camera** access when asked. You can see the permission status in Profile → Settings.

### 2.4 Personal phone and Android app
- The Android app opens on the face-punch screen. Sign in only for timesheets, leave and payslips.
- **Register your phone** (Profile → **My phone**). The first phone is approved automatically if you are on the office network; later phones wait for HR.
- **Optional pairing:** HR creates a one-time code (Employees → App code). Enter it at `/app/pair`. After pairing, every punch carries a hardware-signed proof from your phone. Re-pairing revokes your old phone.

### 2.4a Using the office kiosk
See Part 5.

### 2.5 What the results mean
| Result | Meaning |
|---|---|
| Checked in / Checked out | Done |
| Too soon | You punched again within the minimum gap (set by HR). Wait and retry |
| Not recognised | Face did not match. Try again or use ID |
| Ambiguous | Face matched more than one person. Use your ID |
| Past open | You still have an unclosed session from an earlier day. Ask HR to fix it |
| Flagged / pending | A check failed; HR will review. You are not blocked |

---

## Part 3. Employees: the portal

Bottom navigation: **Home · Attendance · Leave · Profile**.

### 3.1 Home

![Employee home: today's status, check in/out, honour score.](images/03_portal_home.png)

Today's status and quick buttons: check in/out, **Time correction**, leave and more. The bell icon shows pending leave requests.

### 3.2 Attendance (timesheet)

![Attendance summary and daily log.](images/04_timesheet.png)

Month view of every day: first in, last out, hours, overtime and status (approved, pending, flagged, leave, holiday, weekly off). Tap a day to see its sessions.

### 3.3 Leave

![New leave request: type, dates, half day and reason.](images/05_leave.png)

1. Open **Leave** → new request.
2. Choose the **leave type** (casual, sick, earned, unpaid by default), the **From** and **To** dates, and optionally a **half day**.
3. Add a short reason (optional) and send.

Rules:
- Only **working days** count. Weekly offs and holidays inside the range are skipped.
- A request **cannot overlap** another, and **cannot exceed the type's remaining days** for the year it starts in.
- Requests **wait for HR**. You can see the status (pending / approved / rejected) on the same screen.
- Approved **paid** leave pays a standard day per leave day. **Unpaid** leave pays nothing and is shown on your payslip.
- Leave is not checked against attendance: if you clock in on a leave day you are paid for both.

### 3.4 Time corrections

![Time correction request.](images/07_corrections.png)

Forgot to punch or punched wrongly? Profile → **Time corrections** (or Home → Time correction):
1. Pick the **date** (not in the future).
2. Enter the correct **Clock in** and **Clock out**.
3. Write **what happened** (required) and send.

HR compares times and approves or rejects. A missed day approved by HR becomes a MANUAL session and is paid.

### 3.5 Payslips

![Payslips (shown once HR has generated payroll).](images/08_payslips.png)

Profile → **Payslips**. Each month shows hours, overtime, gross pay, deductions, adjustments and **net pay**. Hover or open a line for deduction details.

### 3.6 Weekly off
Ask HR for a different weekly-off day: choose the day(s), the **starting date** and a reason. The new day applies only if HR approves.

### 3.7 Profile

![Profile menu.](images/06_profile.png)
![My face: enrol your face.](images/09_my_face.png)
![My phone: register a phone.](images/10_my_phone.png)
![Settings: language, text size, permissions, change password.](images/11_settings.png)

- **My face**: enrol or view face status.
- **My phone**: register a phone.
- **Settings**: language, camera/location permission status, **change password** (current, new, confirm; at least 8 characters).
- **Sign out**.

---

## Part 4. HR and admin: the HR console

Sign in as HR or admin; you land on the **HR console**. A sidebar lists the sections. The badge on **Approvals** counts items waiting.

### 4.1 Dashboard

![HR dashboard.](images/20_hr_dashboard.png)

Cards for **Total employees, Present today, On leave, Pending approvals**, a 6-day **attendance trend**, today's present/absent split, and **Quick actions** (Add employee, Mark attendance, Approve requests, Add leave, Holiday, Generate report).

### 4.2 Employees

![Employee list.](images/21_employees.png)
![Employee panel, Profile tab.](images/22_employee_drawer.png)
![Pay tab.](images/23_employee_pay.png)
![Access tab.](images/24_employee_access.png)

Search, add and edit employees.

**Add Employee:** name, employee ID, phone, email, role, punch method, pay details. Employee IDs and phone numbers must be unique.

Click an employee to open their panel, with three tabs:
- **Profile**: name, ID, phone, email, **Role** (you cannot change your own), **Punch method**, **Phone binding** (locks punches to one approved phone; blank = company default).
- **Pay**: **Hourly rate** or **Monthly base salary**, pay mode, extras and personal **weekly off**.
- **Access**: **Reset password** (leave blank to keep), **App code** for phone pairing, **Revoke app access**, **Enrol face**, **Deactivate / Reactivate**.

Deactivating stops sign-in and punching but keeps all history. Click **Save changes** to apply edits; leaving with unsaved changes asks you to confirm.

### 4.3 Attendance

![Register.](images/25_register.png)
![Correction requests.](images/26_corrections.png)

- **Register**: the day-by-day register for everyone. Use it to **mark attendance** for a missed day (creates a MANUAL session) or **Fix a time** (rewrite check-in/out and approve).
- **Corrections**: employee correction requests. Compare old and new times, then **Approve** or **Reject**.

### 4.4 Leave & Holidays

![Leave requests and leave types.](images/27_leave.png)
![Holidays.](images/28_holidays.png)

- **Leave**: employee requests. Approve or reject. HR can also **record leave for someone**, which is approved immediately. Manage **leave types** (paid/unpaid, yearly limit; 0 = no limit).
- **Holidays**: add company holidays.
  - **Paid holiday** on a normal working day credits everyone one standard day of pay, whether or not they came in; anyone who works it is also paid for those hours.
  - **Unpaid holiday** is a day off with no pay.

### 4.5 Approvals

![To approve: flagged punches.](images/29_to_approve.png)
![Photo requests.](images/30_photo.png)
![Weekly off requests.](images/31_weekly_off.png)

- **To approve**: punches flagged for a check (wrong location, network, face or phone). **Approve** the good ones. Sessions with **No check-out** cannot be approved until you set a check-out time.
- **Photo requests**: employees whose face failed. Review the photo, time and location/WiFi result, then **Approve** (clocks them in/out at the requested time) or **Reject**.
- **Weekly off**: requests for a different weekly off. Approve to apply.

> **Only approved, closed sessions are paid.** Clear **To approve** before running payroll.

### 4.6 Locations

![Office locations.](images/32_locations.png)
![Office WiFi.](images/33_wifi.png)

- **Locations**: add office places with a **radius**. A mobile or kiosk punch must be within the radius of an active location (distance minus GPS accuracy, capped at 250 m, within radius + 20 m). **No locations = location is not checked.**
- **WiFi**: the check compares the request's public IP with the office networks you list. **Open the console on the office WiFi and press “Use my current network.”** In the Android app the same button also fills in the WiFi's own address (BSSID). Press **Edit** on a saved network to change it. No active networks = WiFi is not checked. Behind a reverse proxy, the server needs `APP_TRUST_PROXY=true`.

### 4.7 Devices / Kiosks

![Registered phones.](images/34_phones.png)
![Kiosks.](images/35_kiosks.png)

- **Phones**: every registered phone. **Approve** a pending phone, or **Revoke** one. One approved phone per employee.
- **Kiosks**: add a kiosk, get a **pairing code**, issue a **New code**, or **Deactivate**. See Part 5.

### 4.8 Payroll

![Payroll tab.](images/36_payroll.png)
![Payroll preview (nothing saved until Generate).](images/37_payroll_preview.png)
![Loss of pay review.](images/38_lop.png)
![Honour scores.](images/39_scores.png)
![Pay settings: Pay and overtime.](images/40_pay_settings.png)
![Work time.](images/41_ps_worktime.png)
![Loss of pay rules.](images/42_ps_lop.png)
![Honour score weights.](images/43_ps_score.png)
![Deductions.](images/44_ps_deductions.png)

Four tabs:

**Payroll**
1. Resolve **To approve** and **Leave** first.
2. Pick the month and tap **Preview**. Nothing is saved yet.
3. Check the numbers, then **Generate**. **One run per month.**
4. After generating, the ✎ **Edit pay** icon on each payslip lets you change pay, allowances, bonus, deductions and the **adjustment** (adds or subtracts from net after deductions).
5. **Past runs** → **View payslips** to review earlier months.

How pay is calculated:
- **Hourly** = hours × rate.
- **Monthly** = base ÷ (standard hours × scheduled days) × hours, capped at base. Scheduled days are the month's days minus weekly offs; holidays stay in the count because they are paid back as credit.
- **Overtime** = the day total beyond standard hours (default 8), paid at the multiplier in Pay settings.
- **Paid leave and paid holidays** credit one standard day each.

**Loss of pay review**: day by day, what each employee's attendance means for pay. **Change a day** (✎) with a reason if justified; it is recorded and labelled “changed by HR.”

**Honour scores**: each employee's monthly score out of 100 (tap a person for the breakdown). Approved leave, holidays and weekly offs are not counted against anyone.

**Pay settings** (sections on the left; a dot marks unsaved changes, press **Save** or **Discard**):
- **Pay & overtime**: default pay mode (hourly/monthly), how a monthly shortfall is charged (missing hours vs whole days), days basis, overtime multiplier, overtime start and daily cap.
- **Work time**: standard daily hours and the company **weekly off** days.
- **Loss of pay**: turn rules on/off; grace minutes, half-day minimum, shift start, late grace and how many lates equal a half day.
- **Honour score**: weights for Attendance, On time, Full hours and Discipline; the bonus minimum score and bonus amount per month. Levels: Gold 90+, Silver 75+, Bronze 60+.
- **Deductions**: rules taken from gross pay on every payslip, as a percent (optionally on wages up to a cap) or a fixed amount, optionally only when gross is above/below a limit. Three **examples ship switched off** (provident fund, a 0.75% scheme, a flat tax). **Rates differ by country, state and year; check them before switching one on.** A deduction never takes more than was earned.

> Changes apply to **new punches and new payroll runs**. Days already totalled keep their numbers.

### 4.9 Settings

![General settings: Company.](images/45_general.png)
![Punch rules.](images/46_punch_rules.png)
![Language.](images/47_language.png)
![App info.](images/48_app_info.png)

- **General settings**
  - **Company**: business name, legal name, address, contact, GSTIN and PAN (for records and payslips).
  - **Punch rules**: **When a check fails** (flag for HR vs refuse), location grace distance, GPS accuracy margin, **minimum gap between kiosk punches**, and whether the phone also needs a face.
- **Language**: your screen language (this device only) and the **default language for employees**.
- **App info**: details to share with support.

---

## Part 5. The office kiosk

A shared tablet or PC at the entrance, at `/kiosk`.

### 5.1 Setting up (HR)

![Kiosk pairing screen.](images/12_kiosk_pair.png)

1. HR console → Devices / Kiosks → **Kiosks** → add a kiosk and copy the **pairing code**.
2. Open `/kiosk` on the device (the Render address is already HTTPS, which the camera needs).
3. Enter the code and tap **Pair**. Allow **camera** access.
4. If the tablet is lost, tap **Deactivate** to stop it working.

### 5.2 Using it (employees)
1. Tap **Check in** or **Check out**.
2. **Face scan:** look at the camera, then turn your head slightly. The kiosk greets you and records the punch.
3. If the face does not work, tap **Use my ID instead**, type your employee ID, and take a photo. Tap **Send for approval**. HR sees it under Photo requests.
4. **Cancel** returns to the start screen.

Results: `CHECKED_IN`, `CHECKED_OUT`, `TOO_SOON`, `NOT_RECOGNISED`, `AMBIGUOUS`, `PAST_OPEN`. See section 2.5.

---

## Part 6. Administrators and setup

### Where the app runs
The app is hosted on **Render**. Everyone opens it at the company's Render web address (for example `https://your-app.onrender.com`; use the address your administrator gives you). Add `/login`, `/punch` or `/kiosk` to that address for the screens in Part 1. Nothing needs to be installed on a computer; on Android, install the APK built for that address.

**Note:** on some Render plans the app goes to sleep when idle, so the first page after a quiet period can take up to a minute to load. Wait, then reload.

For developers only, a local copy runs with `mvn spring-boot:run` (backend) and `npm run dev` (frontend).
- First sign-in: `admin@example.com` / `ChangeMe123!`. **You are forced to change it.** Or set `APP_ADMIN_EMAIL` / `APP_ADMIN_PASSWORD` before the first start.
- **Production checklist:** set `APP_JWT_SECRET` (32+ random characters), use **MySQL**, serve over **HTTPS**, set `APP_CORS`, and point your host health check at `GET /api/public/health`.
- Backup, restore, upgrading and capacity: see **docs/operations.md**.
- Face data and privacy: see **docs/face-data-policy.md**.

### Android app
Build with `./gradlew assembleDebug -PappUrl=https://your-domain` inside `android-app`. Install the APK on the phone. Camera and location access must be allowed.

---

## Part 7. Quick answers

| Problem | What to do |
|---|---|
| “I forgot my password” | Ask HR to **reset it** (Employees → Access). |
| Locked out after wrong passwords | Wait 15 minutes. |
| Face not recognised | Improve light, remove mask/glasses; after 3 misses send a **photo request**. |
| I forgot to punch out | Send a **time correction**. An open past session is unpaid until fixed. |
| My punch shows “pending” | A check failed (location/WiFi/face/phone). HR will review it. |
| Camera or location not working | Allow permission in the browser/phone. The page must be HTTPS (the Render address is). |
| My pay looks wrong | Check Payslips; ask HR to look at the **Loss of pay review** and adjust. |
| HR: payroll will not generate | A run for that month already exists, or review the preview for errors. |
| HR: cannot approve a session | It has **no check-out**. Set the check-out time first. |
| HR: new phone not working | Approve it under Devices → Phones. |

---

## Glossary
- **Session**: one clock-in to clock-out pair.
- **Day**: all sessions on a date added up. Payroll reads only this.
- **Flagged / Pending**: failed an automatic check; waiting for HR.
- **Soft verification**: failed checks flag but never block (unless phone binding is set to *hard*).
- **LOP (loss of pay)**: unpaid time when the daily work time was not met.
- **Honour score**: monthly 0–100 rating from attendance, punctuality, hours and discipline.
- **Kiosk**: the shared office device for face or ID punches.
