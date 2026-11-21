// Minimal keep-alive HTTP load generator for read-only endpoint measurement.
// Usage: node loadgen.mjs <url> <concurrency> <durationSeconds> [warmupSeconds]
import http from 'node:http';

const [url, concArg, durArg, warmArg] = process.argv.slice(2);
const concurrency = Number(concArg || 8);
const durationSec = Number(durArg || 10);
const warmupSec = Number(warmArg || 1);

const agent = new http.Agent({ keepAlive: true, maxSockets: concurrency, maxFreeSockets: concurrency });
let lat = [], ok = 0, fail = 0, bytes = 0, stop = false;
const statusCounts = new Map();

function once() {
  return new Promise((resolve) => {
    const t0 = process.hrtime.bigint();
    const req = http.get(url, { agent }, (res) => {
      let len = 0;
      res.on('data', (c) => { len += c.length; });
      res.on('end', () => {
        const ms = Number(process.hrtime.bigint() - t0) / 1e6;
        statusCounts.set(res.statusCode, (statusCounts.get(res.statusCode) || 0) + 1);
        if (res.statusCode >= 200 && res.statusCode < 400) { ok++; lat.push(ms); bytes += len; }
        else fail++;
        resolve();
      });
    });
    req.on('error', () => { fail++; resolve(); });
    req.setTimeout(60000, () => { req.destroy(); fail++; resolve(); });
  });
}

async function worker() { while (!stop) await once(); }

function pct(arr, p) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  return s[Math.min(s.length - 1, Math.ceil(s.length * p) - 1)];
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const runner = (async () => {
  // warmup
  let t = Date.now();
  const warmDeadline = t + warmupSec * 1000;
  const warmStop = async () => { while (Date.now() < warmDeadline) { await Promise.all(Array.from({ length: concurrency }, () => once())); } };
  await warmStop();
  // reset counters
  lat = []; ok = 0; fail = 0; bytes = 0; statusCounts.clear();
  const start = Date.now();
  stop = false;
  const workers = Array.from({ length: concurrency }, () => worker());
  await sleep(durationSec * 1000);
  stop = true;
  await Promise.all(workers);
  const elapsed = (Date.now() - start) / 1000;
  const total = lat.length + fail;
  console.log(JSON.stringify({
    url, concurrency, windowSec: Number(elapsed.toFixed(2)),
    total, ok, fail,
    rps: Number((total / elapsed).toFixed(2)),
    p50: Number(pct(lat, 0.5).toFixed(1)),
    p95: Number(pct(lat, 0.95).toFixed(1)),
    p99: Number(pct(lat, 0.99).toFixed(1)),
    mean: Number((lat.reduce((a, b) => a + b, 0) / (lat.length || 1)).toFixed(1)),
    max: Number((lat.length ? Math.max(...lat) : 0).toFixed(1)),
    avgKB: Number(((bytes / (lat.length || 1)) / 1024).toFixed(1)),
    statuses: Object.fromEntries(statusCounts),
  }));
  agent.destroy();
  process.exit(0);
})();
