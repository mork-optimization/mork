import { reviewFixture, scopeFixture } from '../src/app/testing/autollm-review-fixture.mts';
import { pathToFileURL } from 'node:url';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { access, mkdtemp, readFile, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { extname, join, resolve } from 'node:path';

// Production-bundle smoke test, using Chromium's native CDP and no extra npm dependencies.
// MORK_MONITOR_URL optionally tests a running real standard-experiment backend instead.
const artifacts = await mkdtemp(join(tmpdir(), 'mork-normal-browser-'));
const root = resolve(process.env.MORK_STATIC_ROOT ?? 'dist');
const candidates = [
  process.env.MORK_BROWSER,
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  `${process.env.HOME}/Library/Caches/ms-playwright/chromium_headless_shell-1228/chrome-headless-shell-mac-arm64/chrome-headless-shell`,
].filter(Boolean);
let executable;
for (const candidate of candidates) {
  try {
    await access(candidate);
    executable = candidate;
    break;
  } catch {}
}
assert.ok(executable, 'Chromium is required. Set MORK_BROWSER to its executable.');

const datasetMutations = [];
const datasetReview = {
  digest: 'a'.repeat(64),
  name: 'Reusable browser dataset',
  repository: '/repo',
  artifact: 'target/app.jar',
  training: ['train-only'],
  comparison: ['test-only'],
  hashes: {},
  aliases: {},
  provenance: { basis: 'Historical screening fixture' },
};
const datasetEntry = {
  id: datasetReview.digest,
  name: datasetReview.name,
  approvedAt: '2026-11-04T00:00:00Z',
  artifact: datasetReview.artifact,
  trainingPath: '/repo/.mork/datasets/saved/training.index',
  comparisonPath: '/repo/.mork/datasets/saved/comparison.index',
  trainingCount: 1,
  comparisonCount: 1,
  overlap: 0,
  review: datasetReview,
  files: {},
};
const counts = { planned: 6, pending: 0, running: 0, succeeded: 5, failed: 1, cancelled: 0 };
const status = {
  runId: 'browser-run',
  revision: 1,
  phase: 'RUNNING',
  startedAt: Date.now() - 20000,
  endedAt: null,
  elapsedMillis: 20000,
  currentExperiment: 'Browser experiment',
  objectives: { Cost: 'MINIMIZE', Quality: 'MAXIMIZE' },
  counts: { planned: 72, pending: 50, running: 1, succeeded: 20, failed: 1, cancelled: 0 },
  instances: 12,
  completedInstances: 3,
  runningInstances: 1,
  algorithms: 24,
  completedAlgorithms: 6,
  runningAlgorithms: 1,
  experiments: [{ name: 'Browser experiment', counts, instances: 12, completedInstances: 3 }],
  issueCount: 1,
};
const instances = Array.from({ length: 12 }, (_, index) => ({
  id: 'instance-' + index,
  experimentName: status.currentExperiment,
  instanceName: 'Instance ' + index,
  counts,
  references: { Cost: 1, Quality: 10 },
  algorithms: 2,
  completedAlgorithms: 2,
  finalized: true,
  revision: 1,
}));
const resultRows = instances.flatMap((instance) =>
  ['Algorithm A', 'Algorithm B'].flatMap((algorithmName, algorithm) =>
    Array.from({ length: 3 }, (_, i) => ({
      resultId: `${instance.id}-${algorithm}-${i}`,
      instanceId: instance.id,
      experimentName: instance.experimentName,
      instanceName: instance.instanceName,
      algorithmName,
      ordinal: i + 1,
      iteration: 'rep-' + (i + 1),
      seed: 100 + i,
      state: algorithm === 0 && i === 1 ? 'FAILED' : 'SUCCEEDED',
      objectives:
        algorithm === 0 && i === 1 ? {} : { Cost: 2 + algorithm + i, Quality: 8 - algorithm - i },
      properties: { fixture: true },
      executionTime: 2000000 + i * 1000000,
      timeToBest: 1000000,
      startedAt: 1,
      endedAt: 2,
    })),
  ),
);
const issue = {
  id: 1,
  timestamp: Date.now(),
  severity: 'ERROR',
  scope: 'COMPUTATION',
  exceptionType: 'IllegalStateException',
  message: 'Fixture computation failed',
  resultId: 'instance-0-0-1',
  experimentName: status.currentExperiment,
  instanceName: 'Instance 0',
  algorithmName: 'Algorithm A',
  iteration: 'rep-2',
  seed: 101,
};
const manifest = {
  runId: status.runId,
  artifacts: [
    {
      id: 'artifact-1',
      filename: 'result.csv',
      experimentName: status.currentExperiment,
      resultId: 'instance-0-0-0',
      size: 7,
      modifiedAt: Date.now(),
    },
  ],
};
function statistics(values, mode, reference) {
  const sorted = [...values].sort((a, b) => a - b),
    n = sorted.length;
  const quantile = (fraction) => {
    const x = (n - 1) * fraction,
      low = Math.floor(x);
    return sorted[low] + (sorted[Math.ceil(x)] - sorted[low]) * (x - low);
  };
  const best = mode === 'MINIMIZE' ? sorted[0] : sorted[n - 1],
    mean = sorted.reduce((a, b) => a + b, 0) / n;
  const gap = reference === null ? null : mode === 'MINIMIZE' ? best - reference : reference - best;
  return {
    count: n,
    best,
    mean,
    median: quantile(0.5),
    standardDeviation: Math.sqrt(sorted.reduce((a, v) => a + (v - mean) ** 2, 0) / (n - 1)),
    lowerQuartile: quantile(0.25),
    upperQuartile: quantile(0.75),
    worst: mode === 'MINIMIZE' ? sorted[n - 1] : sorted[0],
    absoluteGap: gap,
    percentageGap: gap === null ? null : (gap / Math.abs(reference)) * 100,
  };
}
function detail(id, objective) {
  const instance = instances.find((item) => item.id === id),
    results = resultRows.filter((row) => row.instanceId === id);
  return {
    runId: status.runId,
    revision: instance.revision,
    instance,
    objective,
    results,
    resultCount: results.length,
    sampled: false,
    algorithms: ['Algorithm A', 'Algorithm B'].map((name) => {
      const rows = results.filter((row) => row.algorithmName === name && row.state === 'SUCCEEDED');
      rows.sort((a, b) =>
        status.objectives[objective] === 'MINIMIZE'
          ? a.objectives[objective] - b.objectives[objective]
          : b.objectives[objective] - a.objectives[objective],
      );
      return {
        name,
        counts,
        objective: statistics(
          rows.map((row) => row.objectives[objective]),
          status.objectives[objective],
          instance.references[objective],
        ),
        runtimeMillis: statistics(
          rows.map((row) => row.executionTime / 1000000),
          'MINIMIZE',
          null,
        ),
        timeToBestMillis: statistics(
          rows.map(() => 1),
          'MINIMIZE',
          null,
        ),
        bestResultId: rows[0].resultId,
      };
    }),
  };
}
const requests = [],
  sockets = new Set();
let server,
  head = 0,
  unavailable = false,
  autollmMode = false,
  comparisonPoll = 0;
const recoveryMutations = [];
const comparisonPaths = [0, 1].map(
  (index) =>
    `/home/ubuntu/mork-autollm/campaigns/comparison-fixture/data/comparison/0000000${index}/n250w200.00${index + 1}.txt`,
);
const fixtureLogLines = Array.from(
  { length: 10000 },
  (_, index) => `Log line ${index + 1}: experiment output`,
);
const fixtureLog = fixtureLogLines.join('\n') + '\n';
const comparisonConfig = {
  project: {
    repository: '/fixture',
    ref: 'fixed',
    buildCommand: ['./mvnw', 'verify'],
    artifact: 'project.jar',
    runArguments: [],
  },
  workspace: '/fixture/work',
  trials: 1,
  seed: 1234,
  maxParameters: 299,
  sotaFile: '/sota.json',
  initialConfigurationsFile: null,
  trainingPath: '/train.index',
  comparisonPath: '/test.index',
  generation: { agent: 'CODEX', executable: 'codex', model: 'fixture-model', maxConcurrentSessions: 1 },
  preparation: { probeDurationMillis: 1000, pilotDurationMillis: 1000, maxRepairs: 1 },
  tuning: {
    evaluations: 10000,
    ignoreInitialMillis: 10000,
    intervalDurationMillis: 50000,
    logScaleArea: true,
  },
  comparison: { repetitions: 30, timeLimitMillis: 10000 },
  execution: { target: 'LOCAL', workers: 16, heap: '2g' },
};
const approvalMutations = [],
  scopeEdits = [];
const approval = reviewFixture();
approval.id = 'comparison-fixture';
const finalInstances = Array.from({ length: 448 }, (_, i) => `case-${i}.txt`);
const exclusions = Object.fromEntries(
  Array.from({ length: 95 }, (_, i) => [`trivial-${i}.txt`, 'Screened out as trivial']),
);
const scope = { ...scopeFixture(), id: approval.id };
const comparisonCampaign = {
  id: 'comparison-fixture',
  status: 'RUNNING',
  createdAt: new Date().toISOString(),
  config: comparisonConfig,
  versions: {},
  poolRevision: 1,
  targets: {},
  trials: [
    {
      number: 1,
      status: 'COMPARISON',
      tuningSeed: 1234,
      repairTurns: 0,
      attempts: [
        ['GENERATION', 0, 10, 'SUCCEEDED'],
        ['LOCAL_PREPARATION', 10, 20, 'FAILED'],
        ['REPAIR', 25, 35, 'SUCCEEDED'],
        ['LOCAL_PREPARATION', 35, 45, 'SUCCEEDED'],
        ['PREPARATION', 45, 60, 'SUCCEEDED'],
        ['TUNING', 60, 160, 'SUCCEEDED'],
        ['WINNER_EXPORT', 160, 165, 'SUCCEEDED'],
        ['COMPARISON', 165, null, 'RUNNING'],
      ].map(([stage, start, end, status], index) => ({
        number: index + 1,
        stage,
        status,
        directory: `attempt-${index + 1}`,
        failure: null,
        startedAt: new Date(Date.now() - 180000 + start * 1000).toISOString(),
        finishedAt: end === null ? null : new Date(Date.now() - 180000 + end * 1000).toISOString(),
      })),
      winner: { algorithm: 'GeneratedNew', parameter: 4 },
    },
  ],
};
function compactCampaign() {
  return {
    ...comparisonCampaign,
    failure: null,
    trials: comparisonCampaign.trials.map((trial) => ({
      ...trial,
      winner: null,
      failure: null,
      attempts: trial.attempts.map((attempt) => ({
        ...attempt,
        failure: null,
        codexEvidence: null,
      })),
    })),
  };
}
const comparisonCurves = [];
for (const [instanceIndex, instance] of comparisonPaths.entries()) {
  for (const [algorithmIndex, algorithm] of ['SOTA', 'IraceProposal'].entries()) {
    for (let iteration = 0; iteration < 30; iteration++) {
      const final = 865 + iteration * 0.03 + algorithmIndex * 0.07 + instanceIndex * 40;
      comparisonCurves.push({
        instance,
        instanceId: `instance-${instanceIndex}`,
        algorithm,
        iteration: String(iteration),
        curves: {
          Cost: [
            { instant: 0, value: 940 + iteration },
            { instant: 20e6, value: 900 + iteration * 0.1 },
            { instant: 100e6, value: 880 + iteration * 0.1 },
            { instant: 600e6, value: final + 2 },
            { instant: 1500e6, value: final + 0.1 },
            { instant: 2200e6, value: final },
          ],
          Signed: [
            { instant: 0, value: 0 },
            { instant: 100e6, value: -1 - iteration },
          ],
        },
      });
    }
  }
}
const page = (items, query) => ({
  runId: status.runId,
  revision: status.revision,
  total: items.length,
  offset: Number(query.get('offset') ?? 0),
  limit: Number(query.get('limit') ?? 25),
  items: items.slice(
    Number(query.get('offset') ?? 0),
    Number(query.get('offset') ?? 0) + Number(query.get('limit') ?? 25),
  ),
});
function frame(socket, text) {
  const body = Buffer.from(text),
    header =
      body.length < 126
        ? Buffer.from([0x81, body.length])
        : Buffer.from([0x81, 126, body.length >> 8, body.length & 255]);
  socket.write(Buffer.concat([header, body]));
}
function notify(type) {
  head++;
  for (const socket of sockets)
    if (socket.subscription)
      frame(
        socket,
        `MESSAGE\nsubscription:${socket.subscription}\nmessage-id:${head}\ndestination:/topic/events\n\n${JSON.stringify({ eventLogId: 'browser-log', eventId: head, type, timestamp: Date.now(), workerName: 'fixture', payload: {} })}\0`,
      );
}
if (!process.env.MORK_MONITOR_URL) {
  server = createServer(async (request, response) => {
    const url = new URL(request.url, 'http://fixture');
    requests.push(url);
    let body;
    if (url.pathname === '/api/monitor/status')
      body = { mode: autollmMode ? 'AUTOLLM' : 'STANDARD', eventLogId: 'browser-log' };
    else if (autollmMode && url.pathname.startsWith('/api/autollm/')) {
      const path = url.pathname.slice('/api/autollm/'.length);
      if (path === 'datasets/preview') body = datasetReview;
      else if (path === 'datasets' && request.method === 'POST') {
        let payload = '';
        for await (const chunk of request) payload += chunk;
        datasetMutations.push(JSON.parse(payload));
        body = datasetEntry;
      } else if (path === 'datasets') body = [datasetEntry];
      else if (path === `datasets/${datasetEntry.id}`) body = datasetEntry;
      else if (path === 'defaults') body = comparisonConfig;
      else if (path === 'campaign-picker')
        body = {
          active: comparisonCampaign.status === 'DRAFT' ? '' : comparisonCampaign.id,
          campaigns: [
            {
              id: comparisonCampaign.id,
              createdAt: comparisonCampaign.createdAt,
              status: comparisonCampaign.status,
            },
          ],
          selected: compactCampaign(),
        };
      else if (path === 'objectives') body = { Cost: 'MINIMIZE', Quality: 'MAXIMIZE' };
      else if (path === 'campaigns/comparison-fixture') body = comparisonCampaign;
      else if (path === 'campaigns' && request.method === 'POST') {
        comparisonCampaign.id = approval.id = scope.id = 'fresh-campaign';
        comparisonCampaign.trials = Array.from({ length: approval.trials }, (_, i) => ({
          number: i + 1,
          status: 'PENDING',
          attempts: [],
          repairTurns: 0,
        }));
        body = { id: comparisonCampaign.id };
      } else if (path.endsWith('/status')) body = compactCampaign();
      else if (path.endsWith('/baseline-check')) {
        comparisonCampaign.config = {
          ...comparisonConfig,
          trainingPath: '/pinned/train.index',
          comparisonPath: '/pinned/finals.index',
        };
        comparisonCampaign.baselineCommit = approval.commit;
        body = { ready: true, qualifiedTargets: ['local'], failedTargets: [] };
      } else if (path.endsWith('/final-scope') && request.method === 'PUT') {
        let payload = '';
        for await (const chunk of request) payload += chunk;
        scopeEdits.push(JSON.parse(payload));
        comparisonCampaign.id = approval.id = 'expanded-campaign';
        approval.digest = 'c'.repeat(64);
        approval.changes = [
          'Final comparison expands from 448 to 543 cases. Training is unchanged.',
        ];
        Object.assign(approval.dataset, {
          mode: 'INCLUDED',
          testing: 543,
          outsideTraining: 475,
          includedTrivial: 95,
        });
        approval.pairs = 162900;
        approval.solverRuns = 325800;
        approval.text = 'Expanded TSPTW · 162,900 pairs · 325,800 solver runs';
        approval.comparisonHours = 905;
        body = { id: comparisonCampaign.id };
      } else if (path.endsWith('/report')) {
        body = {
          requestId: 'report-request',
          state: 'SUCCEEDED',
          snapshotAt: '2026-11-04T00:00:00Z',
          selection: { objective: 'Cost', mode: 'MINIMIZE' },
          objectives: { Cost: 'MINIMIZE' },
          path: 'reports/report.html',
          failure: null,
          exportFailure: null,
        };
      } else if (path.endsWith('/final-scope') && request.method === 'GET') {
        body = scope;
      } else if (path.endsWith('/proposal')) {
        body =
          url.searchParams.get('view') === 'review'
            ? approval
            : {
                digest: approval.digest,
                configuration: comparisonConfig,
                comparisonLimits: Object.fromEntries(finalInstances.map((path) => [path, 10000])),
                differences: [],
                generation: approval.generation,
                training: finalInstances.slice(0, 68),
                testing: finalInstances,
                screening: { excluded: exclusions },
                targets: approval.targets,
              };
      } else if (request.method === 'POST' && path.endsWith('/approve')) {
        let payload = '';
        for await (const chunk of request) payload += chunk;
        approvalMutations.push({ action: 'approve', body: JSON.parse(payload) });
        body = { id: approval.id, digest: approval.digest, accepted: true };
      } else if (request.method === 'POST' && path.endsWith('/start')) {
        let payload = '';
        for await (const chunk of request) payload += chunk;
        approvalMutations.push({ action: 'start', body: JSON.parse(payload) });
        comparisonCampaign.status = 'RUNNING';
        body = { id: comparisonCampaign.id, status: 'RUNNING', operation: 'start', accepted: true };
      } else if (path === 'screenings') body = { active: '', jobs: [] };
      else if (path.endsWith('/recovery') || path.endsWith('/observation')) {
        const action = (allowed) => ({
          allowed,
          reason: allowed ? null : 'Work is already active',
          effect: 'Preserve saved evidence and checkpoints',
        });
        const recovery = {
          resumeCampaign: action(false),
          targets: {},
          trials: Object.fromEntries(
            comparisonCampaign.trials.map((trial) => [
              trial.number,
              {
                resume: action(trial.status === 'BLOCKED'),
                fail: action(trial.status === 'BLOCKED'),
              },
            ]),
          ),
        };
        body = path.endsWith('/recovery')
          ? recovery
          : {
              recovery,
              errors: {},
              trials: comparisonCampaign.trials.map(({ number, status }) => ({
                number,
                progress: { status, infrastructureRetries: 0, repairTurns: 0 },
              })),
            };
      } else if (request.method === 'POST' && /\/trials\/2\/(fail|resume)$/.test(path)) {
        let payload = '';
        for await (const chunk of request) payload += chunk;
        recoveryMutations.push({ path, body: JSON.parse(payload || '{}') });
        comparisonCampaign.trials[1].status = path.endsWith('/fail') ? 'FAILED' : 'STARTING';
        body = {
          id: comparisonCampaign.id,
          status: comparisonCampaign.status,
          operation: path.endsWith('/fail') ? 'failTrial' : 'resumeTrial',
          accepted: true,
        };
      } else if (path.endsWith('/progress'))
        body = { status: 'COMPARISON', infrastructureRetries: 0, repairTurns: 0 };
      else if (path === `campaigns/${comparisonCampaign.id}/comparison`) {
        const measurement = (mean) => ({
          objective: { count: 30, mean, median: mean, best: mean - 1, standardDeviation: 1 },
          executionTimeMillis: { mean: 1000 },
          timeToOwnBestMillis: { mean: 500 },
        });
        const full = {
          subset: 'All final',
          scheduled: 60,
          returned: 60,
          valid: 60,
          invalid: 0,
          missing: 0,
          sotaMean: 100,
          proposalMean: 95,
        };
        const partial = { ...full, returned: 59, valid: 57, invalid: 2, missing: 1 };
        body = {
          campaignId: comparisonCampaign.id,
          objective: url.searchParams.get('objective'),
          coverage: {
            objective: url.searchParams.get('objective'),
            totals: [
              { ...full, scheduled: 120, returned: 119, valid: 117, invalid: 2, missing: 1 },
              { subset: 'Retained', scheduled: null },
              { subset: 'Trivial', scheduled: null },
              { ...full, subset: 'Outside training' },
            ],
            byTrial: { 1: [full], 2: [partial] },
          },
          mode: url.searchParams.get('mode'),
          checkedAt: new Date().toISOString(),
          reference: 'Host-matched SOTA; equal instance weights',
          ranking: [],
          rankingMethod: 'NONE',
          excluded: {},
          trials: [
            {
              trial: 1,
              targetId: 'local',
              repetitions: 30,
              journal: 'events.jsonl',
              wins: 2,
              ties: 0,
              losses: 0,
              undefinedPercentages: 0,
              meanImprovementPercent: 5,
              instances: comparisonPaths.map((instance, index) => ({
                instance,
                instanceId: `instance-${index}`,
                sota: measurement(100),
                proposal: measurement(95),
                difference: -5,
                improvementPercent: 5,
                outcome: 'WIN',
              })),
            },
          ],
        };
      } else if (path.endsWith('/comparison'))
        body = {
          counts: { SOTA: { SUCCEEDED: 60 }, IraceProposal: { SUCCEEDED: 60 } },
          pollCount: ++comparisonPoll,
          instances: comparisonPaths.map((instance, index) => ({
            instance,
            instanceId: `instance-${index}`,
            counts: { SOTA: { SUCCEEDED: 30 }, IraceProposal: { SUCCEEDED: 30 } },
          })),
        };
      else if (path.endsWith('/curves'))
        body = {
          sampled: true,
          curves: comparisonCurves.filter(
            (row) => row.instanceId === url.searchParams.get('instanceId'),
          ),
        };
      else if (path.endsWith('/artifacts'))
        body = [
          { path: 'attempt/stdout.log', size: Buffer.byteLength(fixtureLog), sha256: 'fixture' },
        ];
      else if (path.endsWith('/preview')) {
        const lines = Number(url.searchParams.get('lines'));
        body = {
          text: fixtureLogLines.slice(-lines).join('\n') + '\n',
          lineCount: lines,
          sizeBytes: Buffer.byteLength(fixtureLog),
          truncated: true,
          byteLimited: false,
        };
      } else if (path.endsWith('/artifact')) {
        response
          .writeHead(200, {
            'Content-Type': 'application/octet-stream',
            'Content-Disposition': 'attachment; filename="stdout.log"',
          })
          .end(fixtureLog);
        return;
      } else body = [];
    } else if (url.pathname === '/lastevent')
      body = { eventLogId: 'browser-log', lastEventId: head };
    else if (url.pathname === '/events')
      body = {
        eventLogId: 'browser-log',
        lastEventId: head,
        from: Number(url.searchParams.get('from')),
        to: Number(url.searchParams.get('to')),
        events: [],
      };
    else if (url.pathname === '/api/experiments/status') {
      if (unavailable) {
        response.writeHead(503).end();
        return;
      }
      body = status;
    } else if (url.pathname === '/api/experiments/instances')
      body = page(
        instances.filter((row) =>
          row.instanceName
            .toLowerCase()
            .includes((url.searchParams.get('search') ?? '').toLowerCase()),
        ),
        url.searchParams,
      );
    else if (url.pathname.startsWith('/api/experiments/instances/'))
      body = detail(url.pathname.split('/').at(-1), url.searchParams.get('objective'));
    else if (url.pathname === '/api/experiments/results')
      body = page(
        resultRows.filter(
          (row) =>
            (!url.searchParams.get('state') || row.state === url.searchParams.get('state')) &&
            (!url.searchParams.get('instanceId') ||
              row.instanceId === url.searchParams.get('instanceId')),
        ),
        url.searchParams,
      );
    else if (url.pathname.startsWith('/api/experiments/results/')) {
      const result = resultRows.find((row) => row.resultId === url.pathname.split('/').at(-1));
      body = {
        runId: status.runId,
        revision: status.revision,
        result,
        rendering: { state: 'UNSUPPORTED', rendererId: null, data: {} },
        issues: result.resultId === issue.resultId ? [issue] : [],
      };
    } else if (url.pathname === '/api/experiments/issues') body = page([issue], url.searchParams);
    else if (url.pathname === '/api/experiments/artifacts') body = manifest;
    if (body) {
      response.setHeader('Content-Type', 'application/json');
      response.end(JSON.stringify(body));
      return;
    }
    try {
      const path = url.pathname === '/' ? '/index.html' : url.pathname;
      const content = await readFile(join(root, path));
      response.setHeader(
        'Content-Type',
        {
          '.html': 'text/html',
          '.js': 'application/javascript',
          '.css': 'text/css',
          '.svg': 'image/svg+xml',
        }[extname(path)] ?? 'application/octet-stream',
      );
      response.end(content);
    } catch {
      response.writeHead(404).end();
    }
  });
  server.on('upgrade', (request, socket) => {
    requests.push(new URL(request.url, 'http://fixture'));
    const accept = createHash('sha1')
      .update(request.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11')
      .digest('base64');
    socket.write(
      `HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\nSec-WebSocket-Protocol: v12.stomp\r\n\r\n`,
    );
    sockets.add(socket);
    socket.on('close', () => sockets.delete(socket));
    socket.on('error', () => {});
    let buffered = Buffer.alloc(0);
    socket.on('data', (chunk) => {
      buffered = Buffer.concat([buffered, chunk]);
      while (buffered.length >= 2) {
        const opcode = buffered[0] & 15,
          masked = buffered[1] & 128;
        let length = buffered[1] & 127,
          start = 2;
        if (length === 126) {
          if (buffered.length < 4) return;
          length = buffered.readUInt16BE(2);
          start = 4;
        }
        if (length === 127) {
          socket.destroy();
          return;
        } // Fixture messages are bounded below 64 KB.
        const mask = masked ? buffered.subarray(start, start + 4) : null;
        if (masked) start += 4;
        if (buffered.length < start + length) return;
        const body = Buffer.from(buffered.subarray(start, start + length));
        buffered = buffered.subarray(start + length);
        if (mask) for (let i = 0; i < body.length; i++) body[i] ^= mask[i % 4];
        if (opcode === 8) {
          socket.end();
          return;
        }
        const text = body.toString();
        if (process.env.MORK_BROWSER_DEBUG) console.log('STOMP fixture:', JSON.stringify(text));
        if (text.startsWith('CONNECT') || text.startsWith('STOMP'))
          frame(socket, 'CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\0');
        if (text.startsWith('SUBSCRIBE')) socket.subscription = text.match(/\nid:([^\n]+)/)?.[1];
        if (text.startsWith('DISCONNECT')) socket.end();
      }
    });
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
}
const address = process.env.MORK_MONITOR_URL ?? `http://127.0.0.1:${server.address().port}`;
const browser = spawn(executable, [
  '--headless=new',
  '--no-sandbox',
  '--remote-debugging-port=0',
  `--user-data-dir=${artifacts}/profile`,
  'about:blank',
]);
let ws;
try {
  const debug = await new Promise((resolve, reject) => {
    let stderr = '';
    browser.stderr.on('data', (chunk) => {
      stderr += chunk;
      const match = stderr.match(/DevTools listening on (ws:\/\/\S+)/);
      if (match) resolve(match[1]);
    });
    browser.on('error', reject);
    browser.on('exit', (code) => reject(new Error(`Browser exited ${code}: ${stderr}`)));
    setTimeout(() => reject(new Error(`Browser startup timed out: ${stderr}`)), 15000).unref();
  });
  const targets = await (await fetch(`http://127.0.0.1:${new URL(debug).port}/json/list`)).json();
  ws = new WebSocket(targets.find((target) => target.type === 'page').webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve, { once: true });
    ws.addEventListener('error', reject, { once: true });
  });
  let sequence = 0;
  const pending = new Map(),
    errors = [];
  ws.addEventListener('message', ({ data }) => {
    const message = JSON.parse(data);
    if (message.id) {
      const promise = pending.get(message.id);
      pending.delete(message.id);
      message.error
        ? promise.reject(new Error(JSON.stringify(message.error)))
        : promise.resolve(message.result);
    } else if (message.method === 'Runtime.exceptionThrown')
      errors.push(message.params.exceptionDetails);
    else if (message.method === 'Runtime.consoleAPICalled' && message.params.type === 'error')
      errors.push(message.params.args);
  });
  const send = (method, params = {}) =>
    new Promise((resolve, reject) => {
      const id = ++sequence;
      pending.set(id, { resolve, reject });
      ws.send(JSON.stringify({ id, method, params }));
    });
  const evaluate = async (expression) => {
    const result = await send('Runtime.evaluate', {
      expression,
      returnByValue: true,
      awaitPromise: true,
    });
    if (result.exceptionDetails) throw new Error(JSON.stringify(result.exceptionDetails));
    return result.result.value;
  };
  const waitFor = async (expression) => {
    const deadline = Date.now() + 15000;
    while (Date.now() < deadline) {
      if (await evaluate(`(()=>{try{return Boolean(${expression})}catch{return false}})()`)) return;
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
    console.error(
      JSON.stringify({
        errors,
        requests: requests.map((url) => url.pathname),
        page: await evaluate(
          '({text:document.body.textContent, html:document.documentElement.outerHTML.slice(-2000), url:location.href,ready:document.readyState})',
        ),
      }),
    );
    throw new Error(`Timed out: ${expression}`);
  };
  const clickText = (selector, text) =>
    evaluate(
      `Array.from(document.querySelectorAll(${JSON.stringify(selector)})).find(el => el.textContent.trim() === ${JSON.stringify(text)}).click()`,
    );
  await send('Runtime.enable');
  await send('Page.enable');
  await send('Emulation.setDeviceMetricsOverride', {
    width: 1440,
    height: 1000,
    deviceScaleFactor: 1,
    mobile: false,
  });
  await send('Page.navigate', { url: address });
  await waitFor(`document.querySelectorAll('.highcharts-root').length === 4`);
  await waitFor(
    `Array.from(document.querySelectorAll('.highcharts-container')).every(el => getComputedStyle(el).colorScheme === 'light')`,
  );
  assert.equal(await evaluate(`document.querySelectorAll('mat-progress-bar').length`), 3);
  await waitFor(`document.querySelector('mat-chip').textContent.trim() === 'Live'`);
  await writeFile(
    join(artifacts, 'desktop.png'),
    Buffer.from(
      (await send('Page.captureScreenshot', { captureBeyondViewport: true })).data,
      'base64',
    ),
  );
  if (server) {
    assert.ok(
      await evaluate(
        `document.querySelector('.highcharts-boxplot-series .highcharts-point') !== null`,
      ),
      'boxplot module loaded',
    );
    await waitFor(
      `document.querySelector('.highcharts-boxplot-box').getBoundingClientRect().height > 1`,
    );
    assert.equal(
      await evaluate(
        `document.querySelectorAll('.highcharts-series-group .highcharts-scatter-series .highcharts-point').length`,
      ),
      5,
      'all successful runtime samples render',
    );
    await waitFor(`document.querySelectorAll('.reference-line').length === 4`);
    assert.ok(
      await evaluate(
        `Array.from(document.querySelectorAll('.reference-line')).every(line => line.getAttribute('stroke') === '#d32f2f' && line.getBoundingClientRect().width > 1 && getComputedStyle(line).visibility !== 'hidden')`,
      ),
      'all four charts render the red reference outside the observed scores',
    );
    const referenceToggle = '.reference-toggle input[type=checkbox]';
    await evaluate(`document.querySelector(${JSON.stringify(referenceToggle)}).click()`);
    await waitFor(`document.querySelectorAll('.reference-line').length === 0`);
    await evaluate(`document.querySelector('.summary mat-select').click()`);
    await waitFor(`document.querySelectorAll('mat-option').length === 2`);
    await evaluate(
      `Array.from(document.querySelectorAll('mat-option')).find(el => el.textContent.includes('Quality')).click()`,
    );
    await waitFor(
      `document.querySelector('.summary mat-select').textContent.includes('Quality') && Array.from(document.querySelectorAll('.highcharts-axis-title')).some(el => el.textContent.includes('Quality'))`,
    );
    assert.ok(requests.some((url) => url.searchParams.get('objective') === 'Quality'));
    await waitFor(
      `document.querySelector('.reference-toggle').textContent.includes('Quality: 10')`,
    );
    assert.equal(
      await evaluate(`document.querySelector(${JSON.stringify(referenceToggle)}).checked`),
      false,
      'reference visibility survives objective changes',
    );
    assert.equal(await evaluate(`document.querySelectorAll('.reference-line').length`), 0);
    await evaluate(`document.querySelector(${JSON.stringify(referenceToggle)}).click()`);
    await waitFor(`document.querySelectorAll('.reference-line').length === 4`);
    assert.ok(
      await evaluate(
        `Array.from(document.querySelectorAll('.reference-line')).every(line => line.getBoundingClientRect().width > 1 && getComputedStyle(line).visibility !== 'hidden')`,
      ),
      'the maximization reference is visible above all observed scores',
    );
    await clickText('.browser tbody button', 'Instance 11');
    await waitFor(`document.querySelector('.detail-title').textContent.includes('Instance 11')`);
    await waitFor(`document.querySelectorAll('.reference-line').length === 4`);
    await clickText('[role=tab]', 'Results');
    await waitFor(`document.body.textContent.includes('Repetition result ledger')`);
    await evaluate(
      `Array.from(document.querySelectorAll('mat-select')).find(el => el.closest('mat-form-field').textContent.includes('Outcome')).click()`,
    );
    await waitFor(
      `Array.from(document.querySelectorAll('mat-option')).some(el => el.textContent.trim() === 'failed')`,
    );
    await clickText('mat-option', 'failed');
    await waitFor(`document.querySelectorAll('.browser tbody tr').length === 12`);
    await evaluate(`document.querySelector('.browser tbody button').click()`);
    await waitFor(
      `document.querySelector('app-solution-renderer').textContent.includes('Fixture computation failed')`,
    );
    await clickText('.result-heading button', 'Close');
    await clickText('[role=tab]', 'Issues');
    await waitFor(`document.querySelector('.issue')`);
    await clickText('button', 'Mark issues seen');
    await waitFor(`!document.body.textContent.includes('unseen issues')`);
    await clickText('[role=tab]', 'Artifacts');
    await waitFor(`document.querySelector('a[href*="artifact-1"]')`);
    for (const socket of sockets) socket.destroy();
    await waitFor(`document.querySelector('mat-chip').textContent.trim() === 'Live'`);
    unavailable = true;
    await clickText('[role=tab]', 'Diagnostics');
    await clickText('button', 'Reconnect / refresh');
    await waitFor(`document.querySelector('[role=alert]')`);
    unavailable = false;
    await clickText('button', 'Retry now');
    await waitFor(`!document.querySelector('[role=alert]')`);
    status.revision++;
    status.phase = 'COMPLETED_WITH_ERRORS';
    status.counts = {
      planned: 72,
      pending: 0,
      running: 0,
      succeeded: 60,
      failed: 12,
      cancelled: 0,
    };
    status.completedInstances = 12;
    status.completedAlgorithms = 24;
    status.runningInstances = 0;
    status.runningAlgorithms = 0;
    notify('CustomEvent');
    await waitFor(
      `document.querySelector('.phase').textContent.toLowerCase().includes('completed with errors')`,
    );
    await clickText('[role=tab]', 'Overview');
    await waitFor(`document.querySelectorAll('.highcharts-root').length === 4`);
  } else {
    const statusResponse = await (await fetch(address + '/api/experiments/status')).json();
    assert.ok(statusResponse.runId);
    assert.ok(statusResponse.counts.succeeded > 0);
    const files = await (
      await fetch(address + `/api/experiments/artifacts?runId=${statusResponse.runId}`)
    ).json();
    assert.ok(files.artifacts.length > 0, 'real backend registered exported artifacts');
    for (const artifact of files.artifacts)
      assert.equal(
        (
          await fetch(
            address + `/api/experiments/artifacts/${artifact.id}?runId=${statusResponse.runId}`,
          )
        ).status,
        200,
      );
    await clickText('[role=tab]', 'Results');
    await waitFor(`document.querySelector('.browser tbody button')`);
    await evaluate(`document.querySelector('.browser tbody button').click()`);
    await waitFor(`document.querySelector('app-solution-renderer')`);
    await clickText('.result-heading button', 'Close');
    await clickText('[role=tab]', 'Overview');
    const html = await (await fetch(address)).text();
    for (const match of html.matchAll(/(?:src|href)="([^"]+\.(?:js|css|svg))"/g))
      assert.equal((await fetch(new URL(match[1], address))).status, 200);
  }
  await send('Emulation.setDeviceMetricsOverride', {
    width: 390,
    height: 844,
    deviceScaleFactor: 1,
    mobile: true,
  });
  await waitFor(`document.querySelectorAll('.highcharts-root').length === 4`);
  await waitFor(
    `Array.from(document.querySelectorAll('highcharts-chart')).every(el => Math.abs(el.clientWidth - el.querySelector('.highcharts-root').getBoundingClientRect().width) < 2)`,
  );
  assert.equal(
    await evaluate('document.documentElement.scrollWidth <= window.innerWidth + 1'),
    true,
    'mobile page must not overflow',
  );
  await writeFile(
    join(artifacts, 'mobile.png'),
    Buffer.from(
      (await send('Page.captureScreenshot', { captureBeyondViewport: true })).data,
      'base64',
    ),
  );
  if (server) {
    autollmMode = true;
    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1100,
      deviceScaleFactor: 1,
      mobile: false,
    });
    await send('Page.navigate', { url: address });
    await waitFor(`document.querySelector('app-autollm-dashboard main > mat-tab-group')`);
    assert.equal(
      await evaluate(`document.querySelector('.campaign-picker select').value`),
      comparisonCampaign.id,
      'selected campaign label follows dynamic options',
    );
    await waitFor(
      `document.querySelectorAll('app-autollm-timeline .highcharts-xrange-series .highcharts-partfill-original').length >= 9`,
    );
    assert.equal(await evaluate(`document.querySelector('.overview-details').open`), false);
    assert.equal(
      await evaluate(
        `document.querySelector('app-autollm-timeline').getBoundingClientRect().top < document.querySelector('.overview-details').getBoundingClientRect().top`,
      ),
      true,
      'timeline precedes secondary overview panels',
    );
    await evaluate(
      `Array.from(document.querySelectorAll('.summary-counts button')).find(button => button.textContent.trim().startsWith('Active')).click()`,
    );
    await waitFor(`location.hash.includes('outcome=active')`);
    await evaluate(
      `(() => {const select = document.querySelector('app-autollm-timeline select'); select.value = 'clock'; select.dispatchEvent(new Event('change', {bubbles:true}));})()`,
    );
    await waitFor(
      `document.querySelector('app-autollm-timeline .highcharts-xaxis .highcharts-axis-title')?.textContent === 'Campaign clock (UTC)'`,
    );
    await evaluate(
      `(() => {const select = document.querySelector('app-autollm-timeline select'); select.value = 'elapsed'; select.dispatchEvent(new Event('change', {bubbles:true}));})()`,
    );
    await waitFor(
      `document.querySelector('app-autollm-timeline .highcharts-xaxis .highcharts-axis-title')?.textContent.includes('Elapsed')`,
    );
    await evaluate(`(() => {
      const selects = document.querySelectorAll('app-autollm-timeline select');
      selects[0].value = 'clock'; selects[0].dispatchEvent(new Event('change', {bubbles:true}));
      selects[1].value = 'TUNING'; selects[1].dispatchEvent(new Event('change', {bubbles:true}));
      const search = document.querySelector('app-autollm-timeline input'); search.value = '1'; search.dispatchEvent(new Event('input', {bubbles:true}));
    })()`);
    await waitFor(
      `location.hash.includes('axis=clock') && location.hash.includes('sort=TUNING') && location.hash.includes('search=1')`,
    );
    await writeFile(
      join(artifacts, 'autollm-overview.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await evaluate(
      `document.querySelector('app-autollm-timeline').scrollIntoView({block:'start'})`,
    );
    await writeFile(
      join(artifacts, 'autollm-timeline.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    const segment = await evaluate(
      `(() => {const r = document.querySelector('app-autollm-timeline .highcharts-partfill-original[fill="#1565c0"]').getBoundingClientRect(); return {x:r.x + r.width/2, y:r.y + r.height/2};})()`,
    );
    await send('Input.dispatchMouseEvent', { type: 'mouseMoved', ...segment });
    await send('Input.dispatchMouseEvent', {
      type: 'mousePressed',
      button: 'left',
      buttons: 1,
      clickCount: 1,
      ...segment,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseReleased',
      button: 'left',
      buttons: 0,
      clickCount: 1,
      ...segment,
    });
    await waitFor(
      `document.querySelector('.stage-evidence .selected-row')?.textContent.includes('Inspect attempt 1')`,
    );
    assert.equal(
      await evaluate(
        `location.hash.includes('stage=GENERATION') && location.hash.includes('attempt=1')`,
      ),
      true,
    );
    await evaluate(`history.back()`);
    await waitFor(
      `document.querySelector('app-autollm-timeline select')?.value === 'clock' && !document.querySelector('.trial-inspector')`,
    );
    assert.equal(await evaluate(`document.querySelector('app-autollm-timeline input').value`), '1');
    assert.equal(
      await evaluate(`document.querySelectorAll('app-autollm-timeline select')[1].value`),
      'TUNING',
    );
    await evaluate(`history.forward()`);
    await waitFor(
      `document.querySelector('.stage-evidence .selected-row')?.textContent.includes('Inspect attempt 1')`,
    );
    await send('Page.reload');
    await waitFor(
      `document.querySelector('.stage-evidence .selected-row')?.textContent.includes('Inspect attempt 1')`,
    );
    await clickText('button', 'Back to campaign');
    await waitFor(
      `document.querySelector('app-autollm-timeline .highcharts-xrange-series .highcharts-partfill-original')`,
    );
    assert.equal(await evaluate(`document.querySelector('app-autollm-timeline input').value`), '1');
    assert.equal(
      await evaluate(`document.querySelectorAll('app-autollm-timeline select')[1].value`),
      'TUNING',
    );
    await evaluate(
      `Array.from(document.querySelectorAll('.summary-counts button')).find(button => button.textContent.trim().startsWith('All trials')).click()`,
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 1,
      mobile: true,
    });
    await evaluate(
      `document.querySelector('app-autollm-timeline').scrollIntoView({block:'start'})`,
    );
    await waitFor(
      `document.querySelector('app-autollm-timeline .highcharts-container').getBoundingClientRect().width <= 390`,
    );
    assert.equal(
      await evaluate(`document.documentElement.scrollWidth <= innerWidth + 1`),
      true,
      'timeline fits a mobile viewport',
    );
    await writeFile(
      join(artifacts, 'autollm-timeline-mobile.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1100,
      deviceScaleFactor: 1,
      mobile: false,
    });
    await clickText('main > mat-tab-group > mat-tab-header [role=tab]', 'Trials');
    await waitFor(`document.querySelector('.trial-table button')`);
    assert.equal(
      await evaluate(`document.querySelector('.trial-table').textContent.includes('Tuning seed')`),
      false,
    );
    await clickText('.trial-table button', 'Open trial');
    await waitFor(`document.querySelector('.trial-inspector')`);
    await waitFor(`document.querySelectorAll('.stage-timeline li').length === 6`);
    await evaluate(
      `Array.from(document.querySelectorAll('.stage-timeline button')).find(button => button.textContent.includes('Generation')).click()`,
    );
    await waitFor(`document.querySelectorAll('.stage-evidence tbody tr').length === 2`);
    assert.equal(
      await evaluate(`document.querySelectorAll('.stage-timeline [aria-current="step"]').length`),
      1,
    );
    await writeFile(
      join(artifacts, 'autollm-trial-stages.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 1,
      mobile: true,
    });
    assert.equal(
      await evaluate(`document.documentElement.scrollWidth <= innerWidth + 1`),
      true,
      'stage indicator fits a mobile viewport',
    );
    await writeFile(
      join(artifacts, 'autollm-trial-stages-mobile.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1100,
      deviceScaleFactor: 1,
      mobile: false,
    });
    assert.equal(
      await evaluate(`!!document.querySelector('.trial-table')`),
      false,
      'trial detail replaces the campaign table',
    );
    await clickText('.trial-inspector [role=tab]', 'Algorithm');
    await waitFor(
      `document.querySelector('.trial-inspector').textContent.includes('GeneratedNew')`,
    );
    await clickText('.trial-inspector [role=tab]', 'Results');
    await waitFor(
      `document.querySelector('.comparison-controls') && document.querySelectorAll('.highcharts-series-group .highcharts-graph').length === 60`,
    );
    await waitFor(`document.querySelector('.trial-inspector .pair-coverage')`);
    const controls = `document.querySelectorAll('.comparison-controls select')`;
    assert.deepEqual(
      await evaluate(`Array.from(${controls}[0].options).map(option => option.textContent.trim())`),
      ['00000000/n250w200.001.txt', '00000001/n250w200.002.txt'],
    );
    assert.equal(await evaluate(`${controls}[0].options[1].value`), 'instance-1');
    assert.equal(await evaluate(`${controls}[0].options[1].title`), comparisonPaths[1]);
    assert.deepEqual(
      await evaluate(
        `Array.from(document.querySelectorAll('.highcharts-legend-item text')).map(el => el.textContent)`,
      ),
      ['SOTA', 'IraceProposal'],
    );
    assert.equal(
      await evaluate(
        `Array.from(document.querySelectorAll('.highcharts-series-group .highcharts-graph')).every(el => !el.getAttribute('stroke-dasharray') || el.getAttribute('stroke-dasharray') === 'none')`,
      ),
      true,
      'all repetitions use solid lines',
    );
    assert.equal(
      await evaluate(
        `Array.from(document.querySelectorAll('.highcharts-series-group .highcharts-series.highcharts-line-series')).every(el => Number(el.getAttribute('opacity')) > 0 && Number(el.getAttribute('opacity')) < 1)`,
      ),
      true,
      'repetition strokes are translucent',
    );
    assert.equal(
      await evaluate(
        `new Set(Array.from(document.querySelectorAll('.highcharts-series-group .highcharts-graph')).map(el => el.getAttribute('stroke'))).size`,
      ),
      12,
      'blue and orange/red shade families',
    );

    await evaluate(
      `document.querySelector('.highcharts-legend-item').dispatchEvent(new MouseEvent('click', {bubbles: true}))`,
    );
    await waitFor(
      `Array.from(document.querySelectorAll('.highcharts-series-group .highcharts-series.highcharts-line-series')).filter(el => getComputedStyle(el).visibility !== 'hidden').length === 30`,
    );
    await evaluate(
      `document.querySelector('.highcharts-legend-item').dispatchEvent(new MouseEvent('click', {bubbles: true}))`,
    );
    await waitFor(
      `Array.from(document.querySelectorAll('.highcharts-series-group .highcharts-series.highcharts-line-series')).filter(el => getComputedStyle(el).visibility !== 'hidden').length === 60`,
    );

    const chartHeight = await evaluate(
      `document.querySelector('.highcharts-root').getBoundingClientRect().height`,
    );
    await evaluate(
      `${controls}[3].value='760'; ${controls}[3].dispatchEvent(new Event('change', {bubbles:true}))`,
    );
    await waitFor(
      `document.querySelector('.highcharts-root').getBoundingClientRect().height > ${chartHeight + 200}`,
    );
    await evaluate(`document.querySelector('app-dashboard-chart').style.height='900px'`);
    await waitFor(
      `document.querySelector('.highcharts-root').getBoundingClientRect().height > 880`,
    );
    assert.equal(
      await evaluate(`getComputedStyle(document.querySelector('app-dashboard-chart')).resize`),
      'vertical',
    );

    await evaluate(`document.querySelector('app-dashboard-chart').scrollIntoView({block:'start'})`);
    const plot = await evaluate(
      `(()=>{const r=document.querySelector('.highcharts-plot-background').getBoundingClientRect();return {x:r.x,y:r.y,width:r.width,height:r.height}})()`,
    );
    await send('Input.dispatchMouseEvent', {
      type: 'mouseMoved',
      x: plot.x + plot.width * 0.2,
      y: plot.y + plot.height * 0.2,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mousePressed',
      button: 'left',
      buttons: 1,
      clickCount: 1,
      x: plot.x + plot.width * 0.2,
      y: plot.y + plot.height * 0.2,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseMoved',
      buttons: 1,
      x: plot.x + plot.width * 0.8,
      y: plot.y + plot.height * 0.8,
    });
    await send('Input.dispatchMouseEvent', {
      type: 'mouseReleased',
      button: 'left',
      buttons: 0,
      clickCount: 1,
      x: plot.x + plot.width * 0.8,
      y: plot.y + plot.height * 0.8,
    });
    await waitFor(`document.querySelector('.highcharts-reset-zoom')`);
    const pollAtZoom = comparisonPoll;
    await waitFor(
      `JSON.parse(Array.from(document.querySelectorAll('details')).find(el => el.querySelector('summary')?.textContent === 'Raw comparison data').querySelector('pre').textContent).pollCount > ${pollAtZoom}`,
    );
    assert.equal(
      await evaluate(`!!document.querySelector('.highcharts-reset-zoom')`),
      true,
      'polling preserves the zoom',
    );
    await evaluate(
      `${controls}[0].value='instance-1'; ${controls}[0].dispatchEvent(new Event('change', {bubbles:true}))`,
    );
    await waitFor(`!document.querySelector('.highcharts-reset-zoom')`);
    await evaluate(
      `${controls}[2].value='logarithmic'; ${controls}[2].dispatchEvent(new Event('change', {bubbles:true}))`,
    );
    await waitFor(
      `${controls}[2].value === 'logarithmic' && document.querySelectorAll('.highcharts-series-group .highcharts-graph').length === 60`,
    );
    await evaluate(
      `${controls}[1].value='Signed'; ${controls}[1].dispatchEvent(new Event('change', {bubbles:true}))`,
    );
    await waitFor(`${controls}[2].value === 'linear' && ${controls}[2].options[1].disabled`);
    await evaluate(
      `${controls}[1].value='Cost'; ${controls}[1].dispatchEvent(new Event('change', {bubbles:true})); ${controls}[0].value='instance-0'; ${controls}[0].dispatchEvent(new Event('change', {bubbles:true})); ${controls}[2].value='linear'; ${controls}[2].dispatchEvent(new Event('change', {bubbles:true})); ${controls}[3].value='520'; ${controls}[3].dispatchEvent(new Event('change', {bubbles:true}))`,
    );
    await waitFor(
      `document.querySelector('.highcharts-root').getBoundingClientRect().height < 530`,
    );
    await evaluate(
      `document.querySelector('.comparison-controls').scrollIntoView({block:'start'})`,
    );
    await writeFile(
      join(artifacts, 'autollm-comparison.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );

    await send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 1,
      mobile: true,
    });
    await waitFor(
      `Math.abs(document.querySelector('highcharts-chart').clientWidth - document.querySelector('.highcharts-root').getBoundingClientRect().width) < 2`,
    );
    assert.equal(
      await evaluate('document.documentElement.scrollWidth <= window.innerWidth + 1'),
      true,
      'comparison controls fit a mobile viewport',
    );
    await writeFile(
      join(artifacts, 'autollm-mobile.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );

    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1100,
      deviceScaleFactor: 1,
      mobile: false,
    });
    await clickText('button', 'Back to campaign');
    await clickText('main > mat-tab-group > mat-tab-header [role=tab]', 'Artifacts');
    await waitFor(`document.querySelector('.artifact button')`);
    await clickText('button', 'Refresh artifacts');
    await waitFor(`document.querySelector('.artifact button')`);
    await clickText('.artifact button', 'Preview tail');
    await waitFor(`document.querySelector('.logs')?.textContent.includes('Log line 10000:')`);
    assert.equal(
      await evaluate(
        `document.querySelector('.logs').textContent.split('\\n').filter(Boolean).length`,
      ),
      500,
    );
    assert.equal(
      await evaluate(`document.querySelector('.logs').textContent.startsWith('Log line 9501:')`),
      true,
    );
    await evaluate(
      `const limit=document.querySelector('.log-preview select'); limit.value='100'; limit.dispatchEvent(new Event('change',{bubbles:true}))`,
    );
    await waitFor(`document.querySelector('.logs')?.textContent.startsWith('Log line 9901:')`);
    assert.equal(
      await evaluate(
        `document.querySelector('.logs').textContent.split('\\n').filter(Boolean).length`,
      ),
      100,
    );
    const downloadUrl = await evaluate(`document.querySelector('.log-preview a[download]').href`);
    const fullLog = await fetch(downloadUrl);
    assert.match(fullLog.headers.get('content-disposition'), /attachment/);
    assert.equal(await fullLog.text(), fixtureLog, 'download contains the full 10,000-line log');
    await evaluate(`document.querySelector('.log-preview').scrollIntoView({block:'start'})`);
    await writeFile(
      join(artifacts, 'autollm-log-preview.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await clickText('.log-preview button', 'Close preview');
    await waitFor(`!document.querySelector('.log-preview')`);

    await clickText('main > mat-tab-group > mat-tab-header [role=tab]', 'Trials');
    comparisonCampaign.trials.push({
      number: 2,
      status: 'WAITING_FOR_QUOTA',
      tuningSeed: 5678,
      repairTurns: 0,
      quotaRetryAt: new Date(Date.now() + 180000).toISOString(),
      attempts: [
        {
          number: 1,
          stage: 'GENERATION',
          status: 'QUOTA_LIMIT',
          directory: 'trial-2/attempt-1',
          failure: null,
          startedAt: new Date(Date.now() - 60000).toISOString(),
          finishedAt: new Date().toISOString(),
        },
      ],
    });
    await waitFor(
      `Array.from(document.querySelectorAll('tr')).some(row=>row.cells[0]?.textContent.trim()==='2')`,
    );
    await evaluate(
      `Array.from(document.querySelectorAll('tr')).find(row=>row.cells[0]?.textContent.trim()==='2').querySelector('button').click()`,
    );
    await waitFor(
      `document.querySelector('.trial-notice.waiting')?.textContent.includes('Automatic retry in')`,
    );
    assert.equal(await evaluate(`!!document.querySelector('.stage-timeline li.waiting')`), true);
    assert.equal(await evaluate(`!!document.querySelector('.trial-recovery')`), false);
    await writeFile(
      join(artifacts, 'autollm-automatic-wait.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    comparisonCampaign.trials[1].status = 'BLOCKED';
    comparisonCampaign.trials[1].problem = {
      category: 'INFRASTRUCTURE',
      code: 'SSH',
      message: 'SSH authentication failed',
      recovery: 'Check server credentials before resuming.',
      evidence: [],
      retryable: false,
    };
    await waitFor(
      `document.querySelector('.trial-notice.attention')?.textContent.includes('SSH authentication failed') && document.querySelector('.trial-recovery')`,
    );
    assert.equal(await evaluate(`document.querySelector('.trial-recovery').open`), false);
    await writeFile(
      join(artifacts, 'autollm-action-required.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await evaluate(
      `document.querySelector('.trial-recovery summary').click(); document.querySelector('.fail-trial-options summary').click()`,
    );
    assert.equal(
      await evaluate(`document.querySelectorAll('.trial-recovery button')[1].disabled`),
      true,
      'ending a trial requires an operator reason',
    );
    await evaluate(
      `const reason=document.querySelector('.trial-recovery textarea');reason.value='Sampling exhausted';reason.dispatchEvent(new Event('input',{bubbles:true}))`,
    );
    await waitFor(`!document.querySelectorAll('.trial-recovery button')[1].disabled`);
    await clickText('.trial-recovery button', 'Mark trial failed and continue');
    await waitFor(`!document.querySelector('.trial-recovery')`);
    assert.deepEqual(recoveryMutations[0], {
      path: 'campaigns/comparison-fixture/trials/2/fail',
      body: { reason: 'Sampling exhausted' },
    });
    comparisonCampaign.trials[1].status = 'BLOCKED';
    await waitFor(`document.querySelector('.trial-recovery')`);
    await evaluate(`document.querySelector('.trial-recovery summary').click()`);
    await clickText('.trial-recovery button', 'Resume existing work');
    await waitFor(`!document.querySelector('.trial-recovery')`);
    assert.equal(recoveryMutations[1].path, 'campaigns/comparison-fixture/trials/2/resume');
    comparisonCampaign.trials[0].status = 'SUCCEEDED';
    await clickText('button', 'Back to campaign');
    await clickText('main > mat-tab-group > mat-tab-header [role=tab]', 'Results');
    await waitFor(`document.querySelector('main > mat-tab-group').textContent.includes('5%')`);
    assert.deepEqual(
      await evaluate(
        `Array.from(document.querySelectorAll('.pair-coverage tbody tr:first-child td'), el => el.textContent.trim())`,
      ),
      ['120', '119', '117', '2', '1', '100', '95'],
    );
    assert.match(
      await evaluate(`document.querySelector('.pair-coverage').textContent`),
      /classification unavailable/,
    );
    await writeFile(
      join(artifacts, 'autollm-results.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await evaluate(
      `const objective=document.querySelector('main > mat-tab-group select'); objective.value='Quality'; objective.dispatchEvent(new Event('change',{bubbles:true}))`,
    );
    await waitFor(
      `document.querySelector('main > mat-tab-group').textContent.includes('Quality · Maximize')`,
    );
    assert.ok(
      requests.some(
        (url) =>
          url.pathname.endsWith('/comparison') &&
          url.searchParams.get('objective') === 'Quality' &&
          url.searchParams.get('mode') === 'MAXIMIZE',
      ),
      'objective direction follows backend metadata',
    );
    await clickText('button', 'More actions');
    await clickText('button', 'Review cleanup');
    await waitFor(`document.querySelector('#campaign-cleanup')?.open`);
    comparisonCampaign.status = 'DRAFT';
    comparisonConfig.trials = approval.trials;
    comparisonConfig.generation.model = approval.generation.model;
    comparisonConfig.generation.maxConcurrentSessions = approval.maxConcurrentSessions;
    comparisonConfig.preparation.maxRepairs = approval.maxRepairs;
    approval.targets = { local: approval.targets.a };
    comparisonConfig.execution.heap = approval.targets.local.heap;
    await send('Page.navigate', { url: address });
    await waitFor(
      `Array.from(document.querySelectorAll('button')).some(button=>button.textContent.includes('Review campaign'))`,
    );
    assert.equal(approvalMutations.length, 0, 'loading a draft never launches it');
    await clickText('button', 'New campaign');
    await waitFor(`document.querySelector('mat-stepper')`);
    await waitFor(`document.querySelectorAll('mat-step-header').length === 5`);
    await clickText('mat-step-header .mat-step-text-label', 'Dataset');
    await clickText('summary', 'Approved project datasets');
    await waitFor(
      `Array.from(document.querySelectorAll('option')).some(option=>option.textContent.includes('Reusable browser dataset'))`,
    );
    await evaluate(
      `{ const option=Array.from(document.querySelectorAll('option')).find(option=>option.textContent.includes('Reusable browser dataset')); const select=option.parentElement; select.value=option.value; select.dispatchEvent(new Event('change',{bubbles:true})); }`,
    );
    await waitFor(
      `Array.from(document.querySelectorAll('input')).some(input=>input.value==='/repo/.mork/datasets/saved/training.index')`,
    );
    await evaluate(
      `{ const field=Array.from(document.querySelectorAll('mat-form-field')).find(field=>field.textContent.includes('Selection name')); const input=field.querySelector('input'); input.value='Reusable browser dataset'; input.dispatchEvent(new Event('input',{bubbles:true})); }`,
    );
    await clickText('button', 'Review current datasets for saving');
    await waitFor(`document.body.textContent.includes('Review digest:')`);
    assert.equal(datasetMutations.length, 0, 'review never publishes a dataset');
    await clickText('summary', 'Exact membership, checksums and historical provenance');
    await writeFile(
      join(artifacts, 'autollm-dataset-library.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 1,
      mobile: true,
    });
    assert.ok(
      await evaluate('document.documentElement.scrollWidth <= innerWidth + 2'),
      'dataset review fits a mobile viewport',
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1100,
      deviceScaleFactor: 1,
      mobile: false,
    });
    await clickText('button', 'Approve and save selection');
    await waitFor(`!document.body.textContent.includes('Review digest:')`);
    assert.equal(datasetMutations.length, 1);
    assert.equal(datasetMutations[0].digest, datasetReview.digest);
    assert.equal(
      approvalMutations.length,
      0,
      'saving a dataset never approves or launches a campaign',
    );
    await clickText('mat-step-header .mat-step-text-label', 'Budget');
    await evaluate(`document.querySelector('mat-stepper').scrollIntoView({block:'start'})`);
    await writeFile(
      join(artifacts, 'autollm-setup.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    assert.equal(approvalMutations.length, 0, 'setup navigation never launches a campaign');
    await clickText('mat-step-header .mat-step-text-label', 'Execution');
    await evaluate(
      `{const select = document.querySelector('option[value="LOCAL"]').parentElement; select.value='LOCAL'; select.dispatchEvent(new Event('change',{bubbles:true}));}`,
    );
    await clickText('mat-step-header .mat-step-text-label', 'Review');
    await clickText('button', 'Prepare campaign for review');
    await waitFor(`document.activeElement === document.querySelector('.scope h2')`);
    assert.ok(
      !requests.some((req) => req.pathname.endsWith('/baseline-check')),
      'Offers scope before qualification',
    );
    assert.ok(await evaluate(`!document.querySelector('.approve')`));
    await writeFile(
      join(artifacts, 'autollm-final-scope.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await clickText('button', 'Keep current selection and qualify');
    await waitFor(`document.activeElement === document.querySelector('.proposal h2')`);
    assert.ok(await evaluate(`!document.querySelector('.approve').disabled`));
    assert.equal(approvalMutations.length, 0);
    await clickText('button', 'Leave pending');
    await clickText('button', 'Review campaign');
    await waitFor(`document.body.textContent.includes('Review campaign before launch')`);
    await waitFor(`document.activeElement === document.querySelector('.proposal h2')`);
    const reviewText = await evaluate(`document.querySelector('.proposal').textContent`);
    for (const expected of ['268,800', '134,400', 'gpt-6.2-sol', '0 of 95 trivial'])
      assert.ok(reviewText.includes(expected), 'Review shows ' + expected);
    assert.ok(!reviewText.includes('trivial-0.txt'), 'Does not load raw evidence on review');
    await writeFile(
      join(artifacts, 'autollm-campaign-approval.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 1,
      mobile: true,
    });
    await evaluate(`document.querySelector('.proposal').scrollIntoView({block:'start'})`);
    assert.ok(
      await evaluate('document.documentElement.scrollWidth <= innerWidth + 2'),
      'Mobile review fits',
    );
    await writeFile(
      join(artifacts, 'autollm-campaign-approval-mobile.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    const model = approval.generation.model,
      targets = approval.targets;
    approval.generation.model = 'model-' + 'long'.repeat(50);
    approval.targets = { ['host-' + 'long'.repeat(50)]: targets.local };
    await clickText('.proposal button', 'Refresh review');
    await waitFor(`document.querySelector('.proposal').textContent.includes('host-longlong')`);
    assert.ok(
      await evaluate('document.documentElement.scrollWidth <= innerWidth + 2'),
      'Long model and host IDs wrap on mobile',
    );
    approval.generation.model = model;
    approval.targets = targets;
    await clickText('.proposal button', 'Refresh review');
    await waitFor(`document.querySelector('.proposal').textContent.includes('gpt-6.2-sol')`);
    await send('Input.dispatchKeyEvent', {
      type: 'keyDown',
      key: 'Tab',
      code: 'Tab',
      windowsVirtualKeyCode: 9,
    });
    await send('Input.dispatchKeyEvent', {
      type: 'keyUp',
      key: 'Tab',
      code: 'Tab',
      windowsVirtualKeyCode: 9,
    });
    assert.ok(
      await evaluate(`document.activeElement.textContent.includes('Review trivial cases')`),
      'Tab reaches scope control',
    );
    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1100,
      deviceScaleFactor: 1,
      mobile: false,
    });
    await clickText('.proposal button', 'Review trivial cases');
    await waitFor(`document.activeElement === document.querySelector('.scope h2')`);
    assert.ok(
      await evaluate(
        `document.querySelector('.scope').textContent.includes('+57,000 solver runs')`,
      ),
    );
    assert.ok(await evaluate(`document.querySelector('.approve').disabled`));
    await clickText('.scope button', 'Dismiss preview');
    await clickText('.proposal button', 'Inspect membership and resolved settings');
    await waitFor(`document.body.textContent.includes('Effective campaign configuration')`);
    assert.ok(
      requests.some(
        (req) =>
          req.pathname.endsWith('/proposal') && req.searchParams.get('digest') === approval.digest,
      ),
    );
    assert.equal(
      await evaluate(`document.querySelectorAll('.proposal table tbody tr').length`),
      25,
    );
    await evaluate(
      `{const input=document.querySelector('.proposal input[type="search"]');input.value='trivial-94.txt';input.dispatchEvent(new Event('input',{bubbles:true}));}`,
    );
    await waitFor(
      `document.querySelector('.proposal table').textContent.includes('trivial-94.txt')`,
    );
    await clickText('summary', 'Edit testing, training and exclusions');
    await waitFor(`document.querySelector('app-autollm-dataset-editor select')`);
    await evaluate(
      `document.querySelector('app-autollm-dataset-editor').scrollIntoView({block:'start'})`,
    );
    assert.equal(
      await evaluate(
        `Array.from(document.querySelectorAll('app-autollm-dataset-editor select')).slice(0,2).map(select=>select.value).join(',')`,
      ),
      'both,both',
    );
    await writeFile(
      join(artifacts, 'autollm-dataset-editor.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await evaluate(
      `{ const membership=document.querySelectorAll('app-autollm-dataset-editor select')[1]; membership.value='excluded'; membership.dispatchEvent(new Event('change',{bubbles:true})); }`,
    );
    await waitFor(
      `Array.from(document.querySelectorAll('button')).find(button=>button.textContent.includes('Approve 10 trials on 1 host and launch')).disabled`,
    );
    assert.equal(
      await evaluate(
        `document.body.textContent.includes('Validate the revised dataset before launching')`,
      ),
      true,
      'unsaved membership cannot launch the saved selection',
    );
    await evaluate(
      `{ const membership=document.querySelectorAll('app-autollm-dataset-editor select')[1]; membership.value='both'; membership.dispatchEvent(new Event('change',{bubbles:true})); }`,
    );
    await waitFor(
      `!Array.from(document.querySelectorAll('button')).find(button=>button.textContent.includes('Approve 10 trials on 1 host and launch')).disabled`,
    );
    await clickText('summary', 'Edit testing, training and exclusions');
    const previous = { id: approval.id, digest: approval.digest };
    await clickText('.proposal button', 'Review trivial cases');
    await waitFor(`document.activeElement === document.querySelector('.scope h2')`);
    await clickText('.scope button', 'Include in finals and qualify');
    await waitFor(`document.querySelector('.proposal')?.textContent.includes('325,800')`);
    await waitFor(`document.activeElement === document.querySelector('.proposal h2')`);
    assert.deepEqual(scopeEdits, [{ digest: scope.digest, includeTrivial: true }]);
    assert.ok(
      requests.some(
        (req) =>
          req.pathname.endsWith('/expanded-campaign/proposal') &&
          req.searchParams.get('previousId') === previous.id &&
          req.searchParams.get('previousDigest') === previous.digest,
      ),
    );
    assert.ok(
      await evaluate(`document.querySelector('.proposal').textContent.includes('162,900')`),
    );
    assert.equal(approvalMutations.length, 0, 'Scope changes never approve or launch');
    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1200,
      deviceScaleFactor: 1,
      mobile: false,
    });
    await writeFile(
      join(artifacts, 'autollm-campaign-expanded.png'),
      Buffer.from((await send('Page.captureScreenshot')).data, 'base64'),
    );
    await clickText('button', 'Approve 10 trials on 1 host and launch');
    await waitFor(`!document.body.textContent.includes('Review campaign before launch')`);
    assert.deepEqual(approvalMutations, [
      { action: 'approve', body: { digest: approval.digest } },
      { action: 'start', body: { targets: ['local'], digest: approval.digest } },
    ]);
  }
  if (process.env.MORK_REPORT_HTML) {
    await send('Network.enable');
    await send('Network.setBlockedURLs', { urls: ['http://*', 'https://*'] });
    await send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1000,
      deviceScaleFactor: 1,
      mobile: false,
    });
    await send('Page.navigate', { url: pathToFileURL(resolve(process.env.MORK_REPORT_HTML)).href });
    await waitFor(
      `document.querySelector('#trial-2') && document.body.textContent.includes('Campaign token usage')`,
    );
    assert.equal(
      await evaluate(`document.scripts.length`),
      0,
      'saved evidence cannot execute scripts',
    );
    assert.equal(
      await evaluate(`Array.from(document.querySelectorAll('[src],link[rel=stylesheet]')).length`),
      0,
      'standalone report has no external assets',
    );
    assert.ok(await evaluate(`document.body.textContent.includes('-10.000%')`));
    assert.ok(
      await evaluate(`document.body.textContent.includes("<script>alert('x')</script>")`),
      'hostile description renders as text',
    );
    const reportCharts = await evaluate(`(() => {
      const kinds = ['timeline-elapsed', 'timeline-clock', 'tokens', 'gap', 'outcomes'];
      return Object.fromEntries(kinds.map(kind => {
        const figures = [...document.querySelectorAll('[data-chart="' + kind + '"]')];
        return [kind, { trials: figures.flatMap(figure => [...figure.querySelectorAll('[data-trial]')].map(row => +row.dataset.trial)),
          rows: figures.map(figure => figure.querySelectorAll('[data-trial]').length),
          accessible: figures.every(figure => figure.querySelector('svg[role="img"] title') && figure.querySelector('svg desc')) }];
      }));
    })()`);
    for (const [kind, chart] of Object.entries(reportCharts)) {
      const order =
        kind === 'gap' || kind === 'outcomes'
          ? [...chart.trials].sort((a, b) => a - b)
          : chart.trials;
      assert.deepEqual(
        order,
        Array.from({ length: 27 }, (_, index) => index + 1),
        kind + ' includes every trial',
      );
      assert.ok(
        chart.rows.every((count) => count > 0 && count <= 12),
        kind + ' has readable figure blocks',
      );
      assert.ok(chart.accessible, kind + ' has accessible image descriptions');
    }
    assert.ok(
      await evaluate(`document.querySelector('#tokens').textContent.includes('unavailable')`),
      'token coverage is visible',
    );
    assert.ok(
      await evaluate(
        `document.querySelector('#trial-1').textContent.includes('Generation and repair overhead')`,
      ),
    );
    assert.ok(
      await evaluate(`document.querySelector('#failures').textContent.includes('GENERATED_TEST')`),
    );
    assert.ok(
      await evaluate(`Array.from(document.querySelectorAll('svg text')).every(text => {
      const box = text.getBBox(), svg = text.ownerSVGElement.viewBox.baseVal;
      return box.x >= 0 && box.x + box.width <= svg.width && box.y >= 0 && box.y + box.height <= svg.height;
    })`),
      'chart labels fit inside their image',
    );
    assert.ok(
      await evaluate(
        `(() => { const ids = [...document.querySelectorAll('[id]')].map(node => node.id); return new Set(ids).size === ids.length; })()`,
      ),
      'SVG accessibility IDs are unique',
    );
    assert.ok(
      await evaluate(`document.documentElement.scrollWidth <= innerWidth`),
      'report fits the viewport',
    );
    const screenshot = await send('Page.captureScreenshot', { format: 'png' });
    await writeFile(join(artifacts, 'portable-report.png'), Buffer.from(screenshot.data, 'base64'));
    for (const section of ['timing', 'tokens', 'performance']) {
      await evaluate(`document.getElementById('${section}').scrollIntoView()`);
      const chartScreenshot = await send('Page.captureScreenshot', { format: 'png' });
      await writeFile(
        join(artifacts, 'portable-report-' + section + '.png'),
        Buffer.from(chartScreenshot.data, 'base64'),
      );
    }
    const printed = await send('Page.printToPDF', {
      printBackground: true,
      preferCSSPageSize: true,
    });
    const pdf = Buffer.from(printed.data, 'base64');
    assert.ok(pdf.subarray(0, 5).toString() === '%PDF-' && pdf.length > 10000);
    await writeFile(join(artifacts, 'portable-report.pdf'), pdf);
    await send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 1,
      mobile: true,
    });
    assert.ok(
      await evaluate(`document.documentElement.scrollWidth <= innerWidth`),
      'mobile report fits viewport',
    );
  }
  assert.deepEqual(errors, [], 'browser runtime errors');
  console.log(
    JSON.stringify({
      passed: true,
      backend: server ? 'fixture' : 'real',
      charts: 4,
      progressBars: 3,
      mobile: true,
      autollmComparison: Boolean(server),
      artifacts,
    }),
  );
} catch (error) {
  console.error(`Browser artifacts: ${artifacts}`);
  throw error;
} finally {
  ws?.close();
  browser.kill();
  for (const socket of sockets) socket.destroy();
  server?.closeAllConnections();
  server?.close();
}
