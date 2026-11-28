// LOAD test: three increasing levels of simultaneous users, each held for a fixed time, after a separate warm-up.
//   LEVELS=10,30,60  HOLD_S=120  RAMP_S=10  WARMUP_VUS=5  WARMUP_S=30
import { plan, iteration, setupInfo, summary, ints, PHASE, TREND_STATS, stepThresholds } from './lib.js';
import { Trend } from 'k6/metrics';

const LEVELS = ints(__ENV.LEVELS, '10,30,60');
const P = plan({ warmupVus: parseInt(__ENV.WARMUP_VUS || '5'), warmupS: parseInt(__ENV.WARMUP_S || '30'), levels: LEVELS, rampS: parseInt(__ENV.RAMP_S || '10'), holdS: parseInt(__ENV.HOLD_S || '120') });

// per-level thresholds only to make k6 report per-level sub-metrics; the pass/fail ones are correctness (no wrong result, few errors)
const th = { result_hash_mismatch: ['count==0'], job_error: ['rate<0.01'], http_req_failed: ['rate<0.01'] };
th['e2e_ms{level:warmup}'] = ['p(50)>=0'];
for (const L of LEVELS) { th[`e2e_ms{level:${L}}`] = ['p(50)>=0']; th[`job_not_ok{level:${L}}`] = ['rate>=0']; }

export const options = {
  scenarios: { users: { executor: 'ramping-vus', startVUs: 0, stages: P.stages, gracefulRampDown: '30s', gracefulStop: '70s' } },
  thresholds: stepThresholds(th),
  summaryTrendStats: TREND_STATS,
  discardResponseBodies: false,
};
export function setup() { setupInfo(P); }
export default iteration;
export function handleSummary(data) { return summary(data); }
