import { AppState, NativeEventEmitter, NativeModules, Platform } from 'react-native';

import { type EventEvent, initializeFaro, type TransportItem } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import { classifySessionActivity, SessionActivityKind } from '../session/sessionActivity';

import {
  ANDROID_APP_STATE_ATTRIBUTE,
  AppStateInstrumentation,
  EVENT_APP_LIFECYCLE,
  IOS_APP_STATE_ATTRIBUTE,
  isStartingStateLifecycleEvent,
  NATIVE_APP_LIFECYCLE_EVENT,
} from './index';
import { isNativeLifecycleRunning } from './nativeLifecycle';

type NativeListener = (change: unknown) => void;

const mockNativeListeners: Array<{ eventName: string; listener: NativeListener; remove: jest.Mock }> = [];

jest.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  AppState: { currentState: 'active', addEventListener: jest.fn() },
  NativeModules: {
    FaroReactNativeModule: {
      startAppLifecycle: jest.fn(),
      stopAppLifecycle: jest.fn(),
      addListener: jest.fn(),
      removeListeners: jest.fn(),
    },
  },
  NativeEventEmitter: jest.fn().mockImplementation(() => ({
    addListener: jest.fn((eventName: string, listener: NativeListener) => {
      const subscription = {
        eventName,
        listener,
        remove: jest.fn(() => {
          const index = mockNativeListeners.indexOf(subscription);
          if (index > -1) {
            mockNativeListeners.splice(index, 1);
          }
        }),
      };
      mockNativeListeners.push(subscription);
      return subscription;
    }),
  })),
}));

function nativeModule() {
  return NativeModules['FaroReactNativeModule'] as {
    startAppLifecycle: jest.Mock;
    stopAppLifecycle: jest.Mock;
  };
}

function emitNative(state: unknown, timestamp: unknown = Date.now(), isStartingState?: boolean) {
  mockNativeListeners
    .filter((subscription) => subscription.eventName === NATIVE_APP_LIFECYCLE_EVENT)
    .forEach((subscription) => subscription.listener({ state, timestamp, isStartingState }));
}

function lifecycleEvents(transport: MockTransport): EventEvent[] {
  return transport.items
    .map((item) => item as TransportItem<EventEvent>)
    .filter((item) => item.type === 'event')
    .map((item) => item.payload);
}

// Unpatched after each test, so the native lifecycle mark doesn't leak into the next one.
const setUpInstrumentations: AppStateInstrumentation[] = [];

function setup(batching?: Parameters<typeof mockConfig>[0]['batching']) {
  const transport = new MockTransport();
  const { api, config, transports } = initializeFaro(
    mockConfig({
      transports: [transport],
      instrumentations: [new AppStateInstrumentation()],
      ...(batching ? { batching } : {}),
    })
  );
  const instrumentation = config.instrumentations?.[0] as AppStateInstrumentation;
  setUpInstrumentations.push(instrumentation);
  return { api, transport, transports, instrumentation };
}

describe('AppStateInstrumentation', () => {
  let appStateListeners: Array<(state: string) => void> = [];

  afterEach(() => {
    setUpInstrumentations.splice(0).forEach((instrumentation) => instrumentation.unpatch());
  });

  beforeEach(() => {
    jest.clearAllMocks();
    mockNativeListeners.length = 0;
    appStateListeners = [];
    (Platform as { OS: string }).OS = 'ios';
    (NativeModules as Record<string, unknown>)['FaroReactNativeModule'] = {
      startAppLifecycle: jest.fn(),
      stopAppLifecycle: jest.fn(),
      addListener: jest.fn(),
      removeListeners: jest.fn(),
    };

    (AppState as any).currentState = 'active';
    (AppState as any).addEventListener = jest.fn((_event: string, handler: (state: string) => void) => {
      appStateListeners.push(handler);
      return {
        remove: jest.fn(() => {
          const index = appStateListeners.indexOf(handler);
          if (index > -1) {
            appStateListeners.splice(index, 1);
          }
        }),
      };
    });
  });

  describe('initialization', () => {
    it('should have correct name and version', () => {
      const instrumentation = new AppStateInstrumentation();
      expect(instrumentation.name).toBe('@grafana/faro-react-native:instrumentation-appstate');
      expect(typeof instrumentation.version).toBe('string');
    });

    it('subscribes to native lifecycle changes before starting native delivery', () => {
      setup();

      expect(NativeEventEmitter).toHaveBeenCalledWith(nativeModule());
      expect(mockNativeListeners.map((subscription) => subscription.eventName)).toEqual([NATIVE_APP_LIFECYCLE_EVENT]);
      expect(nativeModule().startAppLifecycle).toHaveBeenCalledTimes(1);
    });

    it('sends nothing until native code reports a state', () => {
      const { transport } = setup();

      appStateListeners.forEach((listener) => listener('background'));
      appStateListeners.forEach((listener) => listener('active'));

      expect(transport.items).toHaveLength(0);
    });

    it('does not observe lifecycle on other platforms', () => {
      (Platform as { OS: string }).OS = 'web';
      const { transport } = setup();

      expect(NativeEventEmitter).not.toHaveBeenCalled();
      expect(nativeModule().startAppLifecycle).not.toHaveBeenCalled();
      emitNative('active');
      expect(transport.items).toHaveLength(0);
    });

    it('keeps working without the native module', () => {
      delete (NativeModules as Record<string, unknown>)['FaroReactNativeModule'];

      expect(() => setup()).not.toThrow();
      expect(NativeEventEmitter).not.toHaveBeenCalled();
      expect(isNativeLifecycleRunning()).toBe(false);
    });

    it('marks native lifecycle as running from start until unpatch', () => {
      expect(isNativeLifecycleRunning()).toBe(false);
      const { instrumentation } = setup();

      expect(isNativeLifecycleRunning()).toBe(true);
      instrumentation.unpatch();
      instrumentation.unpatch();
      expect(isNativeLifecycleRunning()).toBe(false);
    });

    it('does not mark native lifecycle as running when starting it fails', () => {
      nativeModule().startAppLifecycle.mockImplementation(() => {
        throw new Error('not linked');
      });
      const { instrumentation } = setup();

      expect(isNativeLifecycleRunning()).toBe(false);
      instrumentation.unpatch();
      expect(isNativeLifecycleRunning()).toBe(false);
    });
  });

  describe('device.app.lifecycle on iOS', () => {
    it('emits each native state with exactly one ios.app.state attribute', () => {
      const { transport } = setup();

      ['inactive', 'active', 'inactive', 'background', 'foreground', 'active', 'terminate'].forEach((state) =>
        emitNative(state)
      );

      const events = lifecycleEvents(transport);
      expect(events.map((event) => event.name)).toEqual(Array(7).fill(EVENT_APP_LIFECYCLE));
      expect(events.map((event) => event.attributes)).toEqual(
        ['inactive', 'active', 'inactive', 'background', 'foreground', 'active', 'terminate'].map((state) => ({
          [IOS_APP_STATE_ATTRIBUTE]: state,
        }))
      );
    });

    it('uses the time native code observed the change', () => {
      const { transport } = setup();
      const observedAt = Date.parse('2026-12-15T09:12:04.318Z');

      emitNative('background', observedAt);

      const [event] = lifecycleEvents(transport);
      expect(event?.timestamp).toBe('2026-12-15T09:12:04.318Z');
    });

    it('sends no fromState, toState, duration or timestamp attributes', () => {
      const { transport } = setup();

      emitNative('active');
      emitNative('background');

      lifecycleEvents(transport).forEach((event) => {
        expect(Object.keys(event.attributes ?? {})).toEqual([IOS_APP_STATE_ATTRIBUTE]);
      });
    });

    it('sends nothing when a value repeats the last one sent', () => {
      const { transport } = setup();

      emitNative('active');
      emitNative('active');
      emitNative('background');
      emitNative('background');
      emitNative('foreground');

      expect(lifecycleEvents(transport).map((event) => event.attributes?.[IOS_APP_STATE_ATTRIBUTE])).toEqual([
        'active',
        'background',
        'foreground',
      ]);
    });

    it('ignores values that are not iOS states', () => {
      const { transport } = setup();

      emitNative('created');
      emitNative('extension');
      emitNative(undefined);

      expect(transport.items).toHaveLength(0);
    });

    it('sends background and terminate at once when batching is on', () => {
      jest.useFakeTimers();
      try {
        const { transport } = setup({ enabled: true, sendTimeout: 10_000, itemLimit: 50 });

        emitNative('inactive');
        expect(lifecycleEvents(transport)).toHaveLength(0);

        emitNative('background');
        expect(lifecycleEvents(transport).map((event) => event.attributes?.[IOS_APP_STATE_ATTRIBUTE])).toEqual([
          'background',
        ]);

        emitNative('terminate');
        expect(lifecycleEvents(transport).map((event) => event.attributes?.[IOS_APP_STATE_ATTRIBUTE])).toEqual([
          'background',
          'terminate',
        ]);
      } finally {
        jest.useRealTimers();
      }
    });

    it('sends background and terminate at once during an open user action', () => {
      jest.useFakeTimers();
      try {
        const { api, transport } = setup({ enabled: true, sendTimeout: 10_000, itemLimit: 50 });
        const action = api.startUserAction('open-link');
        expect(action).toBeDefined();

        emitNative('background');
        emitNative('terminate');
        expect(lifecycleEvents(transport).map((event) => event.attributes?.[IOS_APP_STATE_ATTRIBUTE])).toEqual([
          'background',
          'terminate',
        ]);
        // They describe the app, so they aren't linked to the action.
        expect(lifecycleEvents(transport).every((event) => !('action' in event))).toBe(true);
      } finally {
        jest.useRealTimers();
      }
    });

    it.each([
      ['without batching', undefined, 'inactive'],
      ['when a state is sent at once', { enabled: true, sendTimeout: 10_000, itemLimit: 50 }, 'background'],
    ])('catches a beforeSend hook that throws %s, and sends the next state', (_case, batching, state) => {
      jest.useFakeTimers();
      try {
        const { transport, instrumentation, transports } = setup(batching);
        const logError = jest.spyOn(instrumentation, 'logError').mockImplementation(() => {});
        const error = new Error('hook failed');
        const hook = jest
          .fn((item: TransportItem) => item)
          .mockImplementationOnce(() => {
            throw error;
          });
        transports.addBeforeSendHooks(hook as Parameters<typeof transports.addBeforeSendHooks>[0]);
        const execute = transports.execute;

        expect(() => emitNative(state)).not.toThrow();
        expect(logError).toHaveBeenCalledWith('Failed to send app lifecycle event', error);
        expect(lifecycleEvents(transport)).toHaveLength(0);
        expect(transports.execute).toBe(execute);

        emitNative('terminate');
        expect(lifecycleEvents(transport).map((event) => event.attributes?.[IOS_APP_STATE_ATTRIBUTE])).toEqual([
          'terminate',
        ]);
      } finally {
        jest.useRealTimers();
      }
    });

    it('does not hold other states for an open user action', () => {
      const { api, transport } = setup();
      api.startUserAction('tap');

      emitNative('inactive');
      expect(lifecycleEvents(transport).map((event) => event.attributes?.[IOS_APP_STATE_ATTRIBUTE])).toEqual([
        'inactive',
      ]);
      expect('action' in (lifecycleEvents(transport)[0] ?? {})).toBe(false);
    });

    it('no longer sends app_lifecycle_changed', () => {
      const { transport } = setup();

      appStateListeners.forEach((listener) => listener('background'));
      emitNative('background');
      appStateListeners.forEach((listener) => listener('active'));
      emitNative('foreground');

      expect(lifecycleEvents(transport).some((event) => event.name === 'app_lifecycle_changed')).toBe(false);
    });
  });

  describe('device.app.lifecycle on Android', () => {
    beforeEach(() => {
      (Platform as { OS: string }).OS = 'android';
    });

    it('emits android.app.state for created, foreground and background', () => {
      const { transport } = setup();

      ['created', 'foreground', 'background', 'foreground'].forEach((state) => emitNative(state));

      expect(lifecycleEvents(transport).map((event) => event.attributes)).toEqual(
        ['created', 'foreground', 'background', 'foreground'].map((state) => ({ [ANDROID_APP_STATE_ATTRIBUTE]: state }))
      );
    });

    it('ignores iOS-only values', () => {
      const { transport } = setup();

      ['active', 'inactive', 'terminate'].forEach((state) => emitNative(state));

      expect(transport.items).toHaveLength(0);
    });

    it('keeps a starting foreground out of session activity without sending the mark', () => {
      const { transport } = setup();

      emitNative('foreground', Date.now(), true);
      emitNative('background', Date.now(), false);
      emitNative('foreground', Date.now(), false);

      const items = transport.items.filter((item) => item.type === 'event');
      expect(items.map((item) => classifySessionActivity(item))).toEqual([
        SessionActivityKind.Passive,
        SessionActivityKind.Passive,
        SessionActivityKind.Meaningful,
      ]);
      expect(isStartingStateLifecycleEvent(items[0]?.payload)).toBe(true);
      expect((items[0]?.payload as EventEvent).attributes).toEqual({ [ANDROID_APP_STATE_ATTRIBUTE]: 'foreground' });
      expect(JSON.stringify(items[0])).not.toMatch(/starting/i);
    });

    it('keeps a starting foreground out of session activity during an open user action', () => {
      const { api, transport } = setup();
      api.startUserAction('tap');

      emitNative('foreground', Date.now(), true);

      const items = transport.items.filter((item) => item.type === 'event');
      expect(items.map((item) => classifySessionActivity(item))).toEqual([SessionActivityKind.Passive]);
      expect(isStartingStateLifecycleEvent(items[0]?.payload)).toBe(true);
    });

    it('reports the last value sent', () => {
      const { instrumentation } = setup();

      emitNative('created');
      emitNative('foreground');

      expect(instrumentation.getLifecycleState()).toBe('foreground');
    });
  });

  describe('React Native AppState queries', () => {
    it('should initialize with current app state', () => {
      const { instrumentation } = setup();

      expect(AppState.addEventListener).toHaveBeenCalledWith('change', expect.any(Function));
      expect(instrumentation.getCurrentState()).toBe('active');
      expect(instrumentation.isActive()).toBe(true);
      expect(instrumentation.isBackground()).toBe(false);
    });

    it('should follow app state changes', () => {
      const { instrumentation } = setup();

      appStateListeners.forEach((listener) => listener('background'));
      expect(instrumentation.getCurrentState()).toBe('background');
      expect(instrumentation.isBackground()).toBe(true);
      expect(instrumentation.isActive()).toBe(false);

      appStateListeners.forEach((listener) => listener('active'));
      expect(instrumentation.getCurrentState()).toBe('active');
      expect(instrumentation.isActive()).toBe(true);
      expect(instrumentation.isBackground()).toBe(false);
    });

    it('should return current state duration', () => {
      jest.useFakeTimers();
      const { instrumentation } = setup();

      jest.advanceTimersByTime(3000);
      expect(instrumentation.getCurrentStateDuration()).toBeGreaterThanOrEqual(3000);

      jest.useRealTimers();
    });
  });

  describe('unpatch', () => {
    it('releases the previous Faro instance when the same instrumentation is initialized again', () => {
      const { instrumentation } = setup();
      const transport = new MockTransport();

      initializeFaro(mockConfig({ transports: [transport], instrumentations: [instrumentation], isolate: true }));

      expect(appStateListeners).toHaveLength(1);
      expect(mockNativeListeners).toHaveLength(1);
      emitNative('background');
      expect(lifecycleEvents(transport)).toHaveLength(1);

      instrumentation.unpatch();
      expect(appStateListeners).toHaveLength(0);
      expect(mockNativeListeners).toHaveLength(0);
      expect(isNativeLifecycleRunning()).toBe(false);
    });

    it('removes the listeners and stops native delivery', () => {
      const { instrumentation, transport } = setup();

      expect(appStateListeners).toHaveLength(1);
      instrumentation.unpatch();

      expect(appStateListeners).toHaveLength(0);
      expect(mockNativeListeners).toHaveLength(0);
      expect(nativeModule().stopAppLifecycle).toHaveBeenCalledTimes(1);
      emitNative('background');
      expect(transport.items).toHaveLength(0);
    });

    it('is idempotent and forwarded from destroy', () => {
      const { instrumentation } = setup();

      instrumentation.destroy();
      instrumentation.unpatch();

      expect(nativeModule().stopAppLifecycle).toHaveBeenCalledTimes(1);
    });

    it('keeps native delivery running until the last instance is unpatched', () => {
      const first = setup();
      const second = setup();

      first.instrumentation.unpatch();

      expect(nativeModule().stopAppLifecycle).not.toHaveBeenCalled();
      expect(isNativeLifecycleRunning()).toBe(true);
      emitNative('background');
      expect(lifecycleEvents(first.transport)).toHaveLength(0);
      expect(lifecycleEvents(second.transport).map((event) => event.attributes?.[IOS_APP_STATE_ATTRIBUTE])).toEqual([
        'background',
      ]);

      second.instrumentation.unpatch();

      expect(nativeModule().stopAppLifecycle).toHaveBeenCalledTimes(1);
      expect(isNativeLifecycleRunning()).toBe(false);
    });

    it('should handle unpatch when no listener is registered', () => {
      const instrumentation = new AppStateInstrumentation();
      expect(() => instrumentation.unpatch()).not.toThrow();
    });
  });
});
