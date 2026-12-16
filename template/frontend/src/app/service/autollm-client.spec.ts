import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { AutoLlmClient } from './autollm-client';

describe('AutoLlmClient file previews', () => {
  afterEach(() => TestBed.resetTestingModule());

  it('inspects an unchanged review with GET and only posts explicit targets', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient);
    const http = TestBed.inject(HttpTestingController);
    for (const targets of [[], ['a']]) {
      const reading = client.proposal('saved', targets);
      const request = http.expectOne((req) => req.url.includes('/saved/proposal'));
      request.flush({ id: 'saved', digest: 'reviewed' });
      await reading;
      expect(request.request.method).toBe(targets.length ? 'POST' : 'GET');
      expect(request.request.urlWithParams).toContain('view=review');
      expect(request.request.body).toEqual(targets.length ? { targets } : null);
    }
    http.verify();
  });
  it('binds compact and full review requests to the earlier and current draft identities', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient);
    const http = TestBed.inject(HttpTestingController);
    const previous = { id: 'draft/a', digest: 'abc' };
    const current = { id: 'draft-b', digest: 'def' };
    for (const [view, reading] of [
      ['review', () => client.proposal(current.id, [], previous)],
      ['full', () => client.proposalDetails(current, previous)],
      ['amend', () => client.amendTrials(current.id, 12, previous)],
    ] as const) {
      const result = reading();
      const request = http.expectOne((req) => req.url.includes('/draft-b/'));
      const params = new URL(request.request.urlWithParams).searchParams;
      expect(params.get('previousId')).toBe(previous.id);
      expect(params.get('previousDigest')).toBe(previous.digest);
      expect(params.get('view')).toBe(view === 'full' ? null : 'review');
      expect(params.get('digest')).toBe(view === 'full' ? current.digest : null);
      expect(request.request.method).toBe(view === 'amend' ? 'POST' : 'GET');
      if (view === 'amend') expect(request.request.body).toEqual({ trials: 12 });
      request.flush(current);
      await result;
    }
    http.verify();
  });
  it('uses the exact preview digest to undo final inclusion and hydrates the replacement', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient);
    const http = TestBed.inject(HttpTestingController);
    const preview = client.finalScope('original', false);
    const read = http.expectOne((req) => req.url.endsWith('/original/final-scope'));
    expect(read.request.params.get('includeTrivial')).toBe('false');
    read.flush({ id: 'original', digest: 'scope-digest', includeTrivial: false, available: true });
    const saved = client.applyFinalScope(await preview);
    const edit = http.expectOne((req) => req.url.endsWith('/original/final-scope'));
    expect(edit.request.method).toBe('PUT');
    expect(edit.request.body).toEqual({ includeTrivial: false, digest: 'scope-digest' });
    edit.flush({ id: 'replacement' });
    await Promise.resolve();
    http.expectOne((req) => req.url.endsWith('/replacement/status')).flush({ id: 'replacement' });
    await expect(saved).resolves.toMatchObject({ id: 'replacement' });
    http.verify();
  });
  it('reviews and publishes a dataset through separate requests with the exact digest', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient),
      http = TestBed.inject(HttpTestingController);
    const configuration = {
      trainingPath: 'train.index',
      comparisonPath: 'test.index',
    } as import('../model/autollm').AutoLlmConfig;
    const preview = client.previewDataset(configuration, 'Reusable');
    const read = http.expectOne('http://localhost:8080/api/autollm/datasets/preview');
    expect(read.request.body).toEqual({ configuration, name: 'Reusable' });
    read.flush({ digest: 'reviewed' });
    await preview;
    const publish = client.publishDataset(configuration, 'Reusable', 'reviewed');
    const post = http.expectOne('http://localhost:8080/api/autollm/datasets');
    expect(post.request.body).toEqual({ configuration, name: 'Reusable', digest: 'reviewed' });
    post.flush({ id: 'saved' });
    await publish;
    http.verify();
  });
  it('generates once and polls the specific report receipt', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient),
      http = TestBed.inject(HttpTestingController);
    const generated = client.generateReport('saved', { objective: 'Cost', mode: 'MINIMIZE' });
    const post = http.expectOne('http://localhost:8080/api/autollm/campaigns/saved/report');
    expect(post.request.method).toBe('POST');
    expect(post.request.body).toEqual({ objective: 'Cost', mode: 'MINIMIZE' });
    post.flush({ requestId: 'request', state: 'QUEUED' });
    await expect(generated).resolves.toMatchObject({ state: 'QUEUED' });
    const read = client.reportStatus('saved', 'request');
    const get = http.expectOne((r) => r.url.endsWith('/saved/report'));
    expect(get.request.method).toBe('GET');
    expect(get.request.params.get('requestId')).toBe('request');
    get.flush({ state: 'SUCCEEDED', path: 'reports/report.html' });
    await expect(read).resolves.toMatchObject({ path: 'reports/report.html' });
    http.verify();
  });

  it('reads the replacement draft after a compact edit receipt', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient),
      http = TestBed.inject(HttpTestingController);
    const config = { trials: 4 } as import('../model/autollm').AutoLlmConfig;
    const pending = client.editDraft('original', config);
    const edit = http.expectOne('http://localhost:8080/api/autollm/campaigns/original/draft');
    expect(edit.request.method).toBe('PUT');
    expect(edit.request.body).toEqual(config);
    edit.flush({ id: 'replacement', status: 'DRAFT', accepted: true });
    await Promise.resolve();
    http
      .expectOne('http://localhost:8080/api/autollm/campaigns/replacement/status')
      .flush({ id: 'replacement', status: 'DRAFT', config });
    await expect(pending).resolves.toMatchObject({ id: 'replacement', config });
    http.verify();
  });

  it('bounds status reads and cancels a hung request without replaying mutations', async () => {
    vi.useFakeTimers();
    try {
      TestBed.configureTestingModule({
        providers: [provideHttpClient(), provideHttpClientTesting()],
      });
      const client = TestBed.inject(AutoLlmClient),
        http = TestBed.inject(HttpTestingController);
      const pending = client.status('saved');
      const rejected = expect(pending).rejects.toThrow('Timeout');
      const request = http.expectOne('http://localhost:8080/api/autollm/campaigns/saved/status');
      await vi.advanceTimersByTimeAsync(10000);
      await rejected;
      expect(request.cancelled).toBe(true);
      http.verify();
    } finally {
      vi.useRealTimers();
    }
  });
  it('requests only the selected tail and keeps downloads on the full-file endpoint', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient),
      http = TestBed.inject(HttpTestingController);
    const pending = client.preview('campaign', 'attempt/std out.log', 100);
    const request = http.expectOne((req) => req.url.endsWith('/campaigns/campaign/preview'));
    expect(request.request.params.get('lines')).toBe('100');
    expect(request.request.params.get('path')).toBe('attempt/std out.log');
    expect(request.request.params.has('cursor')).toBe(false);
    request.flush({
      text: 'latest',
      lineCount: 1,
      sizeBytes: 10000000,
      truncated: true,
      byteLimited: false,
    });
    await expect(pending).resolves.toMatchObject({ text: 'latest' });
    const download = new URL(client.artifactUrl('campaign', 'attempt/std out.log'));
    expect(download.pathname).toBe('/api/autollm/campaigns/campaign/artifact');
    expect(download.searchParams.get('path')).toBe('attempt/std out.log');
    expect(download.searchParams.has('lines')).toBe(false);
    http.verify();
  });
  it('uses explicit trial and server recovery endpoints with the operator reason', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient),
      http = TestBed.inject(HttpTestingController);
    let pending = client.recovery('saved');
    http
      .expectOne('http://localhost:8080/api/autollm/campaigns/saved/recovery')
      .flush({ trials: {}, targets: {} });
    await pending;
    const resumed = client.resumeTrial('saved', 3);
    const request = http.expectOne(
      'http://localhost:8080/api/autollm/campaigns/saved/trials/3/resume',
    );
    expect(request.request.method).toBe('POST');
    request.flush({ id: 'saved' });
    await resumed;
    const failed = client.failTrial('saved', 9, 'Sampling exhausted');
    const failRequest = http.expectOne(
      'http://localhost:8080/api/autollm/campaigns/saved/trials/9/fail',
    );
    expect(failRequest.request.body).toEqual({ reason: 'Sampling exhausted' });
    failRequest.flush({ id: 'saved' });
    await failed;
    const qualified = client.targetAction('saved', 'worker/a', 'requalify');
    http
      .expectOne('http://localhost:8080/api/autollm/campaigns/saved/targets/worker%2Fa/requalify')
      .flush({ id: 'saved' });
    await qualified;
    http.verify();
  });
  it('reads full evidence independently of status and requests an explicit comparison without ranking', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const client = TestBed.inject(AutoLlmClient),
      http = TestBed.inject(HttpTestingController);
    const details = client.detail('saved');
    http
      .expectOne('http://localhost:8080/api/autollm/campaigns/saved')
      .flush({ id: 'saved', trials: [{ winner: { component: 'New' } }] });
    expect((await details).trials[0].winner).toEqual({ component: 'New' });
    const comparison = client.campaignComparison('saved', 'Quality score', 'MAXIMIZE');
    const request = http.expectOne((req) => req.url.endsWith('/campaigns/saved/comparison'));
    expect(request.request.params.get('objective')).toBe('Quality score');
    expect(request.request.params.get('mode')).toBe('MAXIMIZE');
    expect(request.request.params.get('ranking')).toBe('NONE');
    request.flush({ trials: [], excluded: { '2': 'Comparison incomplete' } });
    expect((await comparison).excluded['2']).toBe('Comparison incomplete');
    http.verify();
  });
});
