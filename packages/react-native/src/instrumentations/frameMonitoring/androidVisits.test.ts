import type { NavigationState } from '@react-navigation/native';
import { AppState, NativeModules, Platform } from 'react-native';

import { initializeFaro } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import { createDataCollectionPolicy, setDataCollectionPolicy } from '../../dataCollection';
import { onNavigationStateChange } from '../../navigation';
import { SessionInstrumentation } from '../session';
import { VolatileSessionsManager } from '../session/sessionManager/VolatileSessionManager';

import { FrameMonitoringInstrumentation } from './instrumentation';

jest.mock('react-native', () => ({
  Platform: { OS: 'android', Version: 35 },
  AppState: { currentState: 'active', addEventListener: jest.fn(() => ({ remove: jest.fn() })) },
  NativeModules: {
    FaroReactNativeModule: {
      startFrameVisits: jest.fn(() => true),
      setFrameVisit: jest.fn(() => true),
      stopFrameVisits: jest.fn(),
      getFrameVisitReports: jest.fn(),
      startFrameMonitoring: jest.fn(),
      getFrameMetrics: jest.fn(),
      stopFrameMonitoring: jest.fn(),
    },
  },
}));

const native = NativeModules['FaroReactNativeModule'];
let frame: FrameMonitoringInstrumentation;
let session: SessionInstrumentation;

function start(initialView: string | null = 'Catalog') {
  frame = new FrameMonitoringInstrumentation({ androidPerViewFrames: true, refreshRatePollingInterval: 1000 });
  const transport = new MockTransport();
  session = new SessionInstrumentation();
  const sdk = initializeFaro(
    mockConfig({
      isolate: true,
      transports: [transport],
      instrumentations: [session, frame],
      sessionTracking: { enabled: true, persistent: false },
    })
  );
  if (initialView !== null) {
    sdk.api.setView({ name: initialView });
  }
  return { sdk, transport };
}

beforeEach(() => {
  jest.clearAllMocks();
  jest.useFakeTimers();
  AppState.currentState = 'active';
  native.startFrameVisits.mockImplementation(() => Number(Platform.Version) >= 26);
  native.getFrameVisitReports.mockResolvedValue([]);
});
afterEach(() => {
  frame?.unpatch();
  session?.unpatch();
  setDataCollectionPolicy(null);
  VolatileSessionsManager.removeUserSession();
  jest.useRealTimers();
});

function navigate(name: string, key: string) {
  onNavigationStateChange({
    routes: [{ name, key }],
    index: 0,
    key: 'stack',
    type: 'stack',
    stale: false,
  } as NavigationState);
}

function currentVisit(): string {
  return native.setFrameVisit.mock.calls.at(-1)[1];
}

function healthyReport(visitId: string) {
  return {
    visitId,
    windowId: 'window',
    endMs: Date.now(),
    periodNs: 1e9,
    totalFrames: 4,
    slowCount: 0,
    slowDelayNs: 0,
    slowMaxNs: 0,
    frozenCount: 0,
    frozenDelayNs: 0,
    frozenMaxNs: 0,
  };
}

function coverageReports(transport: MockTransport) {
  return transport.items.filter((item) => 'name' in item.payload && item.payload.name === 'faro.jank.coverage');
}

it('keeps separate visits for two route keys with the same display name', () => {
  start();
  navigate('Catalog', 'catalog-1');
  const first = currentVisit();
  navigate('Catalog', 'catalog-1');
  expect(currentVisit()).toBe(first);
  navigate('Catalog', 'catalog-2');
  expect(currentVisit()).not.toBe(first);
  expect(native.setFrameVisit.mock.calls.at(-2)[1]).toBeNull();
});

it('sends the closed Details visit after Catalog becomes active', async () => {
  const { sdk, transport } = start();
  sdk.api.setView({ name: 'Details' });
  const details = currentVisit();
  sdk.api.setView({ name: 'Catalog' });
  native.getFrameVisitReports.mockResolvedValueOnce([healthyReport(details)]);
  await jest.advanceTimersByTimeAsync(1000);
  expect(coverageReports(transport).map((item) => item.meta.view?.name)).toEqual(['Details', 'Details']);
});

it('keeps completed reports and the current visit when setSession only updates attributes', async () => {
  const { sdk, transport } = start();
  const catalog = currentVisit();
  sdk.api.setView({ name: 'Details' });
  const details = currentVisit();
  const sessionId = sdk.api.getSession()?.id;
  if (!sessionId) {
    throw new Error('Expected a sampled session');
  }
  sdk.api.setSession({ id: sessionId, attributes: { plan: 'pro' } });
  native.getFrameVisitReports.mockResolvedValueOnce([healthyReport(catalog)]);
  await jest.advanceTimersByTimeAsync(1000);

  expect(currentVisit()).toBe(details);
  expect(native.stopFrameVisits).not.toHaveBeenCalled();
  expect(coverageReports(transport).map((item) => [item.meta.view?.name, item.meta.session?.id])).toEqual([
    ['Catalog', sessionId],
    ['Catalog', sessionId],
  ]);
});

it('discards the visit if session metadata stays missing', async () => {
  const { sdk, transport } = start();
  const first = currentVisit();
  const missing = { session: undefined };
  sdk.metas.add(missing);
  await Promise.resolve();
  expect(native.stopFrameVisits).toHaveBeenCalledTimes(1);

  sdk.metas.remove(missing);
  expect(currentVisit()).not.toBe(first);
  native.getFrameVisitReports.mockResolvedValueOnce([healthyReport(first)]);
  await jest.advanceTimersByTimeAsync(1000);
  expect(coverageReports(transport)).toHaveLength(0);
});

it('discards the old visit when the session changes or its location permission changes', async () => {
  const { sdk, transport } = start();
  const initial = currentVisit();
  sdk.api.setSession({ id: 'replacement' });
  const replaced = currentVisit();
  expect(replaced).not.toBe(initial);
  sdk.api.setSession({ id: 'replacement', overrides: { geoLocationTrackingEnabled: false } });
  const afterOptOut = currentVisit();
  expect(afterOptOut).not.toBe(replaced);
  native.getFrameVisitReports.mockResolvedValueOnce([
    healthyReport(initial),
    healthyReport(replaced),
    healthyReport(afterOptOut),
  ]);
  await jest.advanceTimersByTimeAsync(1000);
  const coverage = coverageReports(transport);
  expect(coverage).toHaveLength(2);
  for (const item of coverage) {
    expect(item.meta.session).toMatchObject({ id: 'replacement', overrides: { geoLocationTrackingEnabled: false } });
  }
});

it('invalidates in-flight reports across background and foreground', async () => {
  const { transport } = start();
  const before = currentVisit();
  let finish!: (reports: unknown[]) => void;
  native.getFrameVisitReports.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    })
  );
  await jest.advanceTimersByTimeAsync(1000);
  const listeners = (AppState.addEventListener as jest.Mock).mock.calls.filter(([event]) => event === 'change');
  for (const state of ['background', 'active']) {
    for (const [, callback] of listeners) {
      callback(state);
    }
  }
  const after = currentVisit();
  expect(after).not.toBe(before);
  finish([healthyReport(before)]);
  await jest.advanceTimersByTimeAsync(0);
  expect(coverageReports(transport)).toHaveLength(0);
  native.getFrameVisitReports.mockResolvedValueOnce([healthyReport(after)]);
  await jest.advanceTimersByTimeAsync(1000);
  expect(coverageReports(transport)).toHaveLength(2);
});

it('resets the visit for a pause and resume between timer ticks', () => {
  const { sdk } = start();
  const first = currentVisit();
  const pause = sdk.pause;
  pause();
  expect(native.stopFrameVisits).toHaveBeenCalledTimes(1);
  sdk.transports.unpause();
  expect(currentVisit()).not.toBe(first);
  expect(native.startFrameVisits).toHaveBeenCalledTimes(2);
});

it('closes the in-memory visit immediately on collection opt-out', async () => {
  const policy = await createDataCollectionPolicy();
  setDataCollectionPolicy(policy);
  start();
  const first = currentVisit();
  const disabled = policy.disable();
  expect(native.stopFrameVisits).toHaveBeenCalledTimes(1);
  const enabled = policy.enable();
  expect(currentVisit()).not.toBe(first);
  await Promise.all([disabled, enabled]);
});

it('recovers from a native read that never returns', async () => {
  start();
  const before = currentVisit();
  native.getFrameVisitReports.mockReturnValueOnce(new Promise(() => {}));
  await jest.advanceTimersByTimeAsync(12_000);
  expect(native.startFrameVisits).toHaveBeenCalledTimes(2);
  expect(currentVisit()).not.toBe(before);
});

it('starts an Android visit on a named screen through the SDK', () => {
  start();
  expect(native.startFrameVisits).toHaveBeenCalledTimes(1);
  expect(native.setFrameVisit).toHaveBeenLastCalledWith(expect.any(String), expect.any(String));
  expect(native.startFrameMonitoring).not.toHaveBeenCalled();
});

it.each(['startFrameVisits', 'setFrameVisit', 'getFrameVisitReports', 'stopFrameVisits'])(
  'uses only the legacy monitor when the native module lacks %s',
  (method) => {
    const module = jest.replaceProperty(NativeModules, 'FaroReactNativeModule', { ...native, [method]: undefined });
    try {
      start();
      expect(native.startFrameMonitoring).toHaveBeenCalledTimes(1);
      expect(native.startFrameVisits).not.toHaveBeenCalled();
    } finally {
      module.restore();
    }
  }
);

function startWithPrivatePauseState() {
  const transport = new MockTransport();
  const sdk = initializeFaro(mockConfig({ isolate: true, transports: [transport], instrumentations: [] }));
  jest.spyOn(sdk.transports, 'isPaused').mockReturnValue(false);
  frame = new FrameMonitoringInstrumentation({ androidPerViewFrames: true, refreshRatePollingInterval: 1000 });
  sdk.instrumentations.add(frame);
  return transport;
}

it('sends legacy measurements when Core keeps its pause state private', async () => {
  const transport = startWithPrivatePauseState();
  native.getFrameMetrics.mockResolvedValueOnce({ slowFrames: 1, frozenFrames: 1, frozenDurationMs: 800 });

  await jest.advanceTimersByTimeAsync(1000);
  expect(transport.items.map((item) => item.payload)).toMatchObject([
    { type: 'app_frames_rate', values: { slow_frames: 1 } },
    { type: 'app_frozen_frame', values: { frozen_frames: 1 } },
  ]);
  frame.unpatch();
  await jest.advanceTimersByTimeAsync(1000);
  expect(native.startFrameVisits).not.toHaveBeenCalled();
  expect(native.getFrameVisitReports).not.toHaveBeenCalled();
  expect(native.startFrameMonitoring).toHaveBeenCalledTimes(1);
  expect(native.getFrameMetrics).toHaveBeenCalledTimes(1);
  expect(native.stopFrameMonitoring).toHaveBeenCalledTimes(1);
});

it('does not start the fallback until collection is enabled and drops reads across an opt-out', async () => {
  const policy = await createDataCollectionPolicy();
  await policy.disable();
  setDataCollectionPolicy(policy);
  const transport = startWithPrivatePauseState();
  await jest.advanceTimersByTimeAsync(1000);
  expect(native.startFrameMonitoring).not.toHaveBeenCalled();
  expect(native.getFrameMetrics).not.toHaveBeenCalled();

  const metrics = { slowFrames: 2, frozenFrames: 1, frozenDurationMs: 820 };
  let finishRead: ((value: typeof metrics) => void) | undefined;
  native.getFrameMetrics.mockReturnValueOnce(
    new Promise<typeof metrics>((resolve) => {
      finishRead = resolve;
    })
  );
  await policy.enable();
  await jest.advanceTimersByTimeAsync(1000);
  await policy.disable();
  await policy.enable();
  finishRead?.(metrics);
  await jest.advanceTimersByTimeAsync(0);
  expect(transport.items).toHaveLength(0);
  expect(native.stopFrameMonitoring).toHaveBeenCalledTimes(1);
  native.getFrameMetrics.mockResolvedValueOnce(metrics);
  await jest.advanceTimersByTimeAsync(1000);
  expect(transport.items).toHaveLength(2);
});

it('ignores a late policy notification after the fallback is removed', async () => {
  const policy = await createDataCollectionPolicy();
  const subscribe = jest.spyOn(policy, 'subscribe');
  setDataCollectionPolicy(policy);
  startWithPrivatePauseState();
  const notify = subscribe.mock.calls.at(-1)?.[0];
  expect(notify).toBeDefined();
  frame.unpatch();
  notify?.(true);
  await jest.advanceTimersByTimeAsync(1000);
  expect(native.startFrameMonitoring).toHaveBeenCalledTimes(1);
  expect(native.getFrameMetrics).not.toHaveBeenCalled();
});

it.each([21, 24, 25])('keeps legacy measurements on Android API %i with per-visit tracking enabled', async (api) => {
  const version = jest.replaceProperty(Platform, 'Version', api);
  try {
    const { transport } = start();
    native.getFrameMetrics.mockResolvedValueOnce({ slowFrames: 2, frozenFrames: 1, frozenDurationMs: 800 });
    await jest.advanceTimersByTimeAsync(1000);
    expect(transport.items.filter((item) => item.type === 'measurement').map((item) => item.payload)).toMatchObject([
      { type: 'app_frames_rate', values: { slow_frames: 2 } },
      { type: 'app_frozen_frame', values: { frozen_frames: 1 } },
    ]);
    expect(native.startFrameVisits).not.toHaveBeenCalled();
    expect(native.startFrameMonitoring).toHaveBeenCalledTimes(1);
    frame.unpatch();
    expect(native.stopFrameMonitoring).toHaveBeenCalledTimes(1);
  } finally {
    version.restore();
  }
});

it('arms the listener before the first view on API 26 but only counts a named visit', async () => {
  const version = jest.replaceProperty(Platform, 'Version', 26);
  try {
    const { sdk } = start(null);
    expect(native.startFrameVisits).toHaveBeenCalledTimes(1);
    const producer = native.startFrameVisits.mock.calls[0][0];
    await jest.advanceTimersByTimeAsync(1000);
    expect(native.setFrameVisit).not.toHaveBeenCalled();
    expect(native.getFrameVisitReports).not.toHaveBeenCalled();
    sdk.api.setView({ name: 'Details' });
    expect(native.setFrameVisit).toHaveBeenCalledWith(producer, expect.any(String));
    await jest.advanceTimersByTimeAsync(1000);
    expect(native.startFrameVisits).toHaveBeenCalledTimes(1);
    expect(native.getFrameVisitReports).toHaveBeenCalledTimes(1);
    expect(native.startFrameMonitoring).not.toHaveBeenCalled();
  } finally {
    version.restore();
  }
});

it('stops a waiting listener on opt-out and never starts a visit while disabled', async () => {
  const policy = await createDataCollectionPolicy();
  setDataCollectionPolicy(policy);
  const { sdk } = start(null);
  const producer = native.startFrameVisits.mock.calls[0][0];
  await policy.disable();
  expect(native.stopFrameVisits).toHaveBeenCalledWith(producer);
  sdk.api.setView({ name: 'Landing' });
  await jest.advanceTimersByTimeAsync(1000);
  expect(native.setFrameVisit).not.toHaveBeenCalled();
  expect(native.getFrameVisitReports).not.toHaveBeenCalled();
  await policy.enable();
  expect(native.startFrameVisits).toHaveBeenCalledTimes(2);
  expect(native.setFrameVisit).toHaveBeenCalledWith(native.startFrameVisits.mock.calls[1][0], expect.any(String));
});

it('does not arm a listener for a paused or unsampled session without a view', async () => {
  const { sdk } = start(null);
  sdk.pause();
  expect(native.stopFrameVisits).toHaveBeenCalledTimes(1);
  const stored = VolatileSessionsManager.fetchUserSession();
  if (!stored) {
    throw new Error('Missing session');
  }
  VolatileSessionsManager.storeUserSession({ ...stored, isSampled: false });
  sdk.transports.unpause();
  await jest.advanceTimersByTimeAsync(1000);
  expect(native.startFrameVisits).toHaveBeenCalledTimes(1);
  expect(native.setFrameVisit).not.toHaveBeenCalled();
  expect(native.getFrameVisitReports).not.toHaveBeenCalled();
});

it('does not mix in legacy data if a supported Android observer unexpectedly declines a visit', async () => {
  await native.startFrameVisits.withImplementation(
    () => false,
    async () => {
      start();
      await jest.advanceTimersByTimeAsync(1000);
      expect(native.startFrameVisits).toHaveBeenCalled();
      expect(native.getFrameVisitReports).not.toHaveBeenCalled();
      expect(native.startFrameMonitoring).not.toHaveBeenCalled();
    }
  );
});
