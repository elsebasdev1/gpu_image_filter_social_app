// Diagnostic probe: capacity of SUPABASE STORAGE ALONE with the same pattern each processing produces:
// upload original (~300 KB) + upload result (~440 KB) + sign the result URL + download the result. Run from the host (gateway on localhost:8000):
//   SERVICE_KEY=... VUS=32 DUR=20s k6 run probes/probe_storage.js   (objects are named probe/...; remove them with: python3 setup/cleanup.py --probe)
import http from 'k6/http';
import { check } from 'k6';
const ORIG = open('../data/img_0.jpg', 'b');
const RES = open('../data/golden_0.jpg', 'b');
const BASE = __ENV.SB_URL || 'http://localhost:8000';
const KEY = __ENV.SERVICE_KEY;
export const options = { vus: parseInt(__ENV.VUS || '32'), duration: __ENV.DUR || '20s', summaryTrendStats: ['med', 'p(95)', 'max'] };
export default function () {
  const id = `probe/${__VU}-${__ITER}-${Date.now()}`;
  const h = { Authorization: `Bearer ${KEY}`, apikey: KEY };
  const a = http.post(`${BASE}/storage/v1/object/originals/${id}/original.jpg`, ORIG, { headers: { ...h, 'Content-Type': 'image/jpeg' }, tags: { name: 'upload original' } });
  const b = http.post(`${BASE}/storage/v1/object/results/${id}/result.jpg`, RES, { headers: { ...h, 'Content-Type': 'image/jpeg' }, tags: { name: 'upload result' } });
  const s = http.post(`${BASE}/storage/v1/object/sign/results`, JSON.stringify({ expiresIn: 3600, paths: [`${id}/result.jpg`] }), { headers: { ...h, 'Content-Type': 'application/json' }, tags: { name: 'sign' } });
  let d = { status: 0 };
  if (s.status === 200) d = http.get(`${BASE}/storage/v1${s.json()[0].signedURL}`, { tags: { name: 'download' } });
  check(null, { 'all ok': () => a.status === 200 && b.status === 200 && s.status === 200 && d.status === 200 });
}
