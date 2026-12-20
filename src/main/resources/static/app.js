"use strict";

const byId = id => document.getElementById(id);
const content = byId("content");
const modal = byId("modal");
const roles = { ADMIN: "Administrator", RECEPTIONIST: "Receptionist", DOCTOR: "Doctor", PATIENT: "Patient" };
const routes = [
  ["Workspace", "overview", "Overview", "⌂", ["ADMIN", "RECEPTIONIST", "DOCTOR"]],
  ["Workspace", "my-visits", "My appointments", "▤", ["PATIENT"]],
  ["Workspace", "profile", "My profile", "◎", ["ADMIN", "RECEPTIONIST", "DOCTOR", "PATIENT"]],
  ["Workspace", "find", "Find a doctor", "⊕", ["PATIENT"]],
  ["Workspace", "myqueue", "My waitlist", "≡", ["PATIENT"]],
  ["Workspace", "records", "My health records", "▤", ["PATIENT"]],
  ["Workspace", "doctor-queue", "Waitlist requests", "≡", ["DOCTOR"]],
  ["Workspace", "schedule", "My schedule", "☷", ["DOCTOR"]],
  ["Workspace", "appointments", "Appointments", "▤", ["ADMIN", "RECEPTIONIST", "DOCTOR"]],
  ["Workspace", "patients", "Patients", "◇", ["ADMIN", "RECEPTIONIST"]],
  ["Workspace", "waitlist", "Waitlist", "≡", ["ADMIN", "RECEPTIONIST"]],
  ["Workspace", "emergency", "Pregnancy emergency", "✚", ["ADMIN", "RECEPTIONIST"]],
  ["Management", "doctors", "Doctors", "◉", ["ADMIN", "RECEPTIONIST"]],
  ["Management", "receptionists", "Receptionists", "▣", ["ADMIN"]],
  ["Management", "departments", "Departments", "▦", ["ADMIN", "RECEPTIONIST"]],
  ["Management", "slots", "Availability", "◷", ["ADMIN", "RECEPTIONIST", "DOCTOR"]],
  ["Management", "roster", "On-call roster", "◔", ["ADMIN"]],
  ["Management", "analytics", "Analytics", "▥", ["ADMIN"]],
  ["Management", "reminders", "Reminders", "✉", ["ADMIN"]]
];
let session = null;
try { session = JSON.parse(sessionStorage.getItem("harbor-session") || "null"); } catch (_) {}
let setupToken = null;
const state = {
  route: "",
  request: 0,
  charts: [],
  patientSearch: "",
  appointment: { date: "", doctorId: "", status: "", risk: "", q: "", page: 0 },
  scheduleDate: "",
  analytics: { from: "", to: "" },
  reopenDepartmentId: null,
  slots: { doctorId: "", date: "" },
  roster: { date: "" },
  timeZone: "Asia/Kolkata",
  demo: false,
  demoPatientEmail: "",
  demoMail: false,
  setupDelivery: "email",
  toastTimer: null
};
let fieldNumber = 0;

function h(value) {
  return String(value ?? "").replace(/[&<>"']/g, character => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
  })[character]);
}

function hospitalDay() {
  const parts = Object.fromEntries(new Intl.DateTimeFormat("en-CA", {
    timeZone: state.timeZone, year: "numeric", month: "2-digit", day: "2-digit"
  }).formatToParts(new Date()).map(({ type, value }) => [type, value]));
  return parts.year + "-" + parts.month + "-" + parts.day;
}

function dayLabel(value) {
  const date = new Date(String(value).slice(0, 10) + "T12:00:00");
  return isNaN(date) ? String(value ?? "") : new Intl.DateTimeFormat("en-GB", {
    day: "numeric", month: "short", year: "numeric"
  }).format(date);
}

function dateTime(value) {
  if (!value) return "—";
  const raw = String(value);
  if (/[zZ]$|[+-]\d\d:\d\d$/.test(raw)) {
    const date = new Date(raw);
    return isNaN(date) ? raw : new Intl.DateTimeFormat("en-GB", {
      timeZone: state.timeZone, dateStyle: "medium", timeStyle: "short"
    }).format(date);
  }
  const time = raw.slice(11, 16);
  return dayLabel(raw) + (time ? " · " + time : "");
}

function percent(number, digits = 0) {
  return number == null || !Number.isFinite(Number(number)) ? "—" : new Intl.NumberFormat("en", {
    maximumFractionDigits: digits
  }).format(number) + "%";
}

function statusName(value) {
  if (value === "NO_SHOW") return "No-show";
  return String(value || "").toLowerCase().replaceAll("_", " ").replace(/^./, start => start.toUpperCase());
}

function same(value, other) { return String(value) === String(other); }
function admin() { return session?.role === "ADMIN"; }
function staff() { return admin() || session?.role === "RECEPTIONIST"; }

async function request(path, options = {}) {
  const { method = "GET", body, query, quiet = false } = options;
  const url = new URL("/api" + path, location.origin);
  for (const [key, value] of Object.entries(query || {})) {
    if (value != null && value !== "") url.searchParams.set(key, value);
  }
  const headers = { Accept: options.binary ? "*/*" : "application/json" };
  if (session?.token) headers.Authorization = "Bearer " + session.token;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const response = await fetch(url, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  if (response.ok && options.binary) return response.blob();
  if (response.status === 204) return null;
  const type = response.headers.get("content-type") || "";
  const data = type.includes("json") ? await response.json() : await response.text();
  if (!response.ok) {
    if (response.status === 401 && !quiet && path !== "/auth/login") signOut("Your session ended. Sign in again.");
    const message = data?.detail || data?.message || data?.error;
    throw new Error(message || (response.status === 403 ? "Your account does not have access to this action." :
      response.status === 401 ? "Check your email and password." : "The request could not be completed."));
  }
  return data;
}

function setMessage(node, message) {
  node.textContent = message || "";
  node.hidden = !message;
}

function notify(message) {
  const toast = byId("toast");
  setMessage(toast, message);
  clearTimeout(state.toastTimer);
  state.toastTimer = setTimeout(() => { toast.hidden = true; }, 4600);
}

function showReceptionists(show) {
  byId("role-options").hidden = show;
  byId("receptionist-options").hidden = !show;
  byId("sign-in-title").textContent = show ? "Receptionists" : "Sign in";
  byId("sign-in-description").hidden = show;
  byId("login-form").hidden = show;
  byId("demo-entry-description").hidden = show;
  setMessage(byId("login-error"), "");
}

function signOut(message) {
  directory=[]; summaries=[]; openTimes=[]; finding={q:"",date:"",move:""};
  state.savedVisit=null;
  session = null;
  setupToken = null;
  sessionStorage.removeItem("harbor-session");
  state.request++;
  if (modal.open) modal.close();
  destroyCharts();
  state.route = "";
  state.appointment = { date: "", doctorId: "", status: "", risk: "", q: "", page: 0 };
  state.scheduleDate = "";
  state.patientSearch = "";
  state.slots = { doctorId: "", date: "" };
  state.roster = { date: "" };
  state.analytics = { from: "", to: "" };
  state.reopenDepartmentId = null;
  byId("workspace").hidden = true;
  content.replaceChildren();
  byId("sign-in").hidden = false;
  history.replaceState(null, "", location.pathname + location.search);
  byId("sign-in-description").textContent = "Use your hospital account.";
  byId("activation-form").hidden = true;
  byId("activation-form").reset();
  byId("demo-entry").hidden = !state.demo;
  byId("login-form").reset();
  showReceptionists(false);
  setMessage(byId("sign-in-notice"), "");
  setMessage(byId("activation-error"), "");
  setMessage(byId("login-error"), message);
  byId("email").focus();
}

function openSetupLink() {
  if (!location.hash.startsWith("#setup=")) return false;
  const token = new URLSearchParams(location.hash.slice(1)).get("setup");
  signOut();
  setupToken = token;
  byId("sign-in-title").textContent = "Set your password";
  byId("sign-in-description").textContent = "Choose a password for your hospital account.";
  byId("login-form").hidden = true;
  byId("demo-entry").hidden = true;
  byId("activation-form").hidden = false;
  byId("sign-in-title").focus();
  return true;
}

async function activateAccount(form) {
  const { password, confirmation } = fieldsFrom(form);
  const message = byId("activation-error");
  const token = setupToken;
  const button = form.querySelector("[type=submit]");
  if (button.disabled) return;
  setMessage(message, "");
  if (!token) return setMessage(message, "Open the setup link from your invitation email.");
  if (password !== confirmation) return setMessage(message, "The passwords must match.");
  if (password.length < 12 || new TextEncoder().encode(password).length > 72) {
    return setMessage(message, "Use at least 12 characters and at most 72 UTF-8 bytes.");
  }
  button.disabled = true;
  byId("cancel-activation").disabled = true;
  try {
    await request("/auth/activate", { method: "POST", body: { token, password }, quiet: true });
    if (setupToken === token) {
      signOut();
      setMessage(byId("sign-in-notice"), "Your password is set. Sign in with your email and new password.");
    }
  } catch (error) {
    if (setupToken === token) setMessage(message, error.message);
  } finally {
    button.disabled = false;
    byId("cancel-activation").disabled = false;
  }
}

async function login(email, password) {
  const form = byId("login-form");
  const buttons = [...document.querySelectorAll("#sign-in button")];
  buttons.forEach(button => { button.disabled = true; });
  setMessage(byId("sign-in-notice"), "");
  setMessage(byId("login-error"), "");
  try {
    const signedIn = await request("/auth/login", { method: "POST", body: { email, password }, quiet: true });
    if (signedIn.passwordChangeRequired) { form.reset(); firstMemberPassword(email, password); return; }
    session = signedIn;
    sessionStorage.setItem("harbor-session", JSON.stringify(session));
    form.reset();
    if(session.role==="PATIENT") history.replaceState(null,"","#my-visits");
    openWorkspace();
  } catch (error) {
    setMessage(byId("login-error"), error.message);
  } finally {
    buttons.forEach(button => { button.disabled = false; });
  }
}

function firstMemberPassword(email, temporaryPassword) {
  openDialog("Set your personal password", `<form id="first-password-form">
    <p>Choose a private password to finish signing in.</p><div class="form-grid">
    ${inputField("password", "New password", "password", "", true, 'autocomplete="new-password" minlength="12" maxlength="72"')}
    ${inputField("confirm", "Confirm password", "password", "", true, 'autocomplete="new-password" minlength="12" maxlength="72"')}
    </div><p class="form-message" role="alert" hidden></p><div class="dialog-actions">
    <button class="btn btn-primary" type="submit">Set password</button></div></form>`);
  const form = byId("first-password-form");
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const values = fieldsFrom(form);
    const message = form.querySelector(".form-message");
    if (values.password !== values.confirm) { setMessage(message, "Passwords do not match."); return; }
    const button = form.querySelector("[type=submit]");
    button.disabled = true;
    try {
      await request("/auth/first-password", { method: "POST", quiet: true,
        body: { email, currentPassword: temporaryPassword, newPassword: values.password } });
      modal.close();
      setMessage(byId("sign-in-notice"), "Password set. Sign in with your new password.");
    } catch (error) { setMessage(message, error.message); }
    finally { button.disabled = false; }
  });
}

function openWorkspace() {
  byId("sign-in").hidden = true;
  byId("workspace").hidden = false;
  byId("workspace-home").href = session.role === "PATIENT" ? "#my-visits" : "#overview";
  const user = session.name || session.email;
  byId("user-name").textContent = user;
  byId("user-role").textContent = roles[session.role] || session.role;
  byId("initials").textContent = user.split(/\s+/).slice(0, 2).map(part => part[0]).join("").toUpperCase();
  byId("work-date").textContent = new Intl.DateTimeFormat("en-GB", {
    timeZone: state.timeZone, weekday: "short", day: "numeric", month: "short", year: "numeric"
  }).format(new Date());
  showRoute(true);
}

function action(label, name, id = "", kind = "quiet", className = "") {
  return `<button type="button" class="btn btn-${kind} ${className}" data-action="${h(name)}" data-id="${h(id)}">${h(label)}</button>`;
}

function link(label, route, kind = "quiet", className = "") {
  return `<a class="btn btn-${kind} ${className}" href="#${h(route)}">${h(label)}</a>`;
}

function heading(title, text, actions = "") {
  return `<div class="page-heading"><div><h1>${h(title)}</h1>${text ? `<p>${h(text)}</p>` : ""}</div>
    ${actions ? `<div class="button-group">${actions}</div>` : ""}</div>`;
}

function panel(title, sub, body, actions = "") {
  return `<section class="panel"><div class="panel-head"><div><h2>${h(title)}</h2>
    ${sub ? `<p>${h(sub)}</p>` : ""}</div>${actions}</div>${body}</section>`;
}

function chip(label, modifier = "") {
  return `<span class="badge-chip${modifier ? " badge-" + modifier : ""}">${h(label)}</span>`;
}

function riskChip(row) {
  if (row.emergency) return chip(row.overflow ? "Overflow" : "Emergency", "high");
  if (row.riskScore == null) return "—";
  const level = row.riskScore >= 61 ? "High" : row.riskScore >= 31 ? "Medium" : "Low";
  return chip(level + " " + row.riskScore, level.toLowerCase());
}

function statusChip(status) {
  const modifier = { SHOWED: "low", NO_SHOW: "high", CANCELLED: "neutral", OFFERED: "medium" }[status] || "";
  return chip(statusName(status), modifier);
}

function table(headers, rows, empty = "No records to display.") {
  if (rows.length === 0) return `<p class="empty">${h(empty)}</p>`;
  return `<div class="table-wrap"><table class="data-table"><thead><tr>${headers.map(header =>
    `<th scope="col"${header === "Actions" ? ' class="action-cell"' : ""}>${h(header)}</th>`).join("")}</tr></thead>
    <tbody>${rows.map(row => `<tr>${row.map((value, index) =>
      `<td${headers[index] === "Actions" ? ' class="action-cell"' : ""}>${value}</td>`).join("")}</tr>`).join("")}</tbody></table></div>`;
}

function stats(entries) {
  return `<div class="stats">${entries.map(([name, value], index) => `<div class="stat${index === 0 ? " stat-accent" : ""}">
    <span>${h(name)}</span><strong>${h(value ?? "—")}</strong></div>`).join("")}</div>`;
}

function selectOptions(items, placeholder, selected, label = item => item.name || item.label) {
  return (placeholder == null ? "" : `<option value="">${h(placeholder)}</option>`) + items.map(item =>
    `<option value="${h(item.id)}"${same(item.id, selected) ? " selected" : ""}>${h(label(item))}</option>`).join("");
}

function inputField(name, label, type, value = "", required = false, extra = "") {
  const id = "field-" + ++fieldNumber;
  return `<div><label for="${id}">${h(label)}</label><input class="form-control" id="${id}"
    name="${h(name)}" type="${h(type)}" value="${h(value)}"${required ? " required" : ""} ${extra}></div>`;
}

function selectField(name, label, choices, required = false) {
  const id = "field-" + ++fieldNumber;
  return `<div><label for="${id}">${h(label)}</label><select class="form-select" id="${id}"
    name="${h(name)}"${required ? " required" : ""}>${choices}</select></div>`;
}

function fieldsFrom(form) { return Object.fromEntries(new FormData(form)); }

function renderNav() {
  let group = "";
  const sections = [];
  for (const [nextGroup, key, label, icon, allowed] of routes) {
    if (!allowed.includes(session.role) || (key === "reminders" && !admin())) continue;
    if (group !== nextGroup) {
      group = nextGroup;
      sections.push(`<div class="nav-group">${h(group)}</div>`);
    }
    sections.push(`<a class="nav-link" href="#${key}"${state.route === key ? ' aria-current="page"' : ""}>
      <span class="nav-icon" aria-hidden="true">${h(icon)}</span>${h(label)}</a>`);
  }
  byId("navigation").innerHTML = sections.join("");
}

function destroyCharts() {
  state.charts.forEach(chart => chart.destroy());
  state.charts = [];
}

function setMenu(open) {
  byId("workspace").classList.toggle("nav-open", open);
  byId("menu-toggle").setAttribute("aria-expanded", open ? "true" : "false");
}

async function showRoute(focus = false) {
  if (!session) return;
  const defaultRoute = session.role === "PATIENT" ? "my-visits" : "overview";
  const requestedRoute = location.hash.slice(1);
  const destination = requestedRoute || defaultRoute;
  const route = routes.find(item => item[1] === destination && item[4].includes(session.role))
    || routes.find(item => item[1] === defaultRoute);
  if (requestedRoute && requestedRoute !== route[1]) {
    history.replaceState(null, "", "#" + route[1]);
  }
  const requestId = ++state.request;
  state.route = route[1];
  if(state.route!=="find") finding.move="";
  renderNav();
  byId("breadcrumb").textContent = route[2];
  document.title = route[2] + " | Hospital Appointment prediction";
  setMenu(false);
  destroyCharts();
  content.setAttribute("aria-busy", "true");
  content.innerHTML = heading(route[2], "") + '<p class="empty" role="status">Loading…</p>';
  if (focus) content.focus();
  try {
    const result = await pageLoaders[route[1]]();
    if (requestId !== state.request) return;
    content.innerHTML = result.html || result;
    result.after?.();
  } catch (error) {
    if (requestId !== state.request) return;
    content.innerHTML = heading(route[2], "") +
      `<div class="panel panel-pad"><p class="form-message" role="alert">${h(error.message)}</p>${action("Try again", "reload")}</div>`;
  } finally {
    if (requestId === state.request) content.removeAttribute("aria-busy");
  }
}

function appointmentsTable(rows) {
  return table(["Patient", "Doctor", "Visit time", "Status", "Risk", "Actions"], rows.map(row => [
    `<strong>${h(row.patientName)}</strong>${row.confirmed ? "<small>Confirmed</small>" : ""}`,
    `${h(row.doctorName)}<small>${h(row.departmentName)}</small>`,
    `<span class="text-nowrap">${h(dateTime(row.scheduledAt))}</span>`,
    statusChip(row.status), riskChip(row), action("Details", "appointment", row.id, "quiet", "btn-sm")
  ]), "No appointments match this view.");
}

function boundedPage(number, pages) {
  return Math.max(0, Math.min(number, Math.max(0, pages - 1)));
}

function pager(page) {
  const count = page.totalElements || 0;
  if (!count) return "";
  const first = page.number * page.size + 1;
  return `<div class="pager"><span>${first}–${Math.min(first + page.size - 1, count)} of ${count}</span>
    <div class="button-group">
      <button class="btn btn-quiet btn-sm" type="button" data-action="page" data-id="${boundedPage(page.number - 1, page.totalPages)}"
        ${page.number <= 0 ? "disabled" : ""}>Previous</button>
      <button class="btn btn-quiet btn-sm" type="button" data-action="page" data-id="${boundedPage(page.number + 1, page.totalPages)}"
        ${page.number >= page.totalPages - 1 ? "disabled" : ""}>Next</button>
    </div></div>`;
}

async function loadOverview() {
  const today = hospitalDay();
  const [page, counts] = await Promise.all([
    request("/appointments", { query: { date: today, size: 8 } }),
    admin() ? request("/analytics") : Promise.all([
      request("/appointments", { query: { date: today, risk: "HIGH", size: 1 } }),
      request("/appointments", { query: { date: today, status: "BOOKED", size: 1 } })
    ])
  ]);
  const todayStats = admin() ? [
    ["Appointments today", counts.today.appointments], ["High-risk visits", counts.today.highRisk], ["Emergency visits", counts.today.emergencies]
  ] : [
    ["Appointments today", page.totalElements], ["High-risk visits", counts[0].totalElements], ["Booked today", counts[1].totalElements]
  ];
  return heading("Appointment overview",
    "Today, " + dayLabel(today), staff() ? action("Book appointment", "book", "", "primary") : "") +
    (staff() ? link("Emergency care for pregnant women", "emergency", "primary") : "") + stats(todayStats) +
    (session.role==="DOCTOR" ? panel("Waitlist requests","Patients awaiting a time","",link("Review requests ("+(await request(carePath+"doctor-queue")).length+")","doctor-queue","primary")) : "") +
    panel("Today's appointments", "Open a visit to review its risk and status.", appointmentsTable(page.content),
      session.role === "DOCTOR" ? link("My schedule", "schedule", "quiet", "btn-sm")
        : action("Full schedule", "today", "", "quiet", "btn-sm")) +
    (admin() ? panel("On-call coverage", "Obstetric shifts around the clock.", `<div class="panel-pad">${counts.coverageGaps.length ?
      gapList(counts.coverageGaps) : "<p class='mb-0'>No coverage gaps in the current roster window.</p>"}</div>`,
      link("View roster", "roster", "quiet", "btn-sm")) : "");
}

function shiftTable(shifts, empty) {
  const labels = { WORK: "Work shift", STAFF: "Work shift", ON_CALL: "On call" };
  return table([shifts.some(s => s.doctorName) ? "Doctor" : "Shift", "Starts", "Ends"], shifts.map(shift => [
    h(shift.doctorName || labels[shift.type] || statusName(shift.type)),
    h(dateTime(shift.startsAt)),
    h(dateTime(shift.endsAt))
  ]), empty);
}

function patientVisits(profile) {
  const now=localNow();
  const visits=[...(profile.appointments || [])].sort((a,b)=>a.scheduledAt.localeCompare(b.scheduledAt)||a.id-b.id);
  const active=row=>row.status==="BOOKED" && (row.endsAt||row.scheduledAt)>now;
  const upcoming=visits.filter(active);
  const history=visits.filter(r=>!active(r)).reverse();
  function card(row) {
    const future=row.status==="BOOKED" && row.scheduledAt>now;
    const label=row.status==="BOOKED" ?
      (future ? (row.confirmed?"Confirmed":"Booked") : active(row)?"In progress":"Attendance pending") :
      row.status==="SHOWED"?"Attended":statusName(row.status);
    const actions=future&&!row.emergency?
      (row.confirmed?"":action("Confirm","respond","confirm:"+row.id,"primary","btn-sm"))+
      action("Reschedule","move",row.id,"quiet","btn-sm")+action("Cancel","respond","cancel:"+row.id,"quiet","btn-sm"):"";
    return `<article class="my-visit" data-visit="${h(row.id)}">
      <div><strong>${h(dateTime(row.scheduledAt))}</strong><small>Appointment #${h(row.id)}</small></div>
      <div><strong>${h(row.doctorName)}</strong><small>${h([row.departmentName,row.room].filter(Boolean).join(" · "))}</small></div>
      <div>${chip(label,row.status==="CANCELLED"||row.status==="NO_SHOW"?"high":active(row)?"low":"neutral")}${row.emergency?chip("Emergency","high"):""}</div>
      <div class="button-group">${actions}${action("Visit slip","slip",row.id,"quiet","btn-sm")}</div>
    </article>`;
  }
  return panel("Upcoming appointments ("+upcoming.length+")","Times in "+(profile.timeZone||state.timeZone),
    upcoming.length?upcoming.map(card).join(""):'<p class="empty">No upcoming appointments for this account. '+link("Find a doctor","find","quiet","btn-sm")+'</p>')+
    panel("Appointment history ("+history.length+")","Past and cancelled visits, newest first",
      history.length?history.map(card).join(""):'<p class="empty">No past or cancelled appointments for this account.</p>');
}

async function loadPatientDashboard() {
  const profile=await request("/profile");
  const saved=state.savedVisit;
  const found=saved && profile.appointments.some(v=>String(v.id)===String(saved));
  return heading("My appointments",profile.name+" · "+profile.email,
     action("Refresh","reload")+link("Book appointment","find","primary"))+
     (saved?`<p class="hint" role="status">${found?"Saved appointment #"+h(saved)+" for "+h(profile.email)+".":"Appointment #"+h(saved)+" was submitted. Refresh before booking again."}</p>`:"")+
     patientVisits(profile)+link("My health records","records")+link("My waitlist","myqueue");
}

async function loadProfile() {
  const profile = await request("/profile");
  const details = profile.details || {};
  const rows = [
    ["Name", h(profile.name)],
    ["Email", h(profile.email)],
    ["Role", h(roles[profile.role] || profile.role)]
  ];
  if (profile.role === "PATIENT") {
    rows.push(["Gender", h(details.gender || "—")], ["Blood group (self-reported)", h(details.bloodGroup || "—")],
      ["Address", h(details.address || "—")], ["Phone", h(details.phone || "—")],
      ["Date of birth", h(details.birthDate ? dayLabel(details.birthDate) : "—")]);
  }
  if (profile.role === "DOCTOR") {
    rows.push(["Specialty", h(details.specialty || "—")], ["Department", h(details.departmentName || "—")]);
  }
  const identity = panel("Account details", "", `<div class="panel-pad profile-details">${detailPairs(rows)}</div>`);
  const timeZone = profile.timeZone || state.timeZone;
  if (profile.role === "PATIENT") {
    return heading("My profile",profile.email,link("My appointments","my-visits","primary")+action("Edit personal details","personal")) +
      patientVisits(profile) + identity + '<aside class="urgent-help"><strong>Emergency care for pregnant women</strong><p>In an emergency, call local emergency services immediately. This website cannot dispatch help.</p><a href="tel:112">Call 112 in India</a></aside>';
  }
  const scheduleLink = profile.role === "DOCTOR" ? action("Edit doctor profile","bio")+link("My schedule", "schedule", "primary") : "";
  const assignShift = admin() ? action("Add staff shift", "add-staff-shift", "", "quiet", "btn-sm") : "";
  return heading("My profile", "", scheduleLink) +
    `<div class="cols profile-layout">${identity}${panel("My shifts", "Times shown in " + timeZone,
      shiftTable(profile.shifts || [], "No upcoming shifts assigned."), assignShift)}</div>`;
}

async function loadMySchedule() {
  const date = state.scheduleDate || hospitalDay();
  const schedule = await request("/profile/schedule", { query: { date } });
  const filter = `<form class="filters schedule-filter" id="schedule-filter">
    ${inputField("date", "Schedule date", "date", schedule.date || date, true)}
    <button class="btn btn-primary" type="submit">View schedule</button></form>`;
  const visits = (schedule.appointments || []).map(row => [
    `<strong>${h(row.patientName)}</strong>`,
    h(dateTime(row.scheduledAt)),
    row.emergency ? chip("Emergency", "high") : "Routine",
    statusChip(row.status),
    action("Details", "appointment", row.id, "quiet", "btn-sm") +
      (row.status==="SHOWED"?action("Visit record","notes",row.id):"")
  ]);
  const slots = (schedule.availability || []).map(row => [
    h(dateTime(row.startsAt)),
    h(dateTime(row.endsAt)),
    row.reserved ? chip("Reserved", "medium") : "Routine",
    row.available ? chip("Available", "low") : chip("Unavailable", "neutral")
  ]);
  return heading("My schedule", dayLabel(schedule.date || date)) +
    panel("Assigned patients", "Times shown in " + state.timeZone, filter +
      table(["Patient", "Appointment time", "Visit type", "Status", "Actions"], visits, "No patients scheduled for this date.")) +
    `<div class="cols">
      ${panel("Availability", "", table(["Starts", "Ends", "Slot type", "Status"], slots, "No availability on this date."))}
      ${panel("On-call shifts", "", shiftTable(schedule.onCall || [], "No on-call shift on this date."))}
    </div>`;
}

async function loadAppointments() {
  const [page, doctors] = await Promise.all([
    request("/appointments", { query: { ...state.appointment, size: 12 } }),
    staff() ? request("/doctors") : Promise.resolve([])
  ]);
  const filters = `<form class="filters" id="appointment-filter">
    <div class="search-field"><label for="q">Search</label><input class="form-control" type="search" id="q" name="q"
      placeholder="Patient or doctor" value="${h(state.appointment.q)}"></div>
    ${inputField("date", "Date", "date", state.appointment.date)}
    ${staff() ? selectField("doctorId", "Doctor", selectOptions(doctors, "All doctors", state.appointment.doctorId)) : ""}
    ${selectField("status", "Status", selectOptions(["BOOKED", "SHOWED", "NO_SHOW", "CANCELLED"].map(id => ({ id, name: statusName(id) })), "All statuses", state.appointment.status))}
    ${selectField("risk", "Risk", selectOptions(["LOW", "MEDIUM", "HIGH", "EMERGENCY"].map(id => ({ id, name: statusName(id) })), "All levels", state.appointment.risk))}
    <button class="btn btn-primary" type="submit">Apply</button>
    ${action("Clear", "clear-appointments")}</form>`;
  return heading("Appointments", "Search, filter and review scheduled visits.", staff() ? action("Book appointment", "book", "", "primary") : "") +
    panel("Appointment list", "", filters + appointmentsTable(page.content) + pager(page));
}

async function loadPatients() {
  const patients = await request("/patients", { query: { q: state.patientSearch } });
  const filter = `<form class="filters" id="patient-filter">
    <div class="search-field"><label for="patient-search">Search</label><input class="form-control" type="search" id="patient-search"
      name="q" placeholder="Name, email or phone" value="${h(state.patientSearch)}"></div>
    <button class="btn btn-primary" type="submit">Find patients</button></form>`;
  const records = patients.map(row => [
    `<strong>${h(row.name)}</strong><small>${h(row.email || "—")}</small>`,
    h(row.phone || "—"), h(row.birthDate ? dayLabel(row.birthDate) : "—"),
    h(row.visitCount ?? 0), h(row.noShowCount ?? 0), chip(row.active ? "Active" : "Inactive", row.active ? "low" : "neutral"),
    `<div class="button-group">${action("Edit", "edit-patient", row.id, "quiet", "btn-sm")}
      ${row.active ? profileAccountAction("patient", row.id) : ""}</div>`
  ]);
  return heading("Patients", "Contact details and attendance history.", action("Add patient", "edit-patient", "", "primary")) +
    panel("Patient records", "", filter +
      table(["Name", "Phone", "Date of birth", "Visits", "No-shows", "Status", "Actions"], records, "No patients match this search."));
}

async function loadDoctors() {
  const doctors = await request("/doctors");
  const records = doctors.map(row => [
    `<strong>${h(row.name)}</strong><small>${h(row.email || "—")}</small>`,
    h(row.specialty || "—"), h(row.departmentName || "—"),
    row.obstetric ? chip("Obstetric", "low") : "—", chip(row.active ? "Active" : "Inactive", row.active ? "low" : "neutral"),
    `<div class="button-group">${admin() ? action("Edit", "edit-doctor", row.id, "quiet", "btn-sm") : ""}
      ${admin() && row.active ? profileAccountAction("doctor", row.id) : ""}</div>`
  ]);
  return heading("Doctors", "Maintain department assignments and obstetric coverage eligibility.",
    action("Add doctor", "edit-doctor", "", "primary")) +
    panel("Doctor directory", "", table(["Name", "Specialty", "Department", "Coverage", "Status", "Actions"], records));
}

async function loadReceptionists() {
  const staffAccounts = await request("/profile/staff");
  const rows = staffAccounts.filter(account => account.role === "RECEPTIONIST").map(account => [h(account.name)]);
  const label = state.setupDelivery === "staff-link" ? "Generate setup link" : "Invite receptionist";
  const invite = state.demo ? "" : action(label, "invite-receptionist", "", "primary");
  return heading("Receptionists", "", invite) +
    panel("Receptionist accounts", "", table(["Name"], rows, "No receptionists have activated their accounts yet."));
}

async function loadDepartments() {
  const [departments, doctors] = await Promise.all([request("/departments"), request("/doctors")]);
  const canManageDepartments = admin();
  const reopenDepartmentId = state.reopenDepartmentId;
  state.reopenDepartmentId = null;
  const records = departments.map(department => {
    const assignedDoctors = doctors.filter(doctor => same(doctor.departmentId, department.id));
    const doctorList = assignedDoctors.length
      ? `<ul>${assignedDoctors.map(doctor => `<li><strong>${h(doctor.name)}</strong>
          <small>${h(doctor.specialty)}${doctor.active ? "" : " · Inactive"}</small></li>`).join("")}</ul>`
      : '<p class="muted">No doctors assigned.</p>';
    const addDoctor = department.active
      ? action("Add doctor", "add-department-doctor", department.id, "quiet", "btn-sm department-add-doctor")
      : "";
    const record = [
      `<details class="department-roster"${same(department.id, reopenDepartmentId) ? " open" : ""}>
        <summary>${h(department.name)}</summary>${doctorList}${addDoctor}
      </details>`,
      chip(department.active ? "Active" : "Inactive", department.active ? "low" : "neutral")
    ];
    if (canManageDepartments) record.push(action("Edit", "edit-department", department.id, "quiet", "btn-sm"));
    return record;
  });
  const columns = canManageDepartments ? ["Department", "Status", "Actions"] : ["Department", "Status"];
  return heading("Departments", "", staff() ? action("Add department", "edit-department", "", "primary") : "") +
    panel("Department list", "Open a department to view or add doctors.", table(columns, records));
}

async function loadSlots() {
  const date = state.slots.date || hospitalDay();
  const [slots, doctors] = await Promise.all([
    request("/slots", { query: { date, doctorId: state.slots.doctorId } }),
    staff() ? request("/doctors") : Promise.resolve([])
  ]);
  const filters = `<form class="filters" id="slot-filter">
    ${inputField("date", "Date", "date", date, true)}
    ${staff() ? selectField("doctorId", "Doctor", selectOptions(doctors, "All doctors", state.slots.doctorId)) : ""}
    <button class="btn btn-primary" type="submit">Apply</button></form>`;
  const records = slots.map(row => [
    `<strong>${h(row.doctorName)}</strong>`, h(dateTime(row.startsAt)), h(dateTime(row.endsAt)),
    chip(row.reserved ? "Emergency" : "Standard", row.reserved ? "high" : ""),
    chip(!row.active ? "Inactive" : row.available ? "Available" : "Unavailable", row.active && row.available ? "low" : "neutral"),
    ...(admin() ? [row.active && row.available ? action("Remove", "remove-slot", row.id, "quiet", "btn-sm") : "—"] : [])
  ]);
  return heading("Availability", "View doctors’ slots and emergency reservations.", admin() ? action("Add slot", "add-slot", "", "primary") : "") +
    panel("Doctor slots", "", filters + table(["Doctor", "Starts", "Ends", "Type", "Availability", ...(admin() ? ["Actions"] : [])],
      records, "No slots are scheduled for this date."));
}

async function loadWaitlist() {
  const entries = await request("/waitlist");
  const records = entries.map(row => [
    `<strong>${h(row.patientName)}</strong>`, h(row.doctorName), h(dateTime(row.createdAt)),
    statusChip(row.status), row.offeredAt ? h(dateTime(row.offeredAt)) : "—",
    row.status === "OFFERED" ? `<div class="button-group">${action("Accept", "accept-offer", row.id, "primary", "btn-sm")}
    ${action("Decline", "decline-offer", row.id, "quiet", "btn-sm")}</div>` : "—"
  ]);
  return heading("Waitlist", "Review and record responses to appointment offers.",
    action("Add to waitlist", "add-waitlist", "", "primary")) +
    panel("Waiting patients", "When a slot opens, it is offered to the next waiting patient.",
      table(["Patient", "Doctor", "Added", "Status", "Offered", "Actions"], records));
}

function gapList(gaps) {
  return `<ul class="mb-0">${gaps.map(gap => `<li>${h(dateTime(gap.startsAt))} to ${h(dateTime(gap.endsAt))}</li>`).join("")}</ul>`;
}

async function loadRoster() {
  const date = state.roster.date || hospitalDay();
  const [shifts, gaps] = await Promise.all([
    request("/on-call", { query: { date } }), request("/on-call/gaps", { query: { date } })
  ]);
  const filter = `<form class="filters" id="roster-filter">${inputField("date", "Date", "date", date, true)}
    <button class="btn btn-primary" type="submit">Apply</button></form>`;
  return heading("On-call roster", "Schedule continuous obstetric coverage.", action("Add shift", "add-shift", "", "primary")) +
    panel("Coverage gaps", "", `<div class="panel-pad">${gaps.length ? gapList(gaps) :
      "<p class='mb-0'>The roster covers the full selected day.</p>"}</div>`) +
    panel("Obstetric shifts", "", filter + table(["Doctor", "Starts", "Ends", "Actions"], shifts.map(row => [
      `<strong>${h(row.doctorName)}</strong>`, h(dateTime(row.startsAt)), h(dateTime(row.endsAt)),
      action("Remove", "remove-shift", row.id, "quiet", "btn-sm")
    ]), "No on-call shifts are scheduled for this date."));
}

let emergencyPage = 0;
async function loadEmergency() {
  const status = await request("/emergency/status");
  const date = status.now.slice(0,10);
  const [appointments, shifts, gaps, slots] = await Promise.all([
    request("/appointments", { query: { date, risk: "EMERGENCY", page: emergencyPage } }),
    ...["/on-call", "/on-call/gaps", "/slots"].map(path => request(path, {query:{date}}))
  ]);
  const current = shifts.filter(s => s.startsAt <= status.now && s.endsAt > status.now);
  const reserved = slots.filter(s => s.active && s.reserved);
  const upcoming = reserved.filter(s => s.available);
  const controls = action("Refresh", "reload") + (current.length ?
    action("Record emergency visit", "add-emergency", "", "primary") : "");
  return heading("Emergency care for pregnant women", "Roster as of " + dateTime(status.now) + " · " + state.timeZone, controls) +
    (state.demo ? '<p class="hint hint-urgent">Demo only. Recording a visit does not contact a doctor or dispatch an ambulance.</p>' : "") +
    (current.length ? panel("On call now", "Use a protected slot first. If none qualifies, the visit goes directly to the on-call doctor as overflow.",
      shiftTable(current, "")) : '<p role="alert" class="hint hint-urgent">No obstetric doctor is on call. Contact the emergency department immediately. Do not wait for a booking.</p>') +
    stats([["On call now",current.length],["Future slots open / reserved today",upcoming.length+" / "+reserved.length],["Emergency records today",appointments.totalElements]]) +
    panel("Today's emergency visits", "Overflow visits do not need a free appointment slot.",
      appointmentsTable(appointments.content) + pager(appointments).replaceAll('data-action="page"', 'data-action="emergency-page"')) +
    panel("24-hour coverage", "Today's obstetric roster",
      (gaps.length ? gapList(gaps) : '<p class="panel-pad">All hours covered today.</p>') + shiftTable(shifts,"No shifts today."),
      admin() ? link("Manage roster","roster") : "") +
    panel("Protected appointments", "1 in " + status.interval + " obstetric slots reserved. Routine bookings cannot use these slots.",
      table(["Doctor","Starts","Ends","Status"],reserved.map(s => [h(s.doctorName),h(dateTime(s.startsAt)),h(dateTime(s.endsAt)),
      s.endsAt <= status.now ? "Ended" : s.startsAt <= status.now ? "Started" : s.available ? "Open" : "Unavailable"]), "No protected slots today."));
}

async function exportReport(id) {
  const [format,from,to] = id.split(":");
  const file = await request("/analytics/report/"+format, {query:{from,to}, binary:true});
  const anchor = document.createElement("a");
  anchor.href = URL.createObjectURL(file);
  anchor.download = "attendance-"+from+"-"+to+"."+format;
  anchor.click();
  setTimeout(() => URL.revokeObjectURL(anchor.href), 30000);
}

function ratesTable(rows, label) {
  return table([label, "Showed", "No-show", "Rate"], rows.map(row => [
    h(row.label), h(row.showed), h(row.noShows), h(percent(row.noShowRate, 1))
  ]), "No completed visits in this period.");
}

function chartArea(id, description, empty = false) {
  return `<div class="chart-box">${empty ? "<p>No completed visits in this period.</p>" :
    `<canvas id="${id}" role="img" aria-label="${h(description)}"><p>${h(description)}</p></canvas>`}</div>`;
}

function modelPanel(model) {
  const weights = Object.entries(model.weights || {}).map(([key, value]) => [
    h(key.replaceAll("_", " ").replace(/([a-z])([A-Z])/g, "$1 $2")), h(Number.isFinite(Number(value)) ? Number(value).toFixed(3) : "—")
  ]);
  if (model.intercept != null) weights.push(["Intercept", h(Number(model.intercept).toFixed(3))]);
  const details = model.trained ? stats([
    ["Precision", percent(model.precision == null ? null : model.precision * 100, 1)],
    ["Recall", percent(model.recall == null ? null : model.recall * 100, 1)],
    ["Accuracy", percent(model.accuracy == null ? null : model.accuracy * 100, 1)]
  ]) + `<p class="text-small mb-0">Trained ${h(dateTime(model.trainedAt))} · ${h(model.trainCount)} training samples · ${h(model.testCount)} held-out samples</p>` :
    `<p class="mb-0">Rule-based scoring is active. ${h(model.sampleCount ?? 0)} labeled samples available for training.</p>`;
  return panel("No-show model", "Evaluation uses held-out appointment outcomes.",
    `<div class="panel-pad">${details}</div>` + (model.trained ? table(["Feature", "Learned weight"], weights) : ""),
    action("Train now", "retrain", "", "quiet", "btn-sm"));
}

function mountAnalyticsCharts(data) {
  const trend = byId("trend-chart");
  const weekday = byId("weekday-chart");
  if (!window.Chart) {
    [trend, weekday].filter(Boolean).forEach(canvas => {
      const message = document.createElement("p");
      message.textContent = "Chart unavailable. The values are listed below.";
      canvas.replaceWith(message);
    });
    return;
  }
  const y = { beginAtZero: true, suggestedMax: 25, max: 100, ticks: { callback: value => value + "%" }, grid: { color: "#e8eee8" } };
  const x = { grid: { display: false }, ticks: { maxTicksLimit: 8 } };
  if (trend) state.charts.push(new window.Chart(trend, {
    type: "line",
    data: { labels: data.trend.map(row => dayLabel(row.label)), datasets: [
      { label: "Actual", data: data.trend.map(row => row.observedNoShowRateAmongPredictions), borderColor: "#21664e", backgroundColor: "#21664e", tension: .28, spanGaps: true },
      { label: "Predicted", data: data.trend.map(row => row.predictedNoShowRate), borderColor: "#8e570d", backgroundColor: "#8e570d", borderDash: [5, 4], tension: .28, spanGaps: true }
    ] },
    options: { responsive: true, maintainAspectRatio: false, plugins: { legend: { position: "bottom" } }, scales: { x, y } }
  }));
  if (weekday) state.charts.push(new window.Chart(weekday, {
    type: "bar",
    data: { labels: data.byWeekday.map(row => row.label), datasets: [
      { label: "No-show rate", data: data.byWeekday.map(row => row.noShowRate), backgroundColor: "#357c63", borderRadius: 5, maxBarThickness: 37 }
    ] },
    options: { responsive: true, maintainAspectRatio: false, plugins: { legend: { display: false } },
      scales: { x: { ...x, ticks: { maxTicksLimit: 7 } }, y } }
  }));
}

function activityBars(rows, key, label) {
  if (!rows.length) return '<p class="empty">No appointments in this period. Try a wider date range.</p>';
  const maximum = Math.max(1, ...rows.map(row => Number(row[key]) || 0));
  return `<div class="activity-bars" aria-label="${h(label)}">${rows.map(row => {
    const value = Number(row[key]) || 0;
    return `<div class="activity-bar"><span>${h(row.label)}</span>
      <progress value="${value}" max="${maximum}" aria-label="${h(row.label)}: ${value}"></progress>
      <strong>${value}</strong></div>`;
  }).join("")}</div>`;
}

function activityPanel(activity) {
  if (!activity) return "";
  const totals = activity.totals;
  const status = [
    { label: "Booked", total: totals.booked }, { label: "Attended", total: totals.showed },
    { label: "No-show", total: totals.noShows }, { label: "Cancelled", total: totals.cancelled }
  ];
  const days = activity.byDay.map(row => ({ ...row, label: dayLabel(row.label) }));
  const departments = [...activity.byDepartment].sort((a, b) => b.total - a.total);
  const doctors = [...activity.byDoctor].sort((a, b) => b.total - a.total);
  return stats([["Total appointments", totals.total], ["Booked", totals.booked],
    ["Attended", totals.showed], ["No-shows", totals.noShows], ["Cancelled", totals.cancelled],
    ["Waitlist requests", activity.waitlistRequests], ["Emergency appointments", totals.emergencies]]) +
    '<div class="cols">' +
    panel("Appointment status", "All appointments scheduled in the reporting period.", activityBars(status, "total", "Appointments by status")) +
    panel("Appointments by department", "Scheduled visits, including cancellations.", activityBars(departments, "total", "Appointments by department")) +
    panel("Daily appointment volume", "Days with scheduled appointments in the selected period.", activityBars(days, "total", "Daily appointments")) +
    panel("Appointments by doctor", "Scheduled visits, including cancellations.", activityBars(doctors, "total", "Appointments by doctor")) + '</div>';
}

async function loadAnalytics() {
  const data = await request("/analytics", { query: state.analytics });
  const dateFilter = `<form class="filters" id="analytics-filter">
    ${inputField("from", "From", "date", data.from, true)}
    ${inputField("to", "Through", "date", data.to, true)}
    <button class="btn btn-primary" type="submit">Apply</button></form>`;
  const trendRows = data.trend.map(row => [
    h(dayLabel(row.label)), h(percent(row.observedNoShowRateAmongPredictions, 1)), h(percent(row.predictedNoShowRate, 1)),
    h(row.predictionCount)
  ]);
  return {
    html: heading("Analytics", "Monitor appointments, waitlist requests and recorded outcomes." +
      (state.demo ? " Demo results use synthetic appointments." : "")) +
      panel("Reporting period", "", dateFilter,
        action("Download PDF","export","pdf:"+data.from+":"+data.to) +
        action("Download Excel","export","xlsx:"+data.from+":"+data.to)) +
      activityPanel(data.activity) +
      '<div class="cols">' +
      panel("Predicted vs. actual", "Daily no-show rate among visits with predictions",
        chartArea("trend-chart", "Line chart of predicted and actual daily no-show rates", !data.trend.some(row => row.predictionCount > 0)) +
        `<details class="chart-data"><summary>View chart data</summary>${table(["Date", "Actual", "Predicted", "Predictions"],
          trendRows, "No outcomes or predictions found.")}</details>`) +
      panel("No-shows by weekday", "Completed visits", chartArea("weekday-chart", "Bar chart of no-show rates by weekday",
        !data.byWeekday.some(row => row.noShowRate != null)) +
        `<details class="chart-data"><summary>View chart data</summary>${ratesTable(data.byWeekday, "Weekday")}</details>`) + "</div>" +
      '<div class="cols">' + panel("By doctor", "", ratesTable(data.byDoctor, "Doctor")) +
      panel("By department", "", ratesTable(data.byDepartment, "Department")) + "</div>" + modelPanel(data.model),
    after: () => mountAnalyticsCharts(data)
  };
}

function emailResponseLink(label, value) {
  if (!value) return "";
  try {
    const url = new URL(value, location.origin);
    if (!["https:", "http:"].includes(url.protocol)) return "";
    return `<a class="btn btn-quiet btn-sm" href="${h(url.href)}" target="_blank" rel="noopener noreferrer">${h(label)}</a>`;
  } catch (_) { return ""; }
}

async function loadReminders() {
  const mail = state.demoMail ? await request("/reminders/demo") : [];
  const details = mail.map(row => `<details><summary><strong>${h(row.subject)}</strong> · ${h(row.recipient)}
    <span class="text-small">${h(dateTime(row.sentAt))}</span></summary><p class="detail-area">${h(row.text)}</p>
    <div class="button-group">${emailResponseLink("Open confirmation", row.confirmUrl)}${emailResponseLink("Open cancellation", row.cancelUrl)}</div></details>`);
  return heading("Reminders", state.doctorMailLive?"Doctor booking emails enabled. Sample addresses stay in preview.":"Doctor email preview only. Start with Gmail to enable delivery.", action("Run reminder job", "run-reminders", "", "primary")) +
    panel("Reminder schedule", "", '<div class="panel-pad"><p class="mb-0">The default schedule runs daily at 09:00 hospital time. The job skips emails already delivered for the current booking.</p></div>') +
    (state.demoMail ? panel("Demo outbox", "Captured email from the local demonstration transport.",
      details.length ? `<div class="panel-pad mail-list">${details.join("")}</div>` : '<p class="empty">No emails have been captured yet.</p>') : "");
}

const pageLoaders = {
  overview: loadOverview,
  "my-visits": loadPatientDashboard,
  profile: loadProfile,
  find: findDoctor, myqueue: myQueue, records: myRecords,
  "doctor-queue": doctorQueue,
  schedule: loadMySchedule,
  appointments: loadAppointments,
  patients: loadPatients,
  doctors: loadDoctors,
  receptionists: loadReceptionists,
  departments: loadDepartments,
  slots: loadSlots,
  waitlist: loadWaitlist,
  roster: loadRoster,
  emergency: loadEmergency,
  analytics: loadAnalytics,
  reminders: loadReminders
};

const dialogBody = byId("modal-body");
let dialogRequest = 0;

function openDialog(title, body) {
  byId("modal-title").textContent = title;
  dialogBody.innerHTML = body;
  if (!modal.open) modal.showModal();
}

function modalError(error) {
  const message = dialogBody.querySelector(".form-message") || document.createElement("p");
  message.className = "form-message";
  message.setAttribute("role", "alert");
  if (!message.isConnected) dialogBody.prepend(message);
  setMessage(message, error.message);
}

function beginDialog(title) {
  openDialog(title, '<p class="muted mb-0" role="status">Loading…</p>');
  return ++dialogRequest;
}

function activeDialog(number) {
  return modal.open && number === dialogRequest && session != null;
}

function showModalForm(title, fields, submitLabel, submit, options = {}) {
  openDialog(title, `<form id="dialog-form">${options.intro || ""}<div class="form-grid">${fields}</div>
    ${options.note || ""}<p class="form-message" role="alert" hidden></p><div class="dialog-actions">
    ${options.secondary || ""}${action("Close", "close")}
    <button class="btn btn-${options.danger ? "danger" : "primary"}" type="submit">${h(submitLabel)}</button></div></form>`);
  const form = byId("dialog-form");
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const button = form.querySelector("[type=submit]");
    if (button.disabled) return;
    button.disabled = true;
    setMessage(form.querySelector(".form-message"), "");
    try {
      const data = await submit(fieldsFrom(form), form);
      if (options.result) {
        if (modal.open && form.isConnected && session) options.result(data);
        return;
      }
      if (modal.open && form.isConnected) modal.close();
      notify(options.success || "Changes saved.");
      if (!options.redirect) await showRoute();
      if (options.after && session) await options.after(data);
    } catch (error) {
      if (form.isConnected && modal.open) modalError(error);
      else notify(error.message);
    } finally {
      button.disabled = false;
    }
  });
  return form;
}

function confirmAction(title, prompt, label, submit, success, danger = true) {
  showModalForm(title, "", label, submit, { intro: `<p>${h(prompt)}</p>`, danger, success });
}

function detailPairs(pairs) {
  return `<dl class="detail-list">${pairs.map(([label, value]) => `<dt>${h(label)}</dt><dd>${value}</dd>`).join("")}</dl>`;
}

async function openAppointment(id) {
  const intent = beginDialog("Appointment details");
  try {
    const row = await request("/appointments/" + id);
    if (!activeDialog(intent)) return;
    const started = String(row.scheduledAt).slice(0, 16) <= localNow().slice(0, 16);
    const attendanceDay = String(row.scheduledAt).slice(0, 10) <= hospitalDay();
    const editable = !row.emergency && !started;
    const actions = staff() && row.status === "BOOKED" ? [
      editable ? action("Reschedule", "reschedule", id) : "",
      attendanceDay ? action("Mark showed", "showed", id) : "",
      started ? action("Mark no-show", "no-show", id) : "",
      editable ? action("Cancel visit", "cancel-visit", id, "danger") : ""
    ].join("") : "";
    openDialog("Appointment details", detailPairs([
      ["Patient", h(row.patientName)],
      ["Doctor", h(row.doctorName) + (row.departmentName ? " · " + h(row.departmentName) : "")],
      ["Scheduled", h(dateTime(row.scheduledAt))],
      ["Status", statusChip(row.status)],
      ["Risk", riskChip(row)],
      ...(row.emergency ? [] : [
        ["Rule score", row.ruleScore == null ? "—" : h(row.ruleScore + " / 100")],
        ["Model probability", h(percent(row.predictedProbability == null ? null : row.predictedProbability * 100, 1))],
        ["Reminder", row.reminderSent ? "Sent" : "Pending"],
        ["Patient response", row.confirmed ? "Confirmed" : "Awaiting confirmation"]
      ])
    ]) + (row.emergency ? "" : `<h3 class="h6">Risk factors</h3><p class="detail-area">${h(row.riskDetails || "No risk factors recorded.")}</p>
      <div class="button-group">${action("Explain score", "explanation", id, "quiet", "btn-sm")}</div>
      <div id="risk-explanation" class="detail-area mt-2" aria-live="polite"></div>`) +
      `<div class="dialog-actions">${action("Audit history", "audit", id)}${actions}${session.role==="DOCTOR"&&row.status==="SHOWED"?action("Visit record","notes",id,"primary"):""}</div>`);
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

async function getExplanation(id, button) {
  const target = byId("risk-explanation");
  button.disabled = true;
  target.textContent = "Generating explanation…";
  try {
    const explanation = await request("/appointments/" + id + "/explanation");
    target.textContent = explanation.text + (explanation.source === "SPRING_AI" ? " (Spring AI)" : " (Template)");
  } catch (error) {
    target.textContent = error.message;
  } finally {
    button.disabled = false;
  }
}

async function openAudit(id) {
  const intent = beginDialog("Appointment audit");
  try {
    const history = await request("/appointments/" + id + "/audit");
    if (!activeDialog(intent)) return;
    openDialog("Appointment audit", history.length ? `<ul class="audit-list">${history.map(row =>
      `<li><strong>${h(statusName(row.action))}</strong><small>${h(dateTime(row.createdAt))} · ${h(row.actor)}</small>
      ${row.details ? `<span>${h(row.details)}</span>` : ""}</li>`).join("")}</ul>` : "<p>No audit entries are available.</p>");
    dialogBody.insertAdjacentHTML("beforeend", `<div class="dialog-actions">${action("Back to appointment", "appointment", id)}</div>`);
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

const activeOnly = rows => rows.filter(row => row.active !== false);

async function openBooking(appointmentId = "") {
  const reschedule = Boolean(appointmentId);
  const title = reschedule ? "Reschedule appointment" : "Book appointment";
  const intent = beginDialog(title);
  try {
    const [doctors, patients, appointment] = await Promise.all([
      request("/doctors"),
      reschedule ? Promise.resolve([]) : request("/patients"),
      reschedule ? request("/appointments/" + appointmentId) : Promise.resolve(null)
    ]);
    if (!activeDialog(intent)) return;
    const fields = (reschedule ? "" : selectField("patientId", "Patient", selectOptions(activeOnly(patients), "Choose a patient", "",
      patient => patient.name + (patient.email ? " · " + patient.email : "")), true)) +
      selectField("doctorId", "Doctor", selectOptions(activeOnly(doctors), "Choose a doctor", appointment?.doctorId,
        doctor => doctor.name + (doctor.departmentName ? " · " + doctor.departmentName : "")), true) +
      inputField("date", "Visit date", "date", appointment?.scheduledAt?.slice(0, 10) || hospitalDay(), true,
        `min="${h(hospitalDay())}"`) +
      selectField("slotId", "Available time", '<option value="">Choose a doctor and date</option>', true);
    const form = showModalForm(title, fields, reschedule ? "Save new time" : "Book appointment", values => {
      if (reschedule) return request("/appointments/" + appointmentId + "/reschedule", {
        method: "PATCH", body: { slotId: Number(values.slotId) }
      });
      return request("/appointments", { method: "POST", body: { patientId: Number(values.patientId), slotId: Number(values.slotId) } });
    }, { success: reschedule ? "Appointment rescheduled." : "Appointment booked.", after: row => openAppointment(row.id) });

    const [day, doctor, slot] = ["date", "doctorId", "slotId"].map(name => form.elements.namedItem(name));
    let lastRequest = 0;
    const refresh = async () => {
      const subrequest = ++lastRequest;
      slot.innerHTML = '<option value="">Choose a doctor and date</option>';
      if (!day.value || !doctor.value) return;
      slot.innerHTML = '<option value="">Loading available times…</option>';
      try {
        const rows = await request("/slots", { query: { doctorId: doctor.value, date: day.value } });
        if (subrequest !== lastRequest) return;
        const now = localNow();
        const standard = rows.filter(row => row.active && row.available && !row.reserved && String(row.startsAt).slice(0, 16) > now.slice(0, 16));
        slot.innerHTML = selectOptions(standard, standard.length ? "Choose a time" : "No standard slots are available", "",
          row => String(row.startsAt).slice(11, 16) + "–" + String(row.endsAt).slice(11, 16));
      } catch (error) {
        if (subrequest === lastRequest) {
          slot.innerHTML = '<option value="">Availability unavailable</option>';
          modalError(error);
        }
      }
    };
    day.addEventListener("change", refresh);
    doctor.addEventListener("change", refresh);
    await refresh();
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

function localNow() {
  const parts = Object.fromEntries(new Intl.DateTimeFormat("en-GB", {
    timeZone: state.timeZone, hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23"
  }).formatToParts(new Date()).map(({ type, value }) => [type, value]));
  return hospitalDay() + "T" + parts.hour + ":" + parts.minute + ":" + parts.second;
}

function checkbox(name, label, checked) {
  return `<label class="check-label"><input type="checkbox" name="${h(name)}"${checked ? " checked" : ""}> ${h(label)}</label>`;
}

const recordForms = {
  patient: {
    path: "/patients",
    fields: row => inputField("name", "Full name", "text", row.name, true, 'maxlength="100"') +
      inputField("email", "Email", "email", row.email, true, 'maxlength="254"') +
      inputField("phone", "Phone", "tel", row.phone, true, 'maxlength="40"') +
      inputField("birthDate", "Date of birth", "date", row.birthDate, true, `max="${h(hospitalDay())}"`)
  },
  doctor: {
    path: "/doctors",
    fields: (row, departments, department) => inputField("name", "Name", "text", row.name, true, 'maxlength="100"') +
      inputField("email", "Email", "email", row.email, true, 'maxlength="254"') +
      (admin() ? inputField("birthDate","Date of birth (admin only)","date",row.birthDate || "") +
        inputField("phone","Phone (admin only)","tel",row.phone || "",false,'maxlength="40"') : "") +
      inputField("specialty", "Specialty", "text", row.specialty, true, 'maxlength="100"') +
      (department ? inputField("departmentId", "Department", "text", department.name, false, "readonly") :
        selectField("departmentId", "Department", selectOptions(departments, "Choose a department", row.departmentId), true)) +
      checkbox("obstetric", "Eligible for obstetric coverage", row.obstetric)
  },
  department: {
    path: "/departments",
    fields: row => inputField("name", "Department name", "text", row.name, true, 'maxlength="100"')
  }
};

async function editRecord(type, id, departmentId) {
  const title = (id ? "Edit " : "Add ") + type;
  const options = recordForms[type];
  const intent = beginDialog(title);
  try {
    const [row, departments] = await Promise.all([
      id ? request(options.path + "/" + id) : Promise.resolve({}),
      type === "doctor" ? request("/departments") : Promise.resolve([])
    ]);
    if (!activeDialog(intent)) return;
    const department = departmentId ? departments.find(item => item.active && same(item.id, departmentId)) : null;
    if (departmentId && !department) throw new Error("Choose an active department.");
    const departmentOptions = departments.filter(item => item.active || same(item.id, row.departmentId));
    const newMember = (type === "patient" || type === "doctor") && !id;
    const passwordField = newMember ? inputField("password", "Temporary " + type + " password", "password", "", true,
      'autocomplete="new-password" minlength="12" maxlength="72"') +
      '<div class="button-group"><button class="btn btn-quiet" type="button" id="generate-member-password">Generate password</button>' +
      '<button class="btn btn-quiet" type="button" id="show-member-password">Show password</button></div>' +
      '<p class="text-small">The account owner must choose a new password at first sign-in.</p>' : "";
    const departmentField = type === "doctor" && !id && !department && staff() ?
      `<details class="chart-data"><summary>Add a new department</summary><div class="form-grid">
        <div><label for="new-department-name">Department name</label>
        <input class="form-control" id="new-department-name" maxlength="100"></div>
        <button class="btn btn-quiet" type="button" id="create-department-inline">Create department</button>
        <p class="form-message" id="department-message" role="status" hidden></p></div></details>` : "";
    const fields = options.fields(row, departmentOptions, department) + departmentField + passwordField;
    let createdPassword = "";
    const form = showModalForm(title, fields, id ? "Save changes" : "Create " + type, async values => {
      if (newMember) createdPassword = values.password;
      for (const key of ["email", "phone"]) if (values[key] === "") values[key] = null;
      if (department) values.departmentId = department.id;
      else if (values.departmentId) values.departmentId = Number(values.departmentId);
      if (type === "doctor") values.obstetric = Boolean(values.obstetric);
      const saved = await request(options.path + (id ? "/" + id : ""), { method: id ? "PUT" : "POST", body: values });
      if (department) state.reopenDepartmentId = department.id;
      return saved;
    }, { secondary: admin() && id && row.active ? action("Deactivate", "delete-record", type + ":" + id, "danger") : "",
      after: newMember ? saved => showMemberCredentials(type, saved.email, createdPassword) : undefined });
    const addDepartment = form.querySelector("#create-department-inline");
    if (addDepartment) {
      const name = form.querySelector("#new-department-name");
      const message = form.querySelector("#department-message");
      name.addEventListener("keydown", event => {
        if (event.key === "Enter") { event.preventDefault(); addDepartment.click(); }
      });
      addDepartment.addEventListener("click", async () => {
        if (!name.value.trim()) { setMessage(message, "Enter a department name."); return; }
        addDepartment.disabled = true;
        const submit = form.querySelector('[type="submit"]');
        submit.disabled = true;
        try {
          const saved = await request("/departments", { method: "POST", body: { name: name.value.trim() } });
          departmentOptions.push(saved);
          const select = form.elements.namedItem("departmentId");
          select.innerHTML = selectOptions(departmentOptions, "Choose a department", saved.id);
          name.value = "";
          setMessage(message, "Department created and selected.");
        } catch (error) { setMessage(message, error.message); }
        finally { addDepartment.disabled = false; submit.disabled = false; }
      });
    }
    if (newMember) {
      const password = form.elements.namedItem("password");
      const generate = () => {
        const bytes = crypto.getRandomValues(new Uint8Array(24));
        password.value = Array.from(bytes, byte => byte.toString(16).padStart(2, "0")).join("");
      };
      generate();
      form.querySelector("#generate-member-password").addEventListener("click", generate);
      const show = form.querySelector("#show-member-password");
      show.addEventListener("click", () => {
        password.type = password.type === "password" ? "text" : "password";
        show.textContent = password.type === "password" ? "Show password" : "Hide password";
      });
    }
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

function showMemberCredentials(type, email, password) {
  openDialog((type === "doctor" ? "Doctor" : "Patient") + " account created", `<p>Share these temporary sign-in details privately with the account owner. They must change the password on first sign-in.</p>
    <div class="form-grid">
    ${inputField("createdEmail", "Email", "text", "", false, "readonly")}
    ${inputField("createdPassword", "Temporary password", "text", "", false, 'readonly autocomplete="off"')}
    </div><div class="dialog-actions"><button type="button" class="btn btn-primary" id="finish-credentials">Done</button></div>`);
  dialogBody.querySelector('[name="createdEmail"]').value = email;
  dialogBody.querySelector('[name="createdPassword"]').value = password;
  byId("finish-credentials").addEventListener("click", () => modal.close());
}

function morning(date, time) { return date + "T" + time; }

function setupActionLabel() {
  return state.setupDelivery === "staff-link" ? "Generate setup link" : "Send setup email";
}

function profileAccountAction(type, id) {
  const label = state.demo ? "Enable account" : setupActionLabel();
  return action(label, "enable-" + type + "-account", id, "quiet", "btn-sm");
}

function enableProfileAccount(type, id) {
  if (!state.demo) return sendProfileInvitation(type, id);
  const password = inputField("password", "Initial password", "password", "", true,
    'autocomplete="new-password" minlength="12" maxlength="72"');
  showModalForm("Enable " + type + " account", password, "Enable account", values =>
    request(recordForms[type].path + "/" + id + "/account", { method: "POST", body: { password: values.password } }), {
      intro: '<p class="muted">This account uses the email on the record. Set an initial password with at least 12 characters.</p>',
      success: "Profile account enabled."
    });
}

async function sendProfileInvitation(type, id) {
  const title = "Set up " + type + " account";
  const path = recordForms[type].path + "/" + id;
  const intent = beginDialog(title);
  try {
    const row = await request(path);
    if (!activeDialog(intent)) return;
    if (!row.email) throw new Error("Add an email to this record before setting up the account.");
    const prompt = state.setupDelivery === "staff-link" ? "Generate a password setup link for " : "Send a password setup link to ";
    showSetupForm(title, "", () => request(path + "/invitation", { method: "POST" }), `<p>${h(prompt + row.email + "?")}</p>`);
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

function inviteReceptionist() {
  const fields = inputField("name", "Full name", "text", "", true, 'maxlength="100"') +
    inputField("email", "Email", "email", "", true, 'maxlength="254"');
  showSetupForm("Set up receptionist account", fields, values =>
    request("/staff/invitation", { method: "POST", body: values }));
}

function showSetupForm(title, fields, submit, intro = "") {
  const options = state.setupDelivery === "staff-link"
    ? { result: showSetupResult } : { success: "Setup email sent." };
  showModalForm(title, fields, setupActionLabel(), submit, { intro, ...options });
}

function showSetupResult(result) {
  if (typeof result?.setupUrl !== "string" || !result.setupUrl) throw new Error("The server did not return a setup link.");
  openDialog("One-time setup link", `<p>Confirm the member’s identity before sharing this link privately with <strong>${h(result.email)}</strong>.</p>
    <p class="muted" id="setup-link-expiry">Expires ${h(dateTime(result.expiresAt))} (${h(state.timeZone)}). This link can be used once.</p>
    <label for="created-setup-url">Setup link</label>
    <input class="form-control" id="created-setup-url" type="text" spellcheck="false" autocomplete="off"
      aria-describedby="setup-link-expiry" readonly>
    <p class="muted setup-link-status" id="setup-link-status" role="status" hidden></p>
    <div class="dialog-actions">${action("Close", "close")}
      <button class="btn btn-primary" id="copy-setup-link" type="button">Copy setup link</button></div>`);
  const field = byId("created-setup-url");
  field.value = result.setupUrl;
  field.focus();
  byId("copy-setup-link").addEventListener("click", async () => {
    const status = byId("setup-link-status");
    try {
      await navigator.clipboard.writeText(field.value);
      if (field.isConnected && modal.open) setMessage(status, "Setup link copied.");
    } catch (_) {
      if (!field.isConnected || !modal.open) return;
      field.focus();
      field.select();
      setMessage(status, "Link selected. Use your device’s copy command.");
    }
  });
}

async function openStaffShift() {
  const title = "Add staff shift";
  const intent = beginDialog(title);
  try {
    const accounts = await request("/profile/staff");
    if (!activeDialog(intent)) return;
    const members = selectOptions(accounts, "Choose a staff member", "",
      account => account.name + " (" + (roles[account.role] || account.role) + ")");
    const fields = selectField("staffId", "Staff member", members, true) +
      inputField("startsAt", "Starts", "datetime-local", "", true) +
      inputField("endsAt", "Ends", "datetime-local", "", true);
    showModalForm(title, fields, "Assign shift", values => {
      if (values.startsAt >= values.endsAt) throw new Error("The end time must follow the start time.");
      return request("/profile/shifts", { method: "POST", body: {
        staffId: Number(values.staffId), startsAt: values.startsAt, endsAt: values.endsAt
      } });
    }, { success: "Shift assigned." });
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

async function openAvailability(isShift) {
  const title = isShift ? "Add on-call shift" : "Add availability slot";
  const intent = beginDialog(title);
  try {
    const doctors = activeOnly(await request("/doctors")).filter(row => !isShift || row.obstetric);
    if (!activeDialog(intent)) return;
    const date = (isShift ? state.roster.date : state.slots.date) || hospitalDay();
    const fields = selectField("doctorId", "Doctor", selectOptions(doctors, "Choose a doctor", isShift ? "" : state.slots.doctorId), true) +
      inputField("startsAt", "Starts", "datetime-local", morning(date, isShift ? "00:00" : "09:00"), true) +
      inputField("endsAt", "Ends", "datetime-local", morning(date, isShift ? "08:00" : "09:30"), true);
    showModalForm(title, fields, "Add " + (isShift ? "shift" : "slot"), values => {
      if (values.startsAt >= values.endsAt) throw new Error("The end time must be after the start time.");
      return request(isShift ? "/on-call" : "/slots", { method: "POST",
        body: { doctorId: Number(values.doctorId), startsAt: values.startsAt, endsAt: values.endsAt } });
    }, { success: isShift ? "On-call shift added." : "Availability slot added." });
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

async function openPatientAssignment(emergency) {
  const title = emergency ? "Record emergency visit" : "Add to waitlist";
  const intent = beginDialog(title);
  try {
    const [patients, doctors] = await Promise.all([
      request("/patients"), emergency ? Promise.resolve([]) : request("/doctors")
    ]);
    if (!activeDialog(intent)) return;
    const fields = selectField("patientId", "Patient", selectOptions(activeOnly(patients), "Choose a patient", "",
      patient => patient.name + (patient.email ? " · " + patient.email : "")), true) +
      (emergency ? "" : selectField("doctorId", "Doctor", selectOptions(activeOnly(doctors), "Choose a doctor"), true));
    const options = emergency ? {
      intro: '<p class="hint hint-urgent">For labor or heavy bleeding, go directly to the hospital emergency department or call an ambulance.</p>',
      success: "Emergency visit recorded.", after: row => openAppointment(row.id)
    } : { success: "Patient added to waitlist." };
    showModalForm(title, fields, emergency ? "Record visit" : "Add patient", values => request(emergency ? "/emergency" : "/waitlist", {
      method: "POST", body: { patientId: Number(values.patientId), ...(emergency ? {} : { doctorId: Number(values.doctorId) }) }
    }), options);
  } catch (error) {
    if (activeDialog(intent)) { dialogBody.replaceChildren(); modalError(error); }
  }
}

const attendance = {
  showed: ["Mark showed", "Record that the patient attended this appointment?", "SHOWED", "Attendance recorded."],
  "no-show": ["Mark no-show", "Record that the patient missed this appointment?", "NO_SHOW", "Appointment marked no-show."],
  "cancel-visit": ["Cancel appointment", "Cancel this appointment and release the slot to the waitlist?", "CANCELLED", "Appointment cancelled."]
};

function updateAttendance(name, id) {
  const [label, prompt, status, success] = attendance[name];
  confirmAction(label, prompt, label, () => request("/appointments/" + id + "/status", {
    method: "PATCH", body: { status }
  }), success, status !== "SHOWED");
}

const carePath = "/profile/care/";
let finding = {q:"", date:"", move:""};
let directory = [], openTimes = [], summaries = [];

function doctorDetails(d) {
  return [d.qualifications,d.languages && "Languages: "+d.languages,d.room && "Room: "+d.room,d.introduction]
    .filter(Boolean).map(s=>`<p>${h(s)}</p>`).join("");
}

async function findDoctor() {
  const date = finding.date || hospitalDay();
  const doctors = await request(carePath+"doctors");
  if(state.route!=="find") return "";
  directory=doctors;
  const search = finding.q.trim().toLowerCase();
  const cards = doctors.filter(d=>[d.name,d.department,d.specialty,d.languages].some(s=>s?.toLowerCase().includes(search)))
    .map(d=>`<article class="clinician">
      <div class="doc-monogram" aria-hidden="true">${h(d.name.replace(/^Dr\.?\s*/i,"").split(" ").map(n=>n[0]).join("").slice(0,2))}</div>
      <div><small>${h(d.department)}</small><h2>${h(d.name)}</h2><p>${h(d.specialty)}</p>
      ${doctorDetails(d)}</div>
      <div class="button-group">${action("View times","times",d.id,"primary")}${finding.move?"":action("Join waitlist","queue","join:"+d.id)}</div>
    </article>`).join("");
  const form=`<form class="filters" id="care-filter">
      ${inputField("q","Doctor, specialty, department or language","search",finding.q)}
      ${inputField("date","Visit date","date",date,true,'min="'+hospitalDay()+'"')}
      <button class="btn btn-primary">Search</button></form>`;
  return heading(finding.move?"Reschedule visit":"Find a doctor","Choose a doctor to see available routine visits in "+state.timeZone+".",
    finding.move?action("Keep current visit","stop-move"):link("My waitlist","myqueue")) +
    (finding.move?'<p class="hint">Your current booking stays in place until you confirm another time.</p>':"")+
    panel("Search availability","",form)+`<div class="doctor-grid">${cards||'<p class="empty">No matching doctors. Try a different search.</p>'}</div>`;
}

async function chooseTime(id,date) {
  const doctor=directory.find(d=>String(d.id)===String(id));
  if(!doctor) return;
  const ticket=beginDialog(doctor.name);
  const times=await request(carePath+"openings",{query:{doctorId:id,date}});
  if(!activeDialog(ticket)) return;
  openTimes=times;
  finding.date=date;
  const buttons=times.map(t=>action(dateTime(t.start)+" – "+t.end.slice(11,16),"choose-time",id+":"+t.id,"quiet")).join("");
  openDialog(doctor.name,`<p>${h(doctor.department)} · ${h(doctor.specialty)}</p>
    <form id="time-day" class="button-group">${inputField("date","Visit date","date",date,true,'min="'+hospitalDay()+'"')}
    <button class="btn btn-primary">Check times</button></form>
    <p class="muted mt-2">Times in ${h(state.timeZone)}</p><div class="time-list">${buttons||"No routine openings on this date. Try another day."}</div>
    <div class="dialog-actions">${finding.move?"":action("Join waitlist","queue","join:"+id)}</div>`);
  byId("time-day").onsubmit=e=>{
    e.preventDefault();
    chooseTime(id,fieldsFrom(e.currentTarget).date).catch(modalError);
  };
}

async function doctorQueue() {
  const date=state.queueDate || hospitalDay();
  const [rows,slots]=await Promise.all([request(carePath+"doctor-queue"),request(carePath+"doctor-openings",{query:{date}})]);
  state.pendingRequests=rows;
  state.openTimes=slots;
  const filter='<form class="filters schedule-filter" id="queue-filter">'+
    inputField("date","Appointment date","date",date,true,'min="'+hospitalDay()+'"')+
    '<button class="btn btn-primary" type="submit">Check availability</button></form>';
  return heading("Waitlist requests","Confirm a time to book the visit in both dashboards.",link("My schedule","schedule"))+
    panel("Availability",slots.length+" open slots on "+dayLabel(date)+" · "+state.timeZone,filter)+
    panel("Pending requests",state.doctorMailLive?"Confirmation emails are queued after booking.":"Email preview only. Start with Gmail for delivery.",
      table(["Patient","Requested","Held time","Assign appointment"],rows.map(w=>[
        h(w.patient),h(dateTime(w.requested)),w.time?h(dateTime(w.time)):"—",
        w.time?action("Confirm held time","approve",w.id,"primary"):
          (slots.length?action("Choose slot","approve",w.id,"primary"):"")+action("New time","new-time",w.id)
      ]),"No pending requests."));
}

async function approveTime(id,custom) {
  const w=state.pendingRequests.find(row=>String(row.id)===String(id));
  const date=state.queueDate || hospitalDay();
  const options=w.time ? null : await request(carePath+"doctor-queue/"+w.id+"/choices",{query:{date}});
  let hint="";
  if(options && !custom && !options.openings.length) {
    custom=true;
    hint="No existing slot works for both of you. ";
  }
  if(custom) hint+=options.start ? "Suggested 30-minute time available for both of you. Review before booking." :
    "No free half hour between 9 AM and 6 PM. Enter another time or choose another date.";
  const fields=custom ? inputField("start","Starts","datetime-local",options.start?.slice(0,16)||"",true)+
    inputField("end","Ends","datetime-local",options.end?.slice(0,16)||"",true) :
    w.time ? "<p>"+h(dateTime(w.time))+"</p>" : selectField("slotId","Available time",
      selectOptions(options.openings,"Choose a time","",s=>dateTime(s.start)+" – "+s.end.slice(11,16)),true);
  return showModalForm("Confirm appointment",fields,"Confirm booking",values=>
    request(carePath+"doctor-queue/"+w.id+"/confirm",{method:"POST",body:custom?values:{slotId:w.slotId||Number(values.slotId)}}),
    {intro:"<p>Book for <strong>"+h(w.patient)+"</strong> · "+h(state.timeZone)+"</p><p>"+h(hint)+"</p>",
     success:state.doctorMailLive?"Appointment confirmed. Patient notification queued.":"Appointment confirmed. Email in preview mode."});
}

async function myQueue() {
  const rows=await request(carePath+"queue");
  return heading("My waitlist","Your doctor can confirm a time directly. You can also accept an offer here. Confirmed visits appear in Upcoming appointments.",link("Find a doctor","find","primary"))+
    panel("Requests and offers","",table(["Doctor","Status","Offered time","Actions"],rows.map(w=>[
      h(w.doctor),chip(statusName(w.status)),w.time?h(dateTime(w.time)):"—",
      (w.time?action("Accept","queue","accept:"+w.id,"primary"):"")+action(w.time?"Decline":"Leave","queue","leave:"+w.id)
    ]),"You have no active requests."));
}

function recordText(r) {
  const n=r.notes;
  return `<article class="visit-note"><h3>${h(r.doctor)} · ${h(r.department)}</h3>
    <p>Visit ${h(dateTime(r.visitTime))} · Published ${h(dateTime(r.published))}</p>
    ${[["Visit summary",n.summary],["Prescription",n.prescription],["Test results",n.results],["Follow-up",n.followUp && dayLabel(n.followUp)]]
    .filter(([,v])=>v).map(([k,v])=>`<h4>${k}</h4><p>${h(v)}</p>`).join("")}
    ${state.demo?"<strong>Demo record only. Not valid for medical use.</strong>":""}</article>`;
}

async function myRecords() {
  const rows=await request(carePath+"records");
  if(state.route!=="records")return "";
  summaries=rows;
  const seen=new Set();
  const cards=rows.map(r=>{
    const previous=seen.has(r.visitId);
    seen.add(r.visitId);
    const body=recordText(r)+action("Print or save PDF","print-note",r.id);
    return previous?`<details class="panel panel-pad"><summary>Superseded record · ${h(r.doctor)} · ${h(dateTime(r.visitTime))}</summary>${body}</details>`:
      `<section class="panel panel-pad">${body}${r.notes.followUp?action("Book follow-up","follow",r.id,"primary"):""}</section>`;
  });
  return heading("My health records","Visit summaries, prescriptions, test results and follow-up dates.")+
    (cards.join("")||panel("No records yet","",'<p class="panel-pad">Records appear here when your doctor publishes them after a visit.</p>'));
}

function noteField(name,label,value,max,required=false) {
  return `<label class="note-field">${h(label)}<textarea name="${name}" class="form-control" rows="3" maxlength="${max}" ${required?"required":""}>${h(value||"")}</textarea></label>`;
}

async function careAction(name,id) {
  const [key,value]=id.split(":");
  switch(name) {
    case "slip": {
      const ticket=beginDialog("Appointment slip");
      const p=await request("/profile");
      if(!activeDialog(ticket)) return;
      const r=p.appointments.find(v=>String(v.id)===id);
      if(!r) return modalError(new Error("Appointment unavailable."));
      openDialog("Appointment #"+id,detailPairs([
        ["Patient",h(p.name)],["Doctor",h(r.doctorName)],["Department",h(r.departmentName)],
        ["Room",h(r.room||"Check with reception")],["Time",h(dateTime(r.scheduledAt)+" · "+state.timeZone)],
        ["Status",h(statusName(r.status))],["Type",r.emergency?"Emergency":"Routine"]
      ])+(state.demo?"<p>Demo appointment only</p>":"")+action("Print or save PDF","print"));
      return;
    }
    case "move":
      finding={move:id,date:"",q:""}; location.hash="find"; return;
    case "stop-move":
      finding={move:"",date:"",q:""}; location.hash="profile"; return;
    case "times": return chooseTime(id,byId("care-filter")?.elements.date.value||finding.date||hospitalDay());
    case "choose-time": {
      const d=directory.find(d=>String(d.id)===key), slot=openTimes.find(t=>String(t.id)===value);
      const visitId=Number(finding.move)||null;
      return showModalForm(visitId?"Reschedule visit":"Confirm booking","",visitId?"Move appointment":"Book appointment",
        ()=>request(carePath+"book",{method:"POST",body:{slotId:slot.id,visitId}}),
        {intro:`<p class="hint">${state.doctorMailLive?"The assigned doctor will be notified after booking. Sample addresses are excluded.":"Doctor emails are in preview mode. No real email will be sent."}</p><p>Booking for <strong>${h(session.name)}</strong> · ${h(session.email)}</p><p><strong>${h(d.name)}</strong> · ${h(d.department)}</p><p>${h(dateTime(slot.start))} · ${h(state.timeZone)}</p>`,
         redirect:true,success:visitId?"Appointment moved.":"Appointment booked.",after:data=>{state.savedVisit=data.id;finding.move="";location.hash="my-visits";}});
    }
    case "queue": {
      const label=key==="join"?"Join waitlist":key==="accept"?"Accept appointment":"Leave waitlist";
      const d=directory.find(d=>String(d.id)===value);
      return showModalForm(label,"",label,()=>request(carePath+"queue/"+value+"/"+key,{method:"POST"}),
       {intro:key==="join"?"<p>Join the queue for "+h(d?.name)+"? The doctor can book a time for you. "+(state.doctorMailLive?"We’ll email the doctor and send you confirmation when they book.":"Emails are in preview mode.")+"</p>":"<p>Confirm this change?</p>",
        success:"Waitlist updated.",after:()=>{location.hash=key==="accept"?"my-visits":"myqueue";}});
    }
    case "follow": {
      const r=summaries.find(x=>String(x.id)===id);
      finding={move:"",q:r.doctor,date:r.notes.followUp>=hospitalDay()?r.notes.followUp:hospitalDay()};
      location.hash="find";return;
    }
    case "print-note": {
      const r=summaries.find(x=>String(x.id)===id);
      openDialog("Visit record", "<p>"+h(session.name)+(summaries.some(x=>x.visitId===r.visitId&&x.id>r.id)?" · Superseded":"")+"</p>"+recordText(r)+action("Print","print"));
      return;
    }
    case "print": window.print(); return;
    case "bio": {
      const ticket=beginDialog("Doctor profile");
      const d=await request(carePath+"bio");
      if(!activeDialog(ticket))return;
      return showModalForm("My public doctor profile",
        inputField("qualifications","Qualifications","text",d.qualifications||"",false,'maxlength="160"')+
        inputField("languages","Languages","text",d.languages||"",false,'maxlength="120"')+
        inputField("room","Consultation room","text",d.room||"",false,'maxlength="80"')+
        noteField("introduction","Professional introduction",d.introduction,600),"Save profile",
        body=>request(carePath+"bio",{method:"POST",body}),{intro:"<p>Visible to signed-in patients. Omit private contact information.</p>"});
    }
    case "notes": {
      const ticket=beginDialog("Visit record");
      const history=await request(carePath+"records/"+id);
      if(!activeDialog(ticket))return;
      const n=history[0]?.notes||{};
      return showModalForm("Publish visit record",noteField("summary","Visit summary",n.summary,2000,true)+
        noteField("prescription","Prescription and instructions",n.prescription,3000)+noteField("results","Test results",n.results,2000)+
        inputField("followUp","Follow-up date","date",n.followUp||"",false,'min="'+hospitalDay()+'"'),
        "Publish to patient",body=>request(carePath+"records/"+id,{method:"POST",body:{...body,followUp:body.followUp||null}}),
        {intro:"<p>Visible to the patient. Earlier versions remain in the history.</p>"+(state.demo?"<p>Use fictional details only.</p>":""),
        note:history.length?"<details><summary>Published versions</summary>"+history.map(recordText).join("")+"</details>":""});
    }
  }
}

async function runAction(name, id, button) {
  if (["slip","move","stop-move","times","choose-time","queue","follow","print-note","print","bio","notes"].includes(name)) return careAction(name,id||"");
  if (attendance[name]) return updateAttendance(name, id);
  switch (name) {
    case "approve": case "new-time": return approveTime(id,name==="new-time");
    case "personal": {
      const { details } = await request("/profile");
      return showModalForm("My personal details",
        inputField("gender","Gender","text",details.gender || "",false,'maxlength="40"') +
        inputField("bloodGroup","Blood group (self-reported)","text",details.bloodGroup || "",false,'placeholder="A+ or leave blank" maxlength="3"') +
        inputField("address","Address","text",details.address || "",false,'maxlength="300"'),
        "Save", values => request("/profile/personal",{method:"POST",body:{
          gender:values.gender || "",bloodGroup:(values.bloodGroup || "").toUpperCase().trim(),address:values.address || ""
        }}),{success:"Personal details updated."});
    }
    case "export": return exportReport(id);
    case "emergency-page": emergencyPage = Number(id); return showRoute();
    case "respond": {
      state.savedVisit=null;
      const [decision,visit] = id.split(":");
      const cancel = decision === "cancel";
      return confirmAction(cancel ? "Cancel appointment" : "Confirm appointment",
        cancel ? "Release this appointment slot?" : "Confirm that you plan to attend?",
        cancel ? "Cancel visit" : "Confirm visit", () => request("/profile/visits/"+visit+"/"+decision,{method:"POST"}),
        cancel ? "Appointment cancelled." : "Appointment confirmed.", cancel);
    }
    case "reload": return showRoute();
    case "close": return modal.close();
    case "today":
      state.appointment = { date: hospitalDay(), doctorId: "", status: "", risk: "", q: "", page: 0 };
      location.hash = "appointments";
      return;
    case "clear-appointments":
      state.appointment = { date: "", doctorId: "", status: "", risk: "", q: "", page: 0 };
      return showRoute();
    case "page":
      state.appointment.page = Number(id);
      return showRoute();
    case "appointment": return openAppointment(id);
    case "book": return openBooking();
    case "reschedule": return openBooking(id);
    case "explanation": return getExplanation(id, button);
    case "audit": return openAudit(id);
    case "edit-patient": return editRecord("patient", id);
    case "edit-doctor": return editRecord("doctor", id);
    case "enable-patient-account": return enableProfileAccount("patient", id);
    case "enable-doctor-account": return enableProfileAccount("doctor", id);
    case "invite-receptionist": return inviteReceptionist();
    case "add-department-doctor": return editRecord("doctor", "", id);
    case "edit-department": return editRecord("department", id);
    case "delete-record": {
      const [type, rowId] = id.split(":");
      return confirmAction("Deactivate " + type, "Deactivate this " + type + "?", "Deactivate", () =>
        request(recordForms[type].path + "/" + rowId, { method: "DELETE" }), "Record deactivated.");
    }
    case "add-slot": return openAvailability(false);
    case "add-shift": return openAvailability(true);
    case "add-staff-shift": return openStaffShift();
    case "remove-slot": return confirmAction("Remove slot", "Remove this availability slot?", "Remove slot", () =>
      request("/slots/" + id, { method: "DELETE" }), "Slot removed.");
    case "remove-shift": return confirmAction("Remove shift", "Remove this on-call shift?", "Remove shift", () =>
      request("/on-call/" + id, { method: "DELETE" }), "Shift removed.");
    case "add-waitlist": return openPatientAssignment(false);
    case "add-emergency": return openPatientAssignment(true);
    case "accept-offer": return confirmAction("Accept waitlist offer", "Book the offered slot for this patient?", "Accept offer", () =>
      request("/waitlist/" + id + "/accept", { method: "PATCH" }), "Waitlist appointment booked.", false);
    case "decline-offer": return confirmAction("Decline waitlist offer", "Decline and release the offered slot?", "Decline offer", () =>
      request("/waitlist/" + id + "/decline", { method: "PATCH" }), "Offer declined.");
    case "retrain":
      button.disabled = true;
      await request("/analytics/retrain", { method: "POST" });
      notify("Model training complete.");
      return showRoute();
    case "run-reminders": {
      button.disabled = true;
      const outcome = await request("/reminders/run", { method: "POST" });
      notify(`Reminders sent ${outcome.sent}, failed ${outcome.failed}, skipped ${outcome.skipped}.`);
      return showRoute();
    }
  }
}

window.addEventListener("hashchange", () => {
  if (!openSetupLink()) showRoute(true);
});
byId("menu-toggle").addEventListener("click", () => setMenu(!byId("workspace").classList.contains("nav-open")));
byId("logout").addEventListener("click", () => signOut());
byId("demo-patient").addEventListener("click", () => {
  if (state.demo && state.demoPatientEmail) login(state.demoPatientEmail, "DemoPass123!");
});
byId("choose-receptionist").addEventListener("click", () => {
  showReceptionists(true);
  byId("sign-in-title").focus();
});
byId("back-to-roles").addEventListener("click", () => {
  showReceptionists(false);
  byId("choose-receptionist").focus();
});
byId("close-modal").addEventListener("click", () => modal.close());
modal.addEventListener("close", () => {
  if (modal.open) return;
  dialogRequest++;
  const createdPassword = dialogBody.querySelector('[name="createdPassword"]');
  if (createdPassword) { createdPassword.value = ""; dialogBody.replaceChildren(); }
  const setupLinkField = byId("created-setup-url");
  if (setupLinkField) {
    setupLinkField.value = "";
    dialogBody.replaceChildren();
  }
});
byId("login-form").addEventListener("submit", event => {
  event.preventDefault();
  const values = fieldsFrom(event.currentTarget);
  login(values.email, values.password);
});
byId("activation-form").addEventListener("submit", event => {
  event.preventDefault();
  activateAccount(event.currentTarget);
});
byId("cancel-activation").addEventListener("click", () => signOut());

document.addEventListener("click", async event => {
  const demo = event.target.closest("[data-demo]");
  if (demo && state.demo) return login(demo.dataset.demo + "@hospital.demo", "DemoPass123!");
  const button = event.target.closest("[data-action]");
  if (!button || button.disabled || !session) return;
  try { await runAction(button.dataset.action, button.dataset.id, button); }
  catch (error) { if (modal.open) modalError(error); else notify(error.message); }
  finally { if (button.isConnected) button.disabled = false; }
});

content.addEventListener("submit", event => {
  const form = event.target.closest(".filters");
  if (!form) return;
  event.preventDefault();
  const values = fieldsFrom(form);
  switch (form.id) {
    case "care-filter": finding={...finding,...values}; break;
    case "appointment-filter": state.appointment = { ...values, page: 0 }; break;
    case "queue-filter": state.queueDate = values.date; break;
    case "schedule-filter": state.scheduleDate = values.date; break;
    case "patient-filter": state.patientSearch = values.q; break;
    case "slot-filter": state.slots = values; break;
    case "roster-filter": state.roster = values; break;
    case "analytics-filter": state.analytics = values; break;
  }
  showRoute();
});

window.addEventListener("focus",()=>{
  if(session?.role==="PATIENT" && ["profile","my-visits"].includes(state.route) && !modal.open) showRoute();
});

async function setup() {
  openSetupLink();
  try {
    const options = await request("/auth/options", { quiet: true });
    if (typeof options.timeZone === "string") {
      new Intl.DateTimeFormat("en", { timeZone: options.timeZone });
      state.timeZone = options.timeZone;
    }
    state.demo = options.demo === true;
    state.setupDelivery = options.setupDelivery === "staff-link" ? "staff-link" : "email";
    state.demoPatientEmail = state.demo && typeof options.demoPatientEmail === "string" ? options.demoPatientEmail : "";
    byId("demo-patient").hidden = !state.demoPatientEmail;
    state.doctorMailLive = options.doctorMailLive === true;
    state.demoMail = (options.demoMail ?? options.demo) === true;
    byId("receptionist-list").replaceChildren(...(options.receptionists || []).map(person => {
      const button = document.createElement("button");
      button.className = "btn btn-quiet";
      button.type = "button";
      button.dataset.demo = person.account;
      button.textContent = person.name;
      return button;
    }));
    byId("demo-entry").hidden = !state.demo || setupToken !== null;
  } catch (_) {
    // Default settings allow manual sign-in if the options request is unavailable.
  }
  if (setupToken !== null) return;
  if (session?.token && roles[session.role]) openWorkspace();
  else byId("sign-in").hidden = false;
}

setup();
