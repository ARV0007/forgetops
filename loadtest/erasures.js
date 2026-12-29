// Day 19: many people ask to be forgotten at the same time. Run with k6 (scripts/day19-verify.command does it):
//   docker run --rm -i -e PEOPLE=1000 ... grafana/k6 run - < loadtest/erasures.js
//
// 1. setup: PEOPLE + STAYING customers write one message each to the shop's AI, which copies it everywhere.
// 2. test:  every one of the PEOPLE asks to be forgotten, spread over ARRIVE_SECONDS. A second person approves
//           at once (this measures the system, not how fast Meera reads). Then wait until it's finished.
// time_to_forget = from the request until the erasure says it is finished, with its signed certificate.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const APP = __ENV.APP || 'http://localhost:8085';
const PEOPLE = Number(__ENV.PEOPLE || 100);
const STAYING = Number(__ENV.STAYING || 20);
const ARRIVE = Number(__ENV.ARRIVE_SECONDS || 60);
const MAX_WAIT = Number(__ENV.MAX_WAIT_SECONDS || 1800);
const P95 = Number(__ENV.P95_SECONDS || 600);
const RUN = __ENV.RUN || 'load';
// One k6 user looks after several people (1,000 k6 users would need gigabytes of memory).
const USERS = Math.min(PEOPLE, Number(__ENV.K6_USERS || 250));

const timeToForget = new Trend('time_to_forget', true);
const firstAnswer = new Trend('time_to_plan', true);
const stepTime = new Trend('step_time', true);
const finished = new Counter('erasures_finished');
const blocked = new Counter('erasures_blocked');
const unfinished = new Counter('erasures_unfinished');
const refused = new Counter('requests_failed');
const busy = new Counter('asked_again');

const STEPS = ['TRACE_PARAPHRASES', 'PURGE_VECTORS', 'DELETE_TRAINING_ROWS', 'UNLEARN_MODEL', 'SCRUB_TRACES', 'DROP_CACHE', 'FORGET_MEMORY', 'ERASE_CHAT', 'SHRED_KEY'];

export const options = {
  setupTimeout: '20m',
  scenarios: {
    forget_me: {
      executor: 'per-vu-iterations', vus: USERS, iterations: 1, maxDuration: `${MAX_WAIT + ARRIVE + 60}s`,
    },
  },
  thresholds: Object.assign({
    erasures_finished: [`count==${PEOPLE}`],
    erasures_blocked: ['count==0'],
    requests_failed: ['count==0'],
    time_to_forget: [`p(95)<${P95 * 1000}`],
  }, Object.fromEntries(STEPS.map((s) => [`step_time{step:${s}}`, ['max>=0']]))),
  summaryTrendStats: ['min', 'med', 'p(95)', 'p(99)', 'max'],
};

const FIRST = ['Kavya', 'Anita', 'Rohit', 'Meera', 'Arjun', 'Divya', 'Imran', 'Sneha', 'Vikram', 'Lakshmi', 'Farah', 'Nikhil', 'Pooja',
  'Harpreet', 'Sana', 'Deepak', 'Isha', 'Joseph', 'Ritu', 'Manoj', 'Tara', 'Kabir', 'Neha', 'Omkar', 'Priti', 'Ravi', 'Sunita', 'Tarun', 'Uma', 'Yash', 'Zoya', 'Bela', 'Chetan'];
const LAST = ['Iyer', 'Desai', 'Khanna', 'Nair', 'Gupta', 'Reddy', 'Singhania', 'Bose', 'Joshi', 'Fernandes', 'Patil', 'Menon', 'Chopra', 'Dasgupta',
  'Kulkarni', 'Pillai', 'Saxena', 'Thomas', 'Yadav', 'Raonka', 'Ahuja', 'Bhatia', 'Chawla', 'Dutta', 'Garg', 'Hegde', 'Jain', 'Kapoor', 'Lal', 'Mehta', 'Oberoi', 'Purohit', 'Sethi'];
const PROBLEMS = ['My blue kurta arrived in the wrong size.', 'The parcel never came and the courier does not answer.', 'I was charged twice and want a refund.',
  'The zip on the jacket broke on the first day.', 'I got a green saree instead of the red one.', 'The shoes are too small, can I exchange them?'];

// Invented people: person(i) is always the same one.
function person(i) {
  const phone = String(9000000000 + ((i * 7919 + 123457) % 999999999)).padStart(10, '0');
  return {
    ref: `cust-${RUN}-${i}`,
    name: `${FIRST[i % FIRST.length]} ${LAST[Math.floor(i / FIRST.length) % LAST.length]}`,
    phone: `+91 ${phone.slice(0, 5)} ${phone.slice(5)}`,
    message: PROBLEMS[i % PROBLEMS.length], order: 100000 + i,
  };
}

const headers = (key, route) => ({ headers: { 'Content-Type': 'application/json', 'X-API-Key': key }, tags: { name: route }, timeout: '120s' });
const SHOP = __ENV.KEY_SHOP;
const AGENT = __ENV.KEY_AGENT;
const APPROVER = __ENV.KEY_APPROVER;

export function setup() {
  const everyone = [];
  for (let i = 0; i < PEOPLE + STAYING; i++) everyone.push(person(i));
  for (let from = 0; from < everyone.length; from += 10) {
    let left = everyone.slice(from, from + 10);
    for (let attempt = 1; left.length; attempt++) {
      const answers = http.batch(left.map((p) => ['POST', `${APP}/api/v1/company/chat`, JSON.stringify({
        customerRef: p.ref, message: `Hi, I am ${p.name}. ${p.message} It was order ${p.order}. Please call me on ${p.phone}.`,
      }), headers(SHOP, 'chat')]));
      const again = [];
      answers.forEach((r, n) => {
        if (r.status === 200) return;
        if (r.status !== 503 || attempt === 5) throw new Error(`Could not set up ${left[n].ref}: ${r.status} ${r.body}`);
        busy.add(1);                               // "try again shortly": do that, but it is counted and shown
        again.push(left[n]);
      });
      left = again;
    }
  }
  // The shop also trains its small model on all of these messages (Day 16).
  const trained = http.request('POST', `${APP}/api/v1/company/model/train`, '{}', headers(SHOP, 'train'));
  if (trained.status !== 200) throw new Error(`Could not train the model: ${trained.status} ${trained.body}`);
  const ids = {};
  JSON.parse(http.request('GET', `${APP}/api/v1/subjects`, null, headers(AGENT, 'subjects')).body).forEach((s) => { ids[s.externalRef] = s.id; });
  const missing = everyone.filter((p) => !ids[p.ref]);
  if (missing.length) throw new Error(`${missing.length} people are missing after the setup`);
  console.log(`${everyone.length} customers wrote to the shop; ${PEOPLE} of them now ask to be forgotten`);
  return { ids: everyone.slice(0, PEOPLE).map((p) => ids[p.ref]) };
}

/** 503 with Retry-After is a polite "busy, ask again", not a failure. It is counted, and asked again. */
function good(r, what) {
  if (r.status === 503) {
    busy.add(1);
    return false;
  }
  const ok = r.status >= 200 && r.status < 300;
  if (!ok) {
    refused.add(1);
    console.error(`${what}: ${r.status} ${String(r.body).slice(0, 200)}`);
  }
  check(r, { [what]: () => ok });
  return ok;
}

export default function forgetThem(data) {
  const begin = Date.now();
  const mine = [];
  for (let i = __VU - 1; i < PEOPLE; i += USERS) {
    mine.push({ url: `${APP}/api/v1/subjects/${data.ids[i]}/erasure`, next: begin + (i / PEOPLE) * ARRIVE * 1000, wait: 1, state: 'NEW' });
  }
  while (mine.some((m) => m.state !== 'DONE')) {
    mine.filter((m) => m.state !== 'DONE' && Date.now() >= m.next).forEach(step);
    sleep(0.5);
  }
}

/** One look at one person's erasure: ask, approve, or see how far it is. */
function step(m) {
  if (m.state === 'NEW') {
    m.asked = Date.now();
    const r = http.request('POST', m.url, JSON.stringify({ reason: 'Please forget me' }), headers(AGENT, 'request'));
    if (good(r, 'request accepted')) planned(m, JSON.parse(r.body));
    else m.state = r.status === 503 ? 'NEW' : 'DONE';
    if (m.state === 'NEW') m.next = Date.now() + 5000;
    return;
  }
  const r = http.request('GET', m.url, null, headers(AGENT, 'status'));
  m.wait = Math.min(m.wait * 1.5, 5);
  m.next = Date.now() + m.wait * 1000;
  if (Date.now() - m.asked > MAX_WAIT * 1000) {
    unfinished.add(1);
    m.state = 'DONE';
  }
  if (!good(r, 'status answered')) return;
  const s = JSON.parse(r.body);
  if (m.state === 'PLANNING') {
    planned(m, s);
  } else if (s.state === 'BLOCKED') {
    blocked.add(1);
    console.error(`BLOCKED: ${s.blockedReason}`);
    m.state = 'DONE';
  } else if (s.finishedAt) {
    // The server's own clock: polling every few seconds would blur a short time.
    timeToForget.add(Date.parse(s.finishedAt) - Date.parse(s.startedAt));
    s.steps.forEach((x) => stepTime.add(Date.parse(x.finishedAt) - Date.parse(x.startedAt), { step: x.step }));
    finished.add(1);
    check(s, { 'finished without gaps': (x) => x.state === 'COMPLETED', 'has a signed certificate': (x) => !!x.notarized });
    m.state = 'DONE';
  }
}

/** The plan is ready: a second person approves it at once. */
function planned(m, s) {
  if (s.state === 'PLANNING') {
    m.state = 'PLANNING';
    m.next = Date.now() + 2000;
    return;
  }
  if (!m.answered) firstAnswer.add(Date.now() - m.asked);
  m.answered = true;
  m.next = Date.now() + 1000;
  if (s.state !== 'AWAITING_APPROVAL') {          // an approval that seemed lost did arrive
    m.state = 'ERASING';
    return;
  }
  const r = http.request('POST', `${m.url}/approve`, '{}', headers(APPROVER, 'approve'));
  if (good(r, 'approval accepted')) m.state = 'ERASING';
  else m.state = r.status === 503 ? 'PLANNING' : 'DONE';
}

export function handleSummary(data) {
  const m = data.metrics;
  const v = (name) => (m[name] ? m[name].values : {});
  const steps = {};
  STEPS.forEach((s) => { steps[s] = v(`step_time{step:${s}}`); });
  const out = {
    people: PEOPLE, staying: STAYING, arriveSeconds: ARRIVE,
    finished: v('erasures_finished').count || 0, blocked: v('erasures_blocked').count || 0, unfinished: v('erasures_unfinished').count || 0,
    failedRequests: v('requests_failed').count || 0, askedAgain: v('asked_again').count || 0, timeToForget: v('time_to_forget'), timeToPlan: v('time_to_plan'), steps,
    checksFailed: v('checks').fails || 0,
  };
  const s = (ms) => (ms === undefined ? '-' : `${(ms / 1000).toFixed(2)} s`);
  const line = (name, t) => `    ${name.padEnd(22)} ${s(t.med).padStart(10)} ${s(t['p(95)']).padStart(10)} ${s(t.max).padStart(10)}\n`;
  let text = `\n    ${out.finished} of ${PEOPLE} forgotten, ${out.blocked} blocked, ${out.unfinished} not finished, ${out.failedRequests} failed requests, ${out.askedAgain} times "busy, ask again"\n`;
  text += `    ${''.padEnd(22)} ${'median'.padStart(10)} ${'p95'.padStart(10)} ${'slowest'.padStart(10)}\n`;
  text += line('time to forget', out.timeToForget) + line('time to the plan', out.timeToPlan);
  STEPS.forEach((n) => { text += line(n, steps[n]); });
  return { stdout: `${text}\nRESULT ${JSON.stringify(out)}\n` };
}
