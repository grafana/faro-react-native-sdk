import { AppState, type AppStateStatus, NativeModules } from 'react-native';

import { initializeFaro } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import { StartupInstrumentation } from './index';

jest.mock('react-native', () => ({
  AppState: { currentState: 'active', addEventListener: jest.fn() },
  NativeModules: { FaroReactNativeModule: { getAppStartDuration: jest.fn() } },
}));

describe('StartupInstrumentation', () => {
  let listeners: Set<(state: AppStateStatus) => void>;
  let frames: Map<number, FrameRequestCallback>;
  let instrumentation: StartupInstrumentation;
  let transport: MockTransport;

  beforeEach(() => {
    jest.useFakeTimers();
    jest.clearAllMocks();
    listeners = new Set();
    frames = new Map();
    let nextFrameId = 0;
    jest.spyOn(global, 'requestAnimationFrame').mockImplementation((callback) => {
      const id = nextFrameId++;
      frames.set(id, callback);
      return id;
    });
    jest.spyOn(global, 'cancelAnimationFrame').mockImplementation((id) => {
      if (id != null) {
        frames.delete(id);
      }
    });
    jest.mocked(AppState.addEventListener).mockImplementation((_event, listener) => {
      listeners.add(listener);
      return { remove: jest.fn(() => listeners.delete(listener)) };
    });
    NativeModules['FaroReactNativeModule'].getAppStartDuration.mockReset().mockReturnValue(0);
    instrumentation = new StartupInstrumentation();
    transport = new MockTransport();
  });

  afterEach(() => {
    instrumentation.unpatch();
    jest.clearAllTimers();
    jest.restoreAllMocks();
    jest.useRealTimers();
  });

  function initialize() {
    // Core 2.8.2 only removes the last registered instrumentation.
    return initializeFaro(mockConfig({ transports: [transport], instrumentations: [instrumentation] }));
  }

  function changeState(state: AppStateStatus) {
    listeners.forEach((listener) => listener(state));
  }

  function drawFrame() {
    jest.advanceTimersByTime(16);
    const callbacks = Array.from(frames.values());
    frames.clear();
    callbacks.forEach((callback) => callback(16));
  }

  it.each([NaN, Infinity, -Infinity, undefined, null, '120', {}])(
    'drops an invalid native duration: %p',
    (duration) => {
      NativeModules['FaroReactNativeModule'].getAppStartDuration.mockReturnValue(duration);
      initialize();
      jest.advanceTimersByTime(100);

      expect(transport.items).toHaveLength(0);
      expect(jest.getTimerCount()).toBe(0);
    }
  );

  it.each([-1, 60_000.001])('drops an out-of-range cold-start duration of %s ms', (duration) => {
    NativeModules['FaroReactNativeModule'].getAppStartDuration.mockReturnValue(duration);
    initialize();
    jest.advanceTimersByTime(100);

    expect(transport.items).toHaveLength(0);
    expect(jest.getTimerCount()).toBe(0);
  });

  it.each([0.001, 60_000])('preserves a valid cold-start duration of %s ms', (duration) => {
    NativeModules['FaroReactNativeModule'].getAppStartDuration.mockReturnValue(duration);
    initialize();
    jest.advanceTimersByTime(100);

    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({
      type: 'app_startup',
      values: { appStartDuration: duration, coldStart: 1 },
    });
  });

  it('does not count an inactive interruption as a warm start', () => {
    initialize();
    changeState('inactive');
    changeState('active');
    drawFrame();

    expect(transport.items).toHaveLength(0);
  });

  it('cancels a missing frame after one minute and ignores it during the next return', () => {
    initialize();
    changeState('background');
    changeState('active');
    const frame = Array.from(frames.values())[0];
    expect(frame).toEqual(expect.any(Function));
    jest.advanceTimersByTime(60_001);

    expect(global.cancelAnimationFrame).toHaveBeenCalledWith(0);
    expect(frames.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
    expect(transport.items).toHaveLength(0);
    changeState('background');
    changeState('active');
    frame?.(60_001);
    expect(frames.size).toBe(1);
    expect(jest.getTimerCount()).toBe(1);
    drawFrame();
    expect(jest.getTimerCount()).toBe(0);
    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({ values: { appStartDuration: 16, coldStart: 0 } });
  });

  it('drops a late frame even when its expiry timer has not run', () => {
    initialize();
    changeState('background');
    changeState('active');
    jest.spyOn(performance, 'now').mockReturnValueOnce(60_000.125);
    drawFrame();

    expect(transport.items).toHaveLength(0);
    expect(jest.getTimerCount()).toBe(0);
  });

  it('does not let a queued timeout cancel a newer return', () => {
    initialize();
    const timers = jest.spyOn(global, 'setTimeout');
    changeState('background');
    changeState('active');
    expect(timers).toHaveBeenCalledWith(expect.any(Function), 60_000);
    const oldTimeout = timers.mock.calls[0]?.[0];
    expect(oldTimeout).toEqual(expect.any(Function));
    changeState('inactive');
    expect(jest.getTimerCount()).toBe(0);
    changeState('background');
    changeState('active');
    if (typeof oldTimeout === 'function') {
      oldTimeout();
    }

    expect(frames.size).toBe(1);
    drawFrame();
    expect(transport.items).toHaveLength(1);
    expect(jest.getTimerCount()).toBe(0);
  });

  it('keeps the boundary frame if a native timer fires early', () => {
    initialize();
    changeState('background');
    changeState('active');
    jest.spyOn(performance, 'now').mockReturnValueOnce(59_999).mockReturnValueOnce(60_000);
    jest.advanceTimersByTime(60_001);
    expect(jest.getTimerCount()).toBe(1);
    const frame = Array.from(frames.values())[0];
    frames.clear();
    frame?.(60_000);

    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({ values: { appStartDuration: 60_000, coldStart: 0 } });
    expect(jest.getTimerCount()).toBe(0);
  });

  it('expires the remaining wait after an early timer', () => {
    initialize();
    changeState('background');
    changeState('active');
    jest.spyOn(performance, 'now').mockReturnValueOnce(59_900).mockReturnValueOnce(60_001);
    jest.advanceTimersByTime(60_000);
    expect(frames.size).toBe(1);
    jest.advanceTimersByTime(101);
    expect(frames.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
    expect(transport.items).toHaveLength(0);
  });

  it.each([NaN, 59_999])('stops waiting when the expiry clock fails or stalls at %s', (value) => {
    initialize();
    changeState('background');
    changeState('active');
    jest.spyOn(performance, 'now').mockReturnValueOnce(59_999).mockReturnValueOnce(value);
    jest.advanceTimersByTime(60_002);
    expect(frames.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
    expect(transport.items).toHaveLength(0);
  });

  it('preserves a warm start of exactly one minute', () => {
    initialize();
    changeState('background');
    changeState('active');
    jest.advanceTimersByTime(60_000);
    const frame = Array.from(frames.values())[0];
    frames.clear();
    frame?.(60_000);

    expect(jest.getTimerCount()).toBe(0);
    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({ values: { appStartDuration: 60_000, coldStart: 0 } });
  });

  it.each([-3_600_000, 3_600_000])('ignores a wall-clock adjustment of %s ms during a warm start', (adjustment) => {
    initialize();
    changeState('background');
    changeState('active');
    jest.setSystemTime(Date.now() + adjustment);
    drawFrame();

    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({ values: { appStartDuration: 16, coldStart: 0 } });
  });

  it('does not queue a return when the monotonic clock is unavailable', () => {
    initialize();
    const clock = jest.spyOn(performance, 'now').mockImplementationOnce(() => {
      throw new Error('clock unavailable');
    });
    changeState('background');

    expect(() => changeState('active')).not.toThrow();
    expect(frames.size).toBe(0);
    expect(transport.items).toHaveLength(0);
    clock.mockRestore();
    changeState('active');
    expect(frames.size).toBe(0);
    changeState('background');
    changeState('active');
    drawFrame();
    expect(transport.items).toHaveLength(1);
  });

  it('drops a return if reading its end time fails', () => {
    initialize();
    changeState('background');
    changeState('active');
    jest.spyOn(performance, 'now').mockImplementationOnce(() => {
      throw new Error('clock unavailable');
    });

    expect(drawFrame).not.toThrow();
    expect(transport.items).toHaveLength(0);
    expect(frames.size).toBe(0);
  });

  it.each([NaN, Infinity, -1])('does not queue a return with an invalid start timestamp: %s', (timestamp) => {
    initialize();
    jest.spyOn(performance, 'now').mockReturnValueOnce(timestamp);
    changeState('background');
    changeState('active');

    expect(frames.size).toBe(0);
    expect(transport.items).toHaveLength(0);
  });

  it.each([NaN, Infinity, -1, 5])('drops an invalid or backwards end timestamp: %s', (timestamp) => {
    initialize();
    jest.spyOn(performance, 'now').mockReturnValueOnce(10).mockReturnValueOnce(timestamp);
    changeState('background');
    changeState('active');
    drawFrame();

    expect(transport.items).toHaveLength(0);
    expect(frames.size).toBe(0);
  });

  it('does not fall back to the wall clock if performance is missing', () => {
    initialize();
    const descriptor = Object.getOwnPropertyDescriptor(global, 'performance');
    try {
      Object.defineProperty(global, 'performance', { configurable: true, value: undefined });
      changeState('background');
      expect(() => changeState('active')).not.toThrow();
      expect(frames.size).toBe(0);
      expect(transport.items).toHaveLength(0);
    } finally {
      if (descriptor) {
        Object.defineProperty(global, 'performance', descriptor);
      } else {
        Reflect.deleteProperty(global, 'performance');
      }
    }
  });

  it.each<AppStateStatus>(['background', 'inactive'])('discards a pending warm start on %s', (state) => {
    initialize();
    changeState('background');
    changeState('active');
    const pendingFrame = Array.from(frames.values())[0];
    expect(pendingFrame).toEqual(expect.any(Function));

    changeState(state);
    jest.advanceTimersByTime(16);
    pendingFrame?.(16);

    expect(transport.items).toHaveLength(0);
    expect(frames.size).toBe(0);
  });

  it('removes listeners and queued measurements through the Faro lifecycle', () => {
    NativeModules['FaroReactNativeModule'].getAppStartDuration.mockReturnValue(120);
    const faro = initialize();
    changeState('background');
    changeState('active');
    const pendingFrame = Array.from(frames.values())[0];
    const retainedListener = Array.from(listeners)[0];
    expect(pendingFrame).toEqual(expect.any(Function));
    expect(retainedListener).toEqual(expect.any(Function));

    faro.instrumentations.remove(instrumentation);
    expect(listeners.size).toBe(0);
    expect(frames.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
    jest.advanceTimersByTime(100);
    pendingFrame?.(100);
    retainedListener?.('background');
    retainedListener?.('active');
    drawFrame();

    expect(transport.items).toHaveLength(0);
    expect(listeners.size).toBe(0);
    expect(frames.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
  });

  it.each<{ states: AppStateStatus[] }>([
    { states: ['background', 'active'] },
    { states: ['inactive', 'background', 'inactive', 'active'] },
    { states: ['background', 'background', 'active', 'active'] },
  ])('captures one warm measurement for $states', ({ states }) => {
    initialize();
    states.forEach(changeState);
    drawFrame();

    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({
      type: 'app_startup',
      values: { appStartDuration: 16, coldStart: 0 },
    });
    changeState('active');
    drawFrame();
    expect(transport.items).toHaveLength(1);
  });

  it('does not let a cancelled callback finish a later return', () => {
    initialize();
    changeState('background');
    changeState('active');
    const oldFrame = Array.from(frames.values())[0];
    expect(oldFrame).toEqual(expect.any(Function));
    changeState('background');
    jest.advanceTimersByTime(1000);
    changeState('active');

    oldFrame?.(1000);
    expect(transport.items).toHaveLength(0);
    expect(frames.size).toBe(1);
    drawFrame();
    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({ values: { appStartDuration: 16, coldStart: 0 } });
  });

  it('does not retry an interrupted return without another background transition', () => {
    initialize();
    ['background', 'active', 'inactive', 'active'].forEach((state) => changeState(state as AppStateStatus));
    drawFrame();
    expect(transport.items).toHaveLength(0);
  });

  it('keeps initialization and teardown idempotent', () => {
    NativeModules['FaroReactNativeModule'].getAppStartDuration.mockReturnValue(120);
    initialize();
    const listener = Array.from(listeners)[0];
    jest.advanceTimersByTime(50);
    instrumentation.initialize();
    expect(Array.from(listeners)).toEqual([listener]);
    expect(NativeModules['FaroReactNativeModule'].getAppStartDuration).toHaveBeenCalledTimes(1);
    expect(jest.getTimerCount()).toBe(1);
    jest.advanceTimersByTime(50);
    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({
      type: 'app_startup',
      values: { appStartDuration: 120, coldStart: 1 },
    });
    instrumentation.unpatch();
    instrumentation.destroy();
    expect(listeners.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
  });

  it('ignores retained callbacks after removing and reusing the same instance', () => {
    NativeModules['FaroReactNativeModule'].getAppStartDuration.mockReturnValue(120);
    const timers = jest.spyOn(global, 'setTimeout');
    const faro = initialize();
    const coldCallback = timers.mock.calls.find(([, delay]) => delay === 100)?.[0];
    const oldListener = Array.from(listeners)[0];
    changeState('background');
    changeState('active');
    const oldFrame = Array.from(frames.values())[0];
    expect(oldFrame).toEqual(expect.any(Function));
    expect(oldListener).toEqual(expect.any(Function));
    expect(coldCallback).toEqual(expect.any(Function));
    faro.instrumentations.remove(instrumentation);
    faro.instrumentations.add(instrumentation);
    jest.advanceTimersByTime(16);

    oldListener?.('background');
    oldListener?.('active');
    oldFrame?.(16);
    if (typeof coldCallback === 'function') {
      coldCallback();
    }
    expect(transport.items).toHaveLength(0);
    expect(frames.size).toBe(0);
    expect(listeners.size).toBe(1);
    // Reinitialization retains the existing cold-start capture behavior.
    jest.advanceTimersByTime(100);
    expect(transport.items).toHaveLength(1);
    changeState('background');
    changeState('active');
    drawFrame();
    expect(transport.items).toHaveLength(2);
  });

  it('does not carry background eligibility into a new lifecycle', () => {
    const faro = initialize();
    changeState('background');
    faro.instrumentations.remove(instrumentation);
    faro.instrumentations.add(instrumentation);
    changeState('active');
    expect(frames.size).toBe(0);
    drawFrame();

    expect(transport.items).toHaveLength(0);
  });

  it('captures a fresh cold start when registered with another Faro instance', () => {
    const getter = NativeModules['FaroReactNativeModule'].getAppStartDuration;
    getter.mockReturnValueOnce(120).mockReturnValueOnce(240);
    initialize();
    jest.advanceTimersByTime(100);
    expect(transport.items).toHaveLength(1);

    const nextTransport = new MockTransport();
    initializeFaro(mockConfig({ transports: [nextTransport], instrumentations: [instrumentation] }));
    jest.advanceTimersByTime(100);

    expect(nextTransport.items).toHaveLength(1);
    expect(nextTransport.items[0]?.payload).toMatchObject({
      type: 'app_startup',
      values: { appStartDuration: 240, coldStart: 1 },
    });
    expect(transport.items).toHaveLength(1);
    expect(listeners.size).toBe(1);
  });

  it('drops pending work and retained callbacks when registered with another Faro instance', () => {
    const getter = NativeModules['FaroReactNativeModule'].getAppStartDuration;
    getter.mockReturnValueOnce(120).mockReturnValueOnce(240);
    const timers = jest.spyOn(global, 'setTimeout');
    initialize();
    const oldColdCallback = timers.mock.calls.find(([, delay]) => delay === 100)?.[0];
    const oldListener = Array.from(listeners)[0];
    changeState('background');
    changeState('active');
    const oldFrame = Array.from(frames.values())[0];
    expect(oldColdCallback).toEqual(expect.any(Function));
    expect(oldListener).toEqual(expect.any(Function));
    expect(oldFrame).toEqual(expect.any(Function));

    const nextTransport = new MockTransport();
    const nextFaro = initializeFaro(mockConfig({ transports: [nextTransport], instrumentations: [instrumentation] }));
    expect(listeners.size).toBe(1);
    expect(Array.from(listeners)).not.toContain(oldListener);
    expect(frames.size).toBe(0);
    expect(jest.getTimerCount()).toBe(1);
    jest.advanceTimersByTime(16);
    oldListener?.('background');
    oldListener?.('active');
    oldFrame?.(16);
    if (typeof oldColdCallback === 'function') {
      oldColdCallback();
    }
    expect(transport.items).toHaveLength(0);
    expect(nextTransport.items).toHaveLength(0);
    expect(frames.size).toBe(0);

    jest.advanceTimersByTime(84);
    expect(nextTransport.items).toHaveLength(1);
    expect(nextTransport.items[0]?.payload).toMatchObject({
      values: { appStartDuration: 240, coldStart: 1 },
    });
    changeState('background');
    changeState('active');
    drawFrame();
    expect(nextTransport.items).toHaveLength(2);
    expect(nextTransport.items[1]?.payload).toMatchObject({
      values: { appStartDuration: 16, coldStart: 0 },
    });
    expect(transport.items).toHaveLength(0);

    nextFaro.instrumentations.remove(instrumentation);
    expect(listeners.size).toBe(0);
    expect(frames.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
  });

  it('does not carry background eligibility into another Faro instance', () => {
    initialize();
    changeState('background');
    const nextTransport = new MockTransport();
    initializeFaro(mockConfig({ transports: [nextTransport], instrumentations: [instrumentation] }));
    changeState('active');
    expect(frames.size).toBe(0);
    drawFrame();

    expect(transport.items).toHaveLength(0);
    expect(nextTransport.items).toHaveLength(0);
    changeState('background');
    changeState('active');
    drawFrame();
    expect(nextTransport.items).toHaveLength(1);
    expect(transport.items).toHaveLength(0);
  });

  it('stays disabled when configured off', () => {
    instrumentation = new StartupInstrumentation({ enabled: false });
    initialize();
    expect(listeners.size).toBe(0);
    expect(jest.getTimerCount()).toBe(0);
    expect(NativeModules['FaroReactNativeModule'].getAppStartDuration).not.toHaveBeenCalled();
  });

  it('still tracks warm starts when the native cold-start getter throws', () => {
    const logError = jest.spyOn(console, 'error').mockImplementation(() => {});
    NativeModules['FaroReactNativeModule'].getAppStartDuration.mockImplementationOnce(() => {
      throw new Error('native getter failed');
    });
    initialize();
    changeState('background');
    changeState('active');
    drawFrame();
    expect(transport.items).toHaveLength(1);
    expect(transport.items[0]?.payload).toMatchObject({ values: { coldStart: 0 } });
    expect(logError).toHaveBeenCalled();
  });

  it('still tracks warm starts when the native cold-start getter is missing', () => {
    const nativeModule = NativeModules['FaroReactNativeModule'];
    const getter = nativeModule.getAppStartDuration;
    nativeModule.getAppStartDuration = undefined;
    try {
      initialize();
      changeState('background');
      changeState('active');
      drawFrame();
      expect(transport.items).toHaveLength(1);
      expect(transport.items[0]?.payload).toMatchObject({ values: { coldStart: 0 } });
    } finally {
      nativeModule.getAppStartDuration = getter;
    }
  });

  it('does not emit a zero-duration warm measurement', () => {
    initialize();
    changeState('background');
    changeState('active');
    const frame = Array.from(frames.values())[0];
    expect(frame).toEqual(expect.any(Function));
    frame?.(0);
    expect(transport.items).toHaveLength(0);
  });
});
