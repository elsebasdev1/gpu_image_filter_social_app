// Diagnostic probe: capacity of the GPU SERVICE ALONE (no backend, no Storage, no database). Run inside the Docker network:
//   (desde loadtest/)  docker run --rm --user $(id -u):$(id -g) --network upsglam-net -v $PWD:/work -w /work -e VUS=16 -e DUR=20s grafana/k6 run probes/probe_gpu.js   |   o simplemente: sh probes/probe.sh gpu 16
// One iteration = what the backend asks of the service for one processing: POST /jobs (decode + GPU + encode) -> GET result -> DELETE.
import http from 'k6/http';
import { check } from 'k6';
const IMG = open('../data/img_0.jpg', 'b');
const BASE = __ENV.GPU_URL || 'http://gpu-service:8000';
const USER = '11111111-1111-4111-8111-111111111111';
export const options = { vus: parseInt(__ENV.VUS || '16'), duration: __ENV.DUR || '20s', summaryTrendStats: ['med', 'p(95)', 'max'] };
function uuid() { const h = () => Math.floor(Math.random() * 16).toString(16); let s = ''; for (let i = 0; i < 32; i++) { s += h(); if ([7, 11, 15, 19].includes(i)) s += '-'; } return s.slice(0, 14) + '4' + s.slice(15, 19) + '8' + s.slice(20); }
export default function () {
  const id = uuid();
  const r = http.post(`${BASE}/jobs?wait_s=30`, { image: http.file(IMG, 'x.jpg', 'image/jpeg'), filter: 'ups', params: '{"intensity":0.8}', job_id: id, output: 'jpeg' }, { headers: { 'X-User-Id': USER }, tags: { name: 'POST /jobs' } });
  const ok = check(r, { 'done': (x) => x.status === 200 && x.json('status') === 'DONE' });
  if (ok) { http.get(`${BASE}/jobs/${id}/result`, { headers: { 'X-User-Id': USER }, tags: { name: 'GET result' } }); http.del(`${BASE}/jobs/${id}`, null, { headers: { 'X-User-Id': USER }, tags: { name: 'DELETE' } }); }
}
