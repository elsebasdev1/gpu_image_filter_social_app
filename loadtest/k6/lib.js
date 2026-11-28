// Shared k6 library. One VU = one authenticated user doing, in a loop, what the mobile app does:
//   login (once) -> POST /api/jobs (multipart) -> poll GET /api/jobs/{id} -> download the result -> verify it.
// The measured time ("e2e_ms") runs from sending the image until the COMPLETE result has been downloaded and verified.
import http from 'k6/http';
import { sleep } from 'k6';
import { sha256 } from 'k6/crypto';
import exec from 'k6/execution';
import { Trend, Counter, Rate } from 'k6/metrics';

const SC = JSON.parse(open('../scenario.json'));
const USERS = JSON.parse(open('../data/users.json'));
const GOLD = JSON.parse(open('../data/goldens.json')).images;
const IMAGES = GOLD.map((g) => open(`../data/img_${g.index}.jpg`, 'b'));

export const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/\/+$/, '');
export const PHASE = __ENV.PHASE || 'load';
const POLL_S = parseFloat(__ENV.POLL_S || '0.5');            // steady polling interval
const POLL_BACKOFF = [0.1, 0.15, 0.25];                       // first polls come sooner (a fixed 0.5 s first wait would hide the real latency)
const POLL_TIMEOUT_S = parseFloat(__ENV.POLL_TIMEOUT_S || '60');
const THINK_S = parseFloat(__ENV.THINK_S || '1');            // pause between photos (the user looks at the result)

// ---- metrics. "Successful processing" = DONE + complete download + result identical to the pre-validated one.
export const e2e = new Trend('e2e_ms', true);                  // successes only: send -> complete verified result
export const submitMs = new Trend('submit_ms', true);
export const downloadMs = new Trend('download_ms', true);
export const acceptToDone = new Trend('accept_to_done_ms', true);
export const pollsPerJob = new Trend('polls_per_job');
export const started = new Counter('jobs_started');
export const done = new Counter('jobs_done');
export const rejected429 = new Counter('jobs_rejected_429');   // controlled rejection (full queue): NOT an error
export const failed = new Counter('jobs_failed');              // FAILED/REJECTED status, HTTP error or bad download
export const timedOut = new Counter('jobs_timeout');
export const hashMismatch = new Counter('result_hash_mismatch'); // a wrong result must never happen
export const notOk = new Rate('job_not_ok');                   // rejections + errors + timeouts / started
export const errRate = new Rate('job_error');                  // errors + timeouts only (no 429)

http.setResponseCallback(http.expectedStatuses({ min: 200, max: 299 }, 429));   // 429 is an expected (controlled) answer

// ---- timeline: which level a given instant of the run belongs to (labels every request and every JOBREC line)
let TIMELINE = [];
export function plan(spec) {
  // spec: { warmupVus, warmupS, levels:[..], rampS, holdS }
  const stages = [], tl = [];
  let t = 0;
  if (spec.warmupS > 0) {
    stages.push({ duration: '5s', target: spec.warmupVus }); tl.push({ label: 'ramp', from: t, to: t + 5 }); t += 5;
    stages.push({ duration: `${spec.warmupS - 5}s`, target: spec.warmupVus }); tl.push({ label: 'warmup', from: t, to: t + spec.warmupS - 5 }); t += spec.warmupS - 5;
  }
  for (const L of spec.levels) {
    stages.push({ duration: `${spec.rampS}s`, target: L }); tl.push({ label: 'ramp', from: t, to: t + spec.rampS }); t += spec.rampS;
    stages.push({ duration: `${spec.holdS}s`, target: L }); tl.push({ label: String(L), from: t, to: t + spec.holdS }); t += spec.holdS;
  }
  TIMELINE = tl;
  return { stages, timeline: tl, totalS: t };
}

function level() {
  const el = (Date.now() - exec.scenario.startTime) / 1000;
  for (const s of TIMELINE) if (el >= s.from && el < s.to) return s.label;
  return 'ramp';
}

// ---- helpers
function rid() { let s = ''; for (let i = 0; i < 24; i++) s += Math.floor(Math.random() * 16).toString(16); return s; }
const REG = (u) => u.replace(/^https?:\/\/[^/]+/, BASE);   // signed URLs may carry another host: always go through the same entry point

let token = null;
function me() { return USERS[(exec.vu.idInTest - 1) % USERS.length]; }

function login(lvl) {
  const u = me();
  for (let i = 0; i < 5; i++) {
    const r = http.post(`${BASE}/api/auth/login`, JSON.stringify({ email: u.email, password: u.password }),
      { headers: { 'Content-Type': 'application/json' }, tags: { step: 'login', phase: PHASE, level: lvl, name: 'POST /api/auth/login' } });
    if (r.status === 200) { token = r.json('accessToken'); return true; }
    sleep(1 + i);
  }
  return false;
}

export function iteration() {
  const lvl = level();
  const u = me();
  const rec = { t0: Date.now(), phase: PHASE, level: lvl, vu: exec.vu.idInTest, user: u.email.split('@')[0], img: u.img, job: null, outcome: null, submit_status: null, submit_ms: null, polls: 0, accept_to_done_ms: null, download_ms: null, e2e_ms: null, hash_ok: null, bytes: null };
  const NAMES = { submit: 'POST /api/jobs', poll: 'GET /api/jobs/{id}', download: 'GET result (signed URL)', login: 'POST /api/auth/login' };   // 'name' groups URLs that carry ids/tokens (avoids one time series per job)
  const tags = (step) => ({ step, phase: PHASE, level: lvl, name: NAMES[step] });

  if (!token && !login(lvl)) { rec.outcome = 'LOGIN_FAILED'; failed.add(1, { level: lvl }); out(rec); sleep(THINK_S); return; }

  started.add(1, { level: lvl });
  const t0 = Date.now();
  const send = () => http.post(`${BASE}/api/jobs`,
    { image: http.file(IMAGES[u.img], 'foto.jpg', 'image/jpeg'), filter: SC.filter, params: JSON.stringify(SC.params) },
    { headers: { Authorization: `Bearer ${token}`, 'Idempotency-Key': rid() }, tags: tags('submit'), timeout: '60s' });
  let r = send();
  if (r.status === 401 && login(lvl)) r = send();   // expired token: log in again, like the app
  rec.submit_status = r.status;
  if (r.status === 0) rec.net_error = String(r.error);
  rec.submit_ms = Math.round(r.timings.duration);
  submitMs.add(r.timings.duration, { level: lvl });

  if (r.status === 429) { rec.outcome = 'REJECTED_429'; rejected429.add(1, { level: lvl }); notOk.add(1, { level: lvl }); errRate.add(0, { level: lvl }); out(rec); sleep(THINK_S); return; }
  if (r.status !== 202) { rec.outcome = `HTTP_${r.status}`; failed.add(1, { level: lvl }); notOk.add(1, { level: lvl }); errRate.add(1, { level: lvl }); out(rec); sleep(THINK_S); return; }

  const jobId = r.json('id');
  rec.job = jobId;
  const tAccepted = Date.now();
  let final = null, errs = 0;
  while ((Date.now() - t0) / 1000 < POLL_TIMEOUT_S) {
    sleep(rec.polls < POLL_BACKOFF.length ? POLL_BACKOFF[rec.polls] : POLL_S);
    const p = http.get(`${BASE}/api/jobs/${jobId}`, { headers: { Authorization: `Bearer ${token}` }, tags: tags('poll') });
    rec.polls++;
    if (p.status !== 200) { if (p.status === 0) rec.net_error = String(p.error); if (++errs >= 5) break; continue; }
    errs = 0;
    const d = p.json();
    if (d.status === 'DONE' || d.status === 'FAILED' || d.status === 'REJECTED') { final = d; break; }
  }
  pollsPerJob.add(rec.polls, { level: lvl });
  const fail = (o) => { rec.outcome = o; (o === 'TIMEOUT' ? timedOut : failed).add(1, { level: lvl }); notOk.add(1, { level: lvl }); errRate.add(1, { level: lvl }); out(rec); sleep(THINK_S); };

  if (!final) return fail(errs >= 5 ? 'POLL_ERRORS' : 'TIMEOUT');
  if (final.status !== 'DONE') { rec.outcome = `STATUS_${final.status}`; rec.error_code = final.error && final.error.code; return fail(rec.outcome); }
  rec.accept_to_done_ms = Date.now() - tAccepted;

  // correspondence request -> user -> result: the job is ours, uses the requested filter and was launched on the GPU
  const okJob = final.id === jobId && final.filter === SC.filter && final.metrics && final.metrics.launched === true && final.resultUrl;
  if (!okJob) return fail('BAD_JOB_DATA');

  const dl = http.get(REG(final.resultUrl), { responseType: 'binary', tags: tags('download'), timeout: '60s' });
  rec.download_ms = Math.round(dl.timings.duration);
  if (dl.status === 0) rec.net_error = String(dl.error);
  if (dl.status !== 200) { rec.outcome = `DOWNLOAD_${dl.status}`; return fail(rec.outcome); }
  rec.bytes = dl.body.byteLength;
  const hash = sha256(dl.body, 'hex');
  rec.hash_ok = hash === GOLD[u.img].result_sha256;     // identical to the pre-validated result of THIS user's image
  if (!rec.hash_ok) { hashMismatch.add(1, { level: lvl }); rec.outcome = 'HASH_MISMATCH'; rec.hash = hash; return fail('HASH_MISMATCH'); }

  rec.e2e_ms = Date.now() - t0;
  rec.outcome = 'DONE';
  e2e.add(rec.e2e_ms, { level: lvl, phase: PHASE });
  downloadMs.add(dl.timings.duration, { level: lvl });
  acceptToDone.add(rec.accept_to_done_ms, { level: lvl });
  done.add(1, { level: lvl });
  notOk.add(0, { level: lvl }); errRate.add(0, { level: lvl });
  out(rec);
  sleep(THINK_S);
}

function out(rec) { rec.t1 = Date.now(); console.log('JOBREC ' + JSON.stringify(rec)); }

export function setupInfo(p) {
  const h = http.get(`${BASE}/healthz`);
  if (h.status !== 200) throw new Error(`nginx is not answering at ${BASE} (${h.status})`);
  console.log('RUNSTART ' + JSON.stringify({ phase: PHASE, start: Date.now(), base: BASE, timeline: p.timeline, totalS: p.totalS, scenario: SC, poll_s: POLL_S, think_s: THINK_S, poll_timeout_s: POLL_TIMEOUT_S, users: USERS.length }));
}

export function summary(data, tag) {
  const dir = __ENV.OUT_DIR || 'results';
  const run = __ENV.RUN_ID || 'adhoc';
  return { stdout: '', [`${dir}/${run}/summary_${PHASE}${tag || ''}.json`]: JSON.stringify(data, null, 1) };
}

export const TREND_STATS = ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max', 'count'];
export const ints = (s, d) => (s || d).split(',').map((x) => parseInt(x, 10));

// HTTP-level sub-metrics (per request type) so that k6 reports them SEPARATELY from the full-processing metrics (e2e_ms)
export function stepThresholds(th) {
  for (const st of ['login', 'submit', 'poll', 'download']) th[`http_req_duration{step:${st}}`] = ['p(50)>=0'];
  return th;
}
