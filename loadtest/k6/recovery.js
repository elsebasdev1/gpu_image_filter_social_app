// RECOVERY test: right after the stress test the load is dropped to the baseline level and valid requests are sent for a while,
// to compare with the first level of the load test (same scenario, same level).   BASE_VUS=10  HOLD_S=180
import { plan, iteration, setupInfo, summary, TREND_STATS, stepThresholds } from './lib.js';

const L = parseInt(__ENV.BASE_VUS || '10');
const P = plan({ warmupVus: 0, warmupS: 0, levels: [L], rampS: 5, holdS: parseInt(__ENV.HOLD_S || '180') });
export const options = {
  scenarios: { users: { executor: 'ramping-vus', startVUs: 0, stages: P.stages, gracefulRampDown: '30s', gracefulStop: '70s' } },
  thresholds: stepThresholds({ result_hash_mismatch: ['count==0'], job_error: ['rate<0.01'], [`e2e_ms{level:${L}}`]: ['p(50)>=0'] }),
  summaryTrendStats: TREND_STATS,
};
export function setup() { setupInfo(P); }
export default iteration;
export function handleSummary(data) { return summary(data); }
