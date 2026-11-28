// STRESS test: users are increased step by step until a degradation condition declared BEFORE the test is met, or the documented limit.
// End conditions (k6 aborts the run when, at the current level and once MIN_LEVEL_S (25 s) of steady-state data exist, any of them holds):
//   1) p95 of the full processing time (e2e_ms) > P95_LIMIT_MS (default 5000 ms)
//   2) share of rejections + errors + timeouts (job_not_ok) > MAX_NOT_OK (default 10 %)
//   3) the last level of LEVELS has been completed (documented limit: users provisioned / load generator capacity)
//   LEVELS=20,40,...  HOLD_S=60  RAMP_S=10
import { plan, iteration, setupInfo, summary, ints, TREND_STATS, stepThresholds } from './lib.js';

const LEVELS = ints(__ENV.LEVELS, '20,40,60,80,100,120,160,200,260,320');
const P = plan({ warmupVus: 0, warmupS: 0, levels: LEVELS, rampS: parseInt(__ENV.RAMP_S || '10'), holdS: parseInt(__ENV.HOLD_S || '60') });
const P95 = parseInt(__ENV.P95_LIMIT_MS || '5000');
const MAXNOK = parseFloat(__ENV.MAX_NOT_OK || '0.10');

// delayAbortEval is measured from the start of the TEST, not of the level: each level's threshold is armed MIN_S seconds after the level's hold starts,
// so the decision is made on steady-state data and not on the first (slowest) completions of the ramp.
const MIN_S = parseInt(__ENV.MIN_LEVEL_S || '25');
const th = { result_hash_mismatch: ['count==0'] };
for (const t of P.timeline) {
  if (t.label === 'ramp') continue;
  const arm = `${Math.round(t.from + MIN_S)}s`;
  th[`e2e_ms{level:${t.label}}`] = [{ threshold: `p(95)<${P95}`, abortOnFail: true, delayAbortEval: arm }];
  th[`job_not_ok{level:${t.label}}`] = [{ threshold: `rate<${MAXNOK}`, abortOnFail: true, delayAbortEval: arm }];
}
export const options = {
  scenarios: { users: { executor: 'ramping-vus', startVUs: 0, stages: P.stages, gracefulRampDown: '30s', gracefulStop: '70s' } },
  thresholds: stepThresholds(th),
  summaryTrendStats: TREND_STATS,
};
export function setup() { setupInfo(P); }
export default iteration;
export function handleSummary(data) { return summary(data); }
