import type { NavigationState } from '@react-navigation/native';
import { AppState, NativeModules } from 'react-native';

import { initializeFaro } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import { createDataCollectionPolicy, setDataCollectionPolicy } from '../../dataCollection';
import { onNavigationStateChange } from '../../navigation';
import { SessionInstrumentation } from '../session';
import { VolatileSessionsManager } from '../session/sessionManager/VolatileSessionManager';

import { FrameMonitoringInstrumentation } from './instrumentation';

jest.mock('react-native', () => ({
  Platform: { OS: 'android' },
  AppState: { currentState: 'active', addEventListener: jest.fn(() => ({ remove: jest.fn() })) },
  NativeModules: {
    FaroReactNativeModule: {
      startFrameVisits: jest.fn(() => true),
      setFrameVisit: jest.fn(() => true),
      stopFrameVisits: jest.fn(),
      getFrameVisitReports: jest.fn(),
      startFrameMonitoring: jest.fn(),
    },
  },
}));

const native = NativeModules['FaroReactNativeModule'];
let frame: FrameMonitoringInstrumentation;
let session: SessionInstrumentation;

function start() {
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
  sdk.api.setView({ name: 'Catalog' });
  return { sdk, transport };
}

beforeEach(() => {
  jest.clearAllMocks();
  jest.useFakeTimers();
  AppState.currentState = 'active';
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
  const reports = transport.items.filter(
    (item) => 'name' in item.payload && item.payload.name === 'faro.jank.coverage'
  );
  expect(reports.map((item) => item.meta.view?.name)).toEqual(['Details', 'Details']);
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
  expect(transport.items.some((item) => 'name' in item.payload && item.payload.name === 'faro.jank.coverage')).toBe(
    false
  );
  native.getFrameVisitReports.mockResolvedValueOnce([healthyReport(after)]);
  await jest.advanceTimersByTimeAsync(1000);
  expect(
    transport.items.filter((item) => 'name' in item.payload && item.payload.name === 'faro.jank.coverage')
  ).toHaveLength(2);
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

it('does not switch to legacy measurements when the native observer declines a visit', async () => {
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
