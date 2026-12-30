"""Builds docs/Arudra_Attender_User_Guide.docx. Run: python docs/build_manual.py  (needs python-docx and Pillow)."""
import os, io
from docx import Document
from docx.shared import Pt, Inches, RGBColor, Cm
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_BREAK
from docx.enum.table import WD_TABLE_ALIGNMENT
from docx.oxml.ns import qn
from docx.oxml import OxmlElement
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
IMG = os.path.join(HERE, 'images')
OUT = os.path.join(HERE, 'Arudra_Attender_User_Guide.docx')
GREEN, DARK, ORANGE = '287A3E', '1B4D2A', 'E87516'
rgb = lambda h: RGBColor.from_string(h)

d = Document()
sec = d.sections[0]
sec.page_width, sec.page_height = Cm(21), Cm(29.7)
sec.left_margin = sec.right_margin = Cm(2); sec.top_margin = Cm(2); sec.bottom_margin = Cm(2)

# ---------- styles ----------
st = d.styles['Normal']; st.font.name = 'Calibri'; st.font.size = Pt(11.5)
st.element.rPr.rFonts.set(qn('w:eastAsia'), 'Calibri')
st.paragraph_format.space_after = Pt(6); st.paragraph_format.line_spacing = 1.15
for name, size, color, before, after in (('Heading 1', 26, GREEN, 0, 8), ('Heading 2', 17, DARK, 16, 4), ('Heading 3', 13, ORANGE, 10, 2)):
    h = d.styles[name]; h.font.name = 'Calibri'; h.font.size = Pt(size); h.font.bold = True; h.font.color.rgb = rgb(color)
    h.element.rPr.rFonts.set(qn('w:ascii'), 'Calibri'); h.element.rPr.rFonts.set(qn('w:hAnsi'), 'Calibri')
    h.paragraph_format.space_before = Pt(before); h.paragraph_format.space_after = Pt(after); h.paragraph_format.keep_with_next = True

def spacer(pt=4):
    p = d.add_paragraph(); p.paragraph_format.space_after = Pt(0); p.paragraph_format.space_before = Pt(0)
    r = p.add_run(' '); r.font.size = Pt(pt); return p

def shade(cell, color):
    tcPr = cell._tc.get_or_add_tcPr(); s = OxmlElement('w:shd')
    s.set(qn('w:val'), 'clear'); s.set(qn('w:color'), 'auto'); s.set(qn('w:fill'), color); tcPr.append(s)

def borders(table, color='D9D9D9', sz=4, only=None):
    tblPr = table._tbl.tblPr; b = OxmlElement('w:tblBorders')
    for e in ('top', 'left', 'bottom', 'right', 'insideH', 'insideV'):
        x = OxmlElement(f'w:{e}')
        show = only is None or e in only
        x.set(qn('w:val'), 'single' if show else 'nil'); x.set(qn('w:sz'), str(sz)); x.set(qn('w:color'), color); b.append(x)
    tblPr.append(b)

def cell_margins(table, top=100, bottom=100, left=140, right=140):
    tblPr = table._tbl.tblPr; m = OxmlElement('w:tblCellMar')
    for k, v in (('top', top), ('left', left), ('bottom', bottom), ('right', right)):
        e = OxmlElement(f'w:{k}'); e.set(qn('w:w'), str(v)); e.set(qn('w:type'), 'dxa'); m.append(e)
    tblPr.append(m)

def left_bar(cell, color, sz=36):
    tcPr = cell._tc.get_or_add_tcPr(); b = OxmlElement('w:tcBorders')
    e = OxmlElement('w:left'); e.set(qn('w:val'), 'single'); e.set(qn('w:sz'), str(sz)); e.set(qn('w:color'), color); b.append(e); tcPr.append(b)

def rich(p, text, size=None, color=None):
    """**bold** and `code` inline."""
    import re
    for part in re.split(r'(\*\*[^*]+\*\*|`[^`]+`)', text):
        if not part: continue
        if part.startswith('**'): r = p.add_run(part[2:-2]); r.bold = True
        elif part.startswith('`'): r = p.add_run(part[1:-1]); r.font.name = 'Consolas'; r.font.size = Pt(10); r.font.color.rgb = rgb(DARK)
        else: r = p.add_run(part)
        if size and not part.startswith('`'): r.font.size = Pt(size)
        if color: r.font.color.rgb = rgb(color)
    return p

def para(text, **kw):
    p = d.add_paragraph(); rich(p, text, **kw); return p

def h1(t, page_break=True):
    h = d.add_heading(t, 1); h.paragraph_format.page_break_before = page_break
    return h
def h2(t): return d.add_heading(t, 2)
def h3(t): return d.add_heading(t, 3)

def steps(items):
    """Numbered circles in a 2-column table: easy to follow."""
    t = d.add_table(rows=len(items), cols=2); t.alignment = WD_TABLE_ALIGNMENT.LEFT; borders(t, only=[]); cell_margins(t, 50, 50, 60, 60)
    for i, s in enumerate(items, 1):
        a, b = t.cell(i - 1, 0), t.cell(i - 1, 1); a.width = Cm(1.0); b.width = Cm(15.9)
        p = a.paragraphs[0]; p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        r = p.add_run(str(i)); r.bold = True; r.font.color.rgb = rgb('FFFFFF'); r.font.size = Pt(12); shade(a, GREEN)
        rich(b.paragraphs[0], s)
    spacer()

def callout(kind, text):
    color, fill, label = {'tip': (GREEN, 'EAF5EC', 'TIP'), 'warn': (ORANGE, 'FFF1E3', 'IMPORTANT'), 'note': ('5B6B7A', 'EEF2F5', 'NOTE')}[kind]
    t = d.add_table(rows=1, cols=1); borders(t, only=[]); cell_margins(t, 90, 90, 160, 140)
    c = t.cell(0, 0); shade(c, fill); left_bar(c, color)
    p = c.paragraphs[0]; r = p.add_run(label + '  '); r.bold = True; r.font.size = Pt(9.5); r.font.color.rgb = rgb(color); rich(p, text, size=10.5)
    spacer()

def bullets(items):
    for s in items:
        p = d.add_paragraph(style='List Bullet'); rich(p, s); p.paragraph_format.space_after = Pt(2)

def _jpg(name):
    im = Image.open(os.path.join(IMG, name + '.png')).convert('RGB')
    im.thumbnail((1100, 1500) if im.height > im.width else (1500, 1000))
    b = io.BytesIO(); im.save(b, 'JPEG', quality=82); b.seek(0); return b, im.size

def shot(name, caption, width=None):
    b, (w, h) = _jpg(name)
    width = width or (Cm(5.6) if h > w else Cm(15.5))
    p = d.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER; p.paragraph_format.keep_with_next = True
    p.add_run().add_picture(b, width=width)
    c = d.add_paragraph(); c.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = c.add_run(caption); r.italic = True; r.font.size = Pt(9); r.font.color.rgb = rgb('6B6B6B')

def shots(items):
    """Phone screenshots side by side (items: [(name, caption)])."""
    t = d.add_table(rows=2, cols=len(items)); t.alignment = WD_TABLE_ALIGNMENT.CENTER; borders(t, only=[])
    for i, (n, cap) in enumerate(items):
        b, _ = _jpg(n)
        p = t.cell(0, i).paragraphs[0]; p.alignment = WD_ALIGN_PARAGRAPH.CENTER; p.add_run().add_picture(b, width=Cm(5.0))
        q = t.cell(1, i).paragraphs[0]; q.alignment = WD_ALIGN_PARAGRAPH.CENTER
        r = q.add_run(cap); r.italic = True; r.font.size = Pt(9); r.font.color.rgb = rgb('6B6B6B')
    d.add_paragraph()

def table(rows, widths, header=True):
    t = d.add_table(rows=len(rows), cols=len(rows[0])); t.autofit = False; borders(t, 'D0D7D2'); cell_margins(t, 70, 70, 110, 110)
    for ci, wd in enumerate(widths): t.columns[ci].width = Cm(wd)
    for ri, row in enumerate(rows):
        for ci, txt in enumerate(row):
            c = t.cell(ri, ci); c.width = Cm(widths[ci]); p = c.paragraphs[0]; rich(p, txt, size=10.5)
            if header and ri == 0:
                shade(c, GREEN)
                for r in p.runs: r.bold = True; r.font.color.rgb = rgb('FFFFFF')
            elif ri % 2 == 0: shade(c, 'F4F8F5')
    spacer(6)

def field(par, instr):
    r = par.add_run()
    for typ in ('begin', 'instr', 'separate', 'text', 'end'):
        if typ == 'instr':
            e = OxmlElement('w:instrText'); e.set(qn('xml:space'), 'preserve'); e.text = instr
        elif typ == 'text':
            e = OxmlElement('w:t'); e.text = '1'
        else:
            e = OxmlElement('w:fldChar'); e.set(qn('w:fldCharType'), typ)
        r._r.append(e)
    return r

# ---------- header / footer ----------
sec.different_first_page_header_footer = True
fp = sec.footer.paragraphs[0]; fp.alignment = WD_ALIGN_PARAGRAPH.CENTER
r = fp.add_run('Arudra Attender · User Guide · page '); r.font.size = Pt(9); r.font.color.rgb = rgb('888888')
pr = field(fp, 'PAGE'); pr.font.size = Pt(9); pr.font.color.rgb = rgb('888888')

# ======================= COVER =======================
for _ in range(2): d.add_paragraph()
p = d.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
p.add_run().add_picture(os.path.join(IMG, 'logo.png'), width=Cm(11))
p = d.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER; p.paragraph_format.space_before = Pt(40)
r = p.add_run('User Guide'); r.bold = True; r.font.size = Pt(44); r.font.color.rgb = rgb(GREEN)
p = d.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
r = p.add_run('Clock in, apply for leave, check payslips, and run payroll.\nStep by step, with pictures.'); r.font.size = Pt(15); r.font.color.rgb = rgb('555555')
for _ in range(5): d.add_paragraph()
t = d.add_table(rows=1, cols=3); borders(t, only=[]); t.alignment = WD_TABLE_ALIGNMENT.CENTER
for i, (a, b) in enumerate((('For employees', 'Part A'), ('For HR and admins', 'Part B'), ('For the office kiosk', 'Part C'))):
    c = t.cell(0, i); shade(c, 'EAF5EC'); p = c.paragraphs[0]; p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = p.add_run(b + '\n'); r.font.size = Pt(10); r.font.color.rgb = rgb(ORANGE); r.bold = True
    r = p.add_run(a); r.bold = True; r.font.size = Pt(13); r.font.color.rgb = rgb(DARK)
d.add_paragraph()
p = d.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
r = p.add_run('Screenshots use sample data with fictional employees.'); r.italic = True; r.font.size = Pt(9); r.font.color.rgb = rgb('888888')

# ======================= START HERE =======================
h1('Start here')
para('This guide is built around **what you want to do**. Find your role, then jump to the task.')
table([
    ['I am…', 'I want to…', 'Go to'],
    ['An **employee**', 'Clock in or out', 'A1 Clock in and out'],
    ['', 'Ask for leave, fix a missed punch, see my payslip', 'A3 to A6'],
    ['**HR** or **admin**', 'Add people, approve flagged punches, run payroll', 'Part B'],
    ['**HR** setting up a **kiosk**', 'Put a shared tablet at the entrance', 'Part C'],
    ['Anyone', 'Something is not working', 'Part D Fixes'],
], [4.2, 8.2, 4.5])

h2('How the app works in one minute')
steps([
    '**You punch in and out.** By face, by employee ID, from your phone, or on the office kiosk.',
    '**The app checks** where you are, the office WiFi, your face and your phone. A failed check **never blocks you**. It marks the punch for HR to look at.',
    '**HR approves** flagged punches and fixes mistakes.',
    '**Payroll is calculated from approved hours.** Only approved, finished days are paid.',
])
callout('tip', 'Open the app at the web address your company gave you (hosted on Render). Add `/login` to sign in, `/punch` for face punch, or `/kiosk` for the shared tablet. If the app has been idle, the first page can take up to a minute to wake up. Wait, then reload.')

h2('Words you will see')
table([
    ['Word', 'Meaning'],
    ['**Session**', 'One clock-in to clock-out.'],
    ['**Pending / Flagged**', 'A check failed. Waiting for HR to approve.'],
    ['**Honour score**', 'A monthly rating out of 100 for attendance, being on time, full hours and discipline.'],
], [4.5, 12.4])

# ======================= PART A =======================
h1('Part A. For employees')
para('Everything here uses your **phone** or any web browser. You do not need to install anything unless your company gives you the Android app.', color='555555')

h2('A0. Sign in the first time')
steps([
    'Open the app address and go to **Sign in**.',
    'Type your **Employee ID** (or your phone number) and your **password**.',
    'If the app asks you to **change your password**, choose a new one (at least 8 characters).',
])
shot('01_login', 'The sign-in screen. The green button signs in; the white button is face punch.')
callout('note', 'Five wrong attempts lock your ID for **15 minutes**. Forgot your password? Ask HR to reset it.')

h2('A1. Clock in and out')
h3('Easiest: face punch (no sign-in)')
steps([
    'Open the app and tap **Punch in with your face**.',
    '**Look at the camera**, then **turn your head slightly**.',
    'The app says who you are and clocks you **in** or **out**.',
])
shot('02_face_punch', 'Face punch. In a dark room the screen turns white to light your face.')
callout('tip', 'First time? Enrol your face once: **Sign in → Profile → My face**. Use good light, no mask or sunglasses.')

h3('If your face is not recognised')
steps([
    'After **3 misses** the app offers **We could not recognise you**.',
    'Type your **Employee ID** and **phone number**. Choose **Clocking in** or **Clocking out**.',
    'Tap **Take photo**, then **Send for approval**.',
    'HR sees your photo and approves. You are clocked in at the time you asked for.',
])

h3('From the portal')
para('Sign in and tap **Check in** (or **Check out**) on the Home screen. Allow **location** when your phone asks.')
shot('03_portal_home', 'Home: today’s status, the Check in / Check out button, your honour score.')
callout('note', 'If a check fails (for example you are outside the office), you can still send the punch. It is marked **pending** and HR decides.')

h2('A2. What the result means')
table([
    ['You see', 'What it means', 'What to do'],
    ['Checked in / out', 'Done.', 'Nothing.'],
    ['Too soon', 'You punched again too quickly.', 'Wait a minute, try again.'],
    ['Not recognised', 'Face did not match.', 'Try again, or use your ID.'],
    ['Ambiguous', 'Face matched more than one person.', 'Use your ID.'],
    ['Past open', 'An earlier day was never clocked out.', 'Ask HR to fix it.'],
    ['Pending', 'A check failed.', 'Nothing. HR will review.'],
], [3.8, 6.8, 6.3])

h2('A3. See my attendance')
para('Tap **Attendance** at the bottom. You see the month at a glance and a day-by-day list with in time, out time and hours.')
shot('04_timesheet', 'Attendance summary and daily log.')

h2('A4. Ask for leave')
steps([
    'Tap **Leave**.',
    'Pick the **leave type** (casual, sick, earned, unpaid).',
    'Choose **From** and **To** dates. Turn on **Half day** if needed.',
    'Add a short reason (optional) and tap **Send**.',
])
shot('05_leave', 'New leave request.')
bullets([
    'Only **working days** count. Weekly offs and holidays in your range are skipped.',
    'You cannot ask for more days than you have left, or overlap another request.',
    'HR approves or rejects. You see the status on the same screen.',
])

h2('A5. Fix a missed or wrong punch')
steps([
    'Tap **Profile → Time corrections** (or the **Time correction** button on Home).',
    'Pick the **date** and enter the correct **Clock in** and **Clock out** times.',
    'Write **what happened** and tap **Send to HR**.',
])
shot('07_corrections', 'Time correction request.')
callout('warn', 'A day left open with no check-out is **not paid** until it is fixed. Send a correction as soon as you notice.')

h2('A6. See my payslip')
para('Tap **Profile → Payslips**. Each month shows hours, overtime, deductions and **net pay**. Payslips appear after HR generates payroll for that month.')
shot('08_payslips', 'Payslips (empty until payroll is generated).')

h2('A7. My profile, face, phone and language')
shots([('06_profile', 'Profile menu'), ('09_my_face', 'My face'), ('10_my_phone', 'My phone')])
bullets([
    '**My face:** enrol your face once. Only HR can change it later.',
    '**My phone:** register your phone. The first one is approved automatically when you are on the office WiFi. Later phones wait for HR.',
    '**Settings:** choose **language** (English, தமிழ், हिन्दी), text size, check camera and location permissions, and **change your password**.',
])
shot('11_settings', 'Settings.', width=Cm(5.6))
callout('tip', 'Optional: HR can give you a one-time **app code** to pair your phone. After that, your punches carry a secure signature from your phone.')

# ======================= PART B =======================
h1('Part B. For HR and admins')
para('Sign in with your **email and password**. You land on the **HR console**. The menu on the left has every section. A number badge on **Approvals** shows what is waiting.', color='555555')
shot('20_hr_dashboard', 'The HR dashboard.')

h2('B0. Your first day: set up in 6 steps')
steps([
    '**Change the default admin password** when the app asks.',
    '**Settings → General settings → Company:** enter the company name, address, GSTIN and PAN.',
    '**Locations:** add your office place and its radius, and add the office **WiFi**.',
    '**Payroll → Pay settings:** set standard hours, weekly off, overtime and deductions.',
    '**Employees:** add everyone, with pay details.',
    '**Devices / Kiosks:** pair the office kiosk (see Part C).',
])

h2('B1. Add and manage employees')
steps([
    'Open **Employees** and tap **Add employee**.',
    'Fill in **name, employee ID, phone, email, role** and **pay** (hourly rate or monthly salary). IDs and phone numbers must be unique.',
    'Save. Give the employee their ID and starting password.',
])
shot('21_employees', 'Employee list. Click a row to open that person.')
para('Click an employee to open their panel. It has three tabs:')
shot('22_employee_drawer', 'Profile tab: name, ID, phone, role, punch method.')
shot('23_employee_pay', 'Pay tab: hourly rate or monthly salary, personal weekly off.')
shot('24_employee_access', 'Access tab: reset password, app code, face, deactivate.')
callout('tip', '**Deactivate** stops sign-in and punching but keeps all history. You can reactivate any time. Remember to press **Save changes** after editing.')

h2('B2. Approve flagged punches (do this daily)')
steps([
    'Open **Approvals → To approve**.',
    'Read the reason shown (for example “Outside Head Office” or “No face enrolled”) and the employee’s note.',
    'Tap **Approve** for the good ones, or **Reject**.',
])
shot('29_to_approve', 'Flagged punches waiting for HR.')
callout('warn', 'Only **approved, finished** sessions are paid. A session with **No check-out** cannot be approved until you set the check-out time (Attendance → Fix a time).')

h3('Photo requests')
para('When someone’s face fails 3 times they send a photo. Open **Approvals → Photo requests**, check the photo, then **Approve** (clocks them in or out at the time they asked) or **Reject**.')
shot('30_photo', 'Photo requests.')
h3('Weekly off requests')
para('Employees can ask for a different weekly-off day. Approve to apply it.')
shot('31_weekly_off', 'Weekly off requests.')

h2('B3. Attendance: register and corrections')
para('**Attendance → Register** shows everyone, day by day. Use it to **mark attendance** for a missed day or **fix a time**.')
shot('25_register', 'Register.')
para('**Attendance → Corrections** lists correction requests. Compare the old and new times, then approve or reject.')
shot('26_corrections', 'Correction requests.')

h2('B4. Leave and holidays')
steps([
    'Open **Leave & Holidays → Leave**. Approve or reject requests.',
    'To record leave for someone (for example they phoned in sick), use **Add leave**. It is approved at once.',
    'Under **Holidays**, add company holidays and choose **paid** or **unpaid**.',
])
shot('27_leave', 'Leave requests and leave types.')
shot('28_holidays', 'Holidays.')
table([
    ['Item', 'Effect on pay'],
    ['**Paid holiday**', 'Everyone gets one standard day, even if absent. Anyone who works is also paid for the hours.'],
    ['**Unpaid holiday**', 'A day off with no pay.'],
    ['**Paid leave**', 'One standard day credited per leave day.'],
    ['**Unpaid leave**', 'Nothing credited. Shown on the payslip.'],
], [4.5, 12.4])

h2('B5. Locations and office WiFi')
steps([
    'Open **Locations**. Tap **Add location**, name it, and set the **radius** in metres.',
    'Open the **WiFi** tab. While connected to the **office WiFi**, tap **Use my current network**.',
])
shot('32_locations', 'Office locations.')
shot('33_wifi', 'Office WiFi.')
callout('note', 'If you add **no** locations or networks, those checks are simply skipped.')

h2('B6. Phones')
para('**Devices / Kiosks → Phones** lists registered phones. **Approve** a waiting phone or **Revoke** one. Each employee can have one approved phone.')
shot('34_phones', 'Registered phones.')

h2('B7. Run payroll')
steps([
    'First clear **Approvals → To approve** and **Leave → requests**.',
    'Open **Payroll**, choose the **month**, and tap **Preview**. Nothing is saved yet.',
    'Check the numbers. Use **Loss of pay review** if a day looks wrong.',
    'Tap **Generate**. You can create **one run per month**.',
    'To change one payslip, tap the **pencil** next to it (pay, allowances, bonus, deductions, adjustment).',
])
shot('36_payroll', 'Payroll: choose the month, then Preview.')
shot('37_payroll_preview', 'Preview of the month. Nothing is saved until you Generate.')
table([
    ['Pay type', 'How it is calculated'],
    ['**Hourly**', 'Hours × hourly rate.'],
    ['**Monthly**', 'Base ÷ (standard hours × scheduled days) × hours worked. Never more than the base.'],
    ['**Overtime**', 'Hours beyond the standard day, paid at the overtime multiplier.'],
    ['**Adjustment**', 'An amount added to or taken from net pay after deductions.'],
], [4.5, 12.4])
h3('Loss of pay review')
para('Day by day, what each person’s attendance means for pay. Tap the pencil to change a day. Add a reason. The change is recorded and marked “changed by HR”.')
shot('38_lop', 'Loss of pay review.')
h3('Honour scores')
para('Each month every employee gets a score out of 100 (Gold 90+, Silver 75+, Bronze 60+). Approved leave, holidays and weekly offs never count against anyone. Tap a person for the breakdown.')
shot('39_scores', 'Honour scores.')

h2('B8. Pay settings')
para('**Payroll → Pay settings** has five sections down the left. A small dot means you have unsaved changes. Press **Save** or **Discard**.')
shot('40_pay_settings', 'Pay and overtime.')
table([
    ['Section', 'What you set'],
    ['**Pay & overtime**', 'Default pay mode, how a monthly shortfall is charged, overtime multiplier.'],
    ['**Work time**', 'Standard hours per day and the company weekly off.'],
    ['**Loss of pay**', 'Grace minutes, half-day minimum, shift start, late limits.'],
    ['**Honour score**', 'How much each part counts, and the monthly bonus.'],
    ['**Deductions**', 'Rules taken from gross pay (percent or fixed amount).'],
], [4.5, 12.4])
shot('41_ps_worktime', 'Work time.')
shot('44_ps_deductions', 'Deductions.')
callout('warn', 'Three example deductions (provident fund and others) are shipped **switched off**. Rates differ by country, state and year, so **check them before turning one on**.')
callout('note', 'Changes apply to **new punches and new payroll runs**. Days already totalled keep their numbers.')

h2('B9. Company and punch settings')
para('**Settings → General settings** has two sections: **Company** (name, address, GSTIN, PAN) and **Punch rules**.')
shot('45_general', 'Company details.')
shot('46_punch_rules', 'Punch rules: what happens when a check fails, minimum gap between punches.')
para('Under **Language** pick your own screen language and the **default language for employees**. **App info** shows details for support.')
shot('47_language', 'Language settings.')

# ======================= PART C =======================
h1('Part C. The office kiosk')
para('A shared tablet or computer at the entrance. Employees punch with their face, or with their ID if their face fails.', color='555555')
h2('C1. Set it up (HR, one time)')
steps([
    'In the HR console open **Devices / Kiosks → Kiosks**. Type a name, tap **Create**, and copy the **pairing code**.',
    'On the tablet, open the app address followed by `/kiosk`.',
    'Type the code and tap **Pair**. Allow **camera** access.',
])
shot('35_kiosks', 'Kiosks list in the HR console.')
shot('12_kiosk_pair', 'Kiosk pairing screen on the tablet.', width=Cm(11))
callout('tip', 'Lost the tablet? Tap **Deactivate** on that kiosk. Need to pair another? Tap **New code**.')
h2('C2. Using the kiosk (employees)')
steps([
    'Tap **Check in** or **Check out**.',
    '**Look at the camera**, then **turn your head slightly**.',
    'No match? Tap **Use my ID instead**, type your ID, take a photo, and tap **Send for approval**.',
])

# ======================= PART D =======================
h1('Part D. Quick fixes')
table([
    ['Problem', 'Try this'],
    ['Forgot my password', 'Ask HR to reset it (Employees → Access tab).'],
    ['Locked out', 'Wait 15 minutes, then try again.'],
    ['Face not recognised', 'More light, remove mask or glasses. After 3 misses send a photo request.'],
    ['Forgot to clock out', 'Send a **time correction**. Until it is fixed the day is unpaid.'],
    ['My punch says “pending”', 'A check failed. HR will review it. You are not blocked.'],
    ['Camera or location does not work', 'Allow permission in your browser or phone. The page must be HTTPS (the Render address is).'],
    ['The first page is very slow', 'The app was asleep. Wait up to a minute and reload.'],
    ['My pay looks wrong', 'Open Payslips. Ask HR to check **Loss of pay review**.'],
    ['HR: payroll will not generate', 'A run for that month already exists. See Past runs.'],
    ['HR: cannot approve a punch', 'It has no check-out. Set one in Attendance → Fix a time.'],
    ['HR: a new phone cannot punch', 'Approve it in Devices / Kiosks → Phones.'],
], [5.3, 11.6])
h2('Need more help?')
para('Ask your HR team. Admins can find technical notes in `docs/operations.md` (backup, restore, settings) and `docs/face-data-policy.md` (how face data is handled).')

# settings: refresh fields when opened
d.save(OUT); print('saved', OUT, os.path.getsize(OUT) // 1024, 'KB')
