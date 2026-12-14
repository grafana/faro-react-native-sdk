import { type Config, type EventEvent, type Faro, initializeFaro, type TransportItem } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import { SessionInstrumentation } from '../session';
import { MAX_SESSION_PERSISTENCE_TIME } from '../session/sessionManager/sessionConstants';
import { VolatileSessionsManager } from '../session/sessionManager/VolatileSessionManager';

import { captureFrameTarget, type NativeVisitReport, sendFrameReport } from './visitReport';

const report: NativeVisitReport = {
  visitId: 'visit-details',
  windowId: 'opaque-window',
  endMs: Date.UTC(2026, 11, 1),
  periodNs: 2_000_000_000,
  totalFrames: 4,
  slowCount: 1,
  slowDelayNs: 1,
  slowMaxNs: 16_000_001,
  frozenCount: 1,
  frozenDelayNs: 684_000_001,
  frozenMaxNs: 700_000_001,
};

describe('delayed Android frame reports', () => {
  let sdk: Faro;
  let sink: MockTransport;
  beforeEach(() => {
    jest.useFakeTimers();
    jest.setSystemTime(report.endMs);
    VolatileSessionsManager.removeUserSession();
    sink = new MockTransport();
  });
  afterEach(() => {
    sdk?.instrumentations.remove(...sdk.instrumentations.instrumentations);
    VolatileSessionsManager.removeUserSession();
    jest.useRealTimers();
  });

  function setup(config: Partial<Config> = {}) {
    let nextSession = 0;
    sdk = initializeFaro(
      mockConfig({
        transports: [sink],
        instrumentations: [new SessionInstrumentation()],
        sessionTracking: {
          enabled: true,
          persistent: false,
          generateSessionId: () => (nextSession++ === 0 ? 'session-A' : 'session-B'),
        },
        eventDomain: 'mobile',
        ...config,
      })
    );
    sdk.api.setView({ name: 'Details' });
    sdk.api.setPage({ url: 'screen://Details', attributes: { activeTab: 'summary' } });
    const owner = captureFrameTarget(sdk.metas, sdk.transports);
    if (!owner || owner === 'waitingForView') {
      throw new Error('Missing sampled frame owner');
    }
    sdk.api.setView({ name: 'Catalog' });
    sdk.api.setPage({ url: 'screen://Catalog' });
    sink.items.length = 0;
    return (window = report, isCurrent?: () => boolean) =>
      sendFrameReport(owner, window, sdk.metas, sdk.transports, sdk.config, isCurrent);
  }

  it('keeps the captured screen and session through copying hooks and a nested ordinary event', () => {
    const emit = setup();
    sdk.api.setUser({ id: 'delivery-time-user' });
    const hook = (item: TransportItem) => {
      if ((item.payload as EventEvent).attributes?.['app.jank.threshold'] === '0.016') {
        sdk.api.pushEvent('ordinary');
      }
      return { ...item, payload: { ...item.payload }, meta: { ...item.meta } };
    };
    sdk.transports.addBeforeSendHooks(hook);
    emit();
    const [ordinary, slow, frozen] = sink.items;
    expect(ordinary).toMatchObject({
      payload: { name: 'ordinary' },
      meta: { view: { name: 'Catalog' }, user: { id: 'delivery-time-user' } },
    });
    for (const item of [slow, frozen]) {
      expect(item?.meta).toMatchObject({
        session: { id: 'session-A' },
        view: { name: 'Details' },
        page: { url: 'screen://Details', attributes: { activeTab: 'summary' } },
      });
      expect(item?.meta.user).toBeUndefined();
      expect(item?.meta.session?.attributes?.['isSampled']).toBeUndefined();
      expect(item?.payload).toMatchObject({
        name: 'app.jank',
        timestamp: new Date(report.endMs).toISOString(),
        domain: 'mobile',
        attributes: {
          'faro.jank.window_id': 'opaque-window',
          'faro.jank.contract_version': '1',
          'faro.jank.timing_source': 'android.frame_metrics.total_duration',
          'app.jank.period': '2',
          'app.jank.frame_count': '1',
          'faro.jank.total_frames': '4',
        },
      });
      expect(item?.payload).not.toHaveProperty('trace');
      expect(item?.payload).not.toHaveProperty('action');
      expect(JSON.stringify(item)).not.toContain('visit-details');
    }
    expect((slow?.payload as EventEvent).attributes).toMatchObject({
      'app.jank.threshold': '0.016',
      'faro.jank.threshold_max': '0.7',
      'faro.jank.delay': '0.000000001',
      'faro.jank.max_duration': '0.016000001',
    });
    expect((frozen?.payload as EventEvent).attributes).toMatchObject({
      'app.jank.threshold': '0.7',
      'faro.jank.delay': '0.684000001',
      'faro.jank.max_duration': '0.700000001',
    });
    expect((frozen?.payload as EventEvent).attributes).not.toHaveProperty('faro.jank.threshold_max');
  });

  it('drops expired windows without refreshing or rotating the session at the exact inactivity boundary', () => {
    const emit = setup();
    const stored = VolatileSessionsManager.fetchUserSession();
    jest.advanceTimersByTime(MAX_SESSION_PERSISTENCE_TIME);
    emit();
    expect(sink.items).toHaveLength(0);
    expect(VolatileSessionsManager.fetchUserSession()).toEqual(stored);
    expect(captureFrameTarget(sdk.metas, sdk.transports)).toBeUndefined();
    sdk.api.pushEvent('ordinary');
    expect(sdk.api.getSession()?.id).not.toBe(stored?.sessionId);
  });

  it('drops a window when a core capture listener replaces the session during delivery', () => {
    const emit = setup();
    sdk.metas.addCaptureListener?.(() => sdk.api.setSession({ id: 'replacement' }));
    emit();
    expect(sink.items.filter((item) => (item.payload as EventEvent).name === 'app.jank')).toHaveLength(0);
    expect(sdk.api.getSession()?.id).toBe('replacement');
  });

  it('drops paused and unsampled visits even while the public session ID stays the same', () => {
    const emit = setup();
    sdk.transports.pause();
    expect(captureFrameTarget(sdk.metas, sdk.transports)).toBeUndefined();
    emit();
    sdk.transports.unpause();
    const session = VolatileSessionsManager.fetchUserSession();
    if (!session) {
      throw new Error('Missing session');
    }
    VolatileSessionsManager.storeUserSession({ ...session, isSampled: false });
    expect(captureFrameTarget(sdk.metas, sdk.transports)).toBeUndefined();
    emit();
    expect(sink.items).toHaveLength(0);
  });

  it('batches a measured zero on the original screen and honors an application hook that drops a range', () => {
    const emit = setup({ batching: { enabled: true, itemLimit: 100, sendTimeout: 250 } });
    sdk.transports.addBeforeSendHooks((item) =>
      (item.payload as EventEvent).attributes?.['app.jank.threshold'] === '0.7' ? null : item
    );
    emit({ ...report, slowCount: 0, slowDelayNs: 0, slowMaxNs: 0 });
    expect(sink.items).toHaveLength(0);
    jest.advanceTimersByTime(250);
    const frames = sink.items.filter((i) => (i.payload as EventEvent).attributes?.['faro.jank.window_id']);
    expect(frames).toHaveLength(1);
    expect(frames[0]).toMatchObject({
      meta: { view: { name: 'Details' } },
      payload: {
        name: 'faro.jank.coverage',
        attributes: { 'app.jank.frame_count': '0', 'faro.jank.delay': '0' },
      },
    });
    expect((frames[0]?.payload as EventEvent).attributes).not.toHaveProperty('faro.jank.max_duration');
  });

  it('rejects the whole native window when either range or shared metadata is invalid', () => {
    const emit = setup();
    for (const invalid of [
      { endMs: NaN },
      { windowId: '' },
      { periodNs: 0 },
      { totalFrames: 1 },
      { frozenCount: -1 },
      { slowDelayNs: 0 },
      { slowMaxNs: 700_000_001 },
      { frozenMaxNs: 700_000_000 },
      { frozenCount: 0 },
      { slowCount: 0.5 },
      { totalFrames: 0 },
      { frozenDelayNs: 1 },
    ]) {
      emit({ ...report, ...invalid });
    }
    expect(sink.items).toHaveLength(0);
  });

  it('rejects an old session owner after teardown or restart with the same public session ID', () => {
    const emit = setup();
    const session = sdk.instrumentations.instrumentations.find((i) => i instanceof SessionInstrumentation);
    session?.unpatch?.();
    expect(captureFrameTarget(sdk.metas, sdk.transports)).toBeUndefined();
    emit();
    session?.initialize();
    sdk.api.setSession({ id: 'session-A' });
    sink.items.length = 0;
    emit();
    expect(sink.items).toHaveLength(0);
  });

  it('stops if the producer is removed by a capture listener or between the two ranges', () => {
    const emit = setup();
    let active = true;
    const remove = () => {
      active = false;
    };
    sdk.metas.addCaptureListener?.(remove);
    emit(report, () => active);
    expect(sink.items).toHaveLength(0);
    sdk.metas.removeCaptureListener?.(remove);
    active = true;
    sdk.transports.addBeforeSendHooks((item) => {
      remove();
      return item;
    });
    emit(report, () => active);
    expect(sink.items).toHaveLength(1);
    expect((sink.items[0]?.payload as EventEvent).attributes?.['app.jank.threshold']).toBe('0.016');
  });
});
