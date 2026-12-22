import { AppState, type AppStateStatus, NativeEventEmitter, NativeModules, Platform } from 'react-native';

import {
  BaseInstrumentation,
  dateNow,
  getCurrentTimestamp,
  stringifyObjectValues,
  TransportItemType,
  VERSION,
} from '@grafana/faro-core';
import type { EventEvent, TransportItem } from '@grafana/faro-core';

import { pushWithoutBatching } from '../../transports/pushWithoutBatching';

import { isNativeLifecycleRunning, setNativeLifecycleRunning } from './nativeLifecycle';

/** The OpenTelemetry app lifecycle event. */
export const EVENT_APP_LIFECYCLE = 'device.app.lifecycle';

/** The attribute that carries the state on iOS and iPadOS. */
export const IOS_APP_STATE_ATTRIBUTE = 'ios.app.state';

/** The attribute that carries the state on Android. */
export const ANDROID_APP_STATE_ATTRIBUTE = 'android.app.state';

/** The lifecycle value that marks a return to the foreground on both platforms. */
export const APP_LIFECYCLE_FOREGROUND = 'foreground';

/** The native module event that carries each lifecycle change. */
export const NATIVE_APP_LIFECYCLE_EVENT = 'onAppLifecycleChanged';

const IOS_APP_STATES = ['active', 'inactive', 'foreground', 'background', 'terminate'] as const;
const ANDROID_APP_STATES = ['created', 'foreground', 'background'] as const;

/** The states sent at once, skipping the batch queue when batching is on. */
const SENT_AT_ONCE_STATES: readonly string[] = ['background', 'terminate'];

const APP_STATE_STATUSES = ['inactive', 'background', 'active', 'extension', 'unknown'] as const;

type NativeLifecycleChange = {
  state?: unknown;
  timestamp?: unknown;
  isStartingState?: unknown;
};

// Payloads of starting-state events. Native code marks the process's first state, which is never a
// return to the foreground. The mark stays here, so it isn't sent.
const startingStatePayloads = new WeakSet<object>();

/** Whether `payload` is the event for the process's starting state. */
export function isStartingStateLifecycleEvent(payload: unknown): boolean {
  return typeof payload === 'object' && payload !== null && startingStatePayloads.has(payload);
}

type LifecycleNativeModule = {
  startAppLifecycle?: () => void;
  stopAppLifecycle?: () => void;
  addListener?: (eventName: string) => void;
  removeListeners?: (count: number) => void;
};

// RN types AppState.currentState as `null | undefined | string`: it stays null
// until the initial value is set, so narrow it instead of trusting the shape.
function isAppStateStatus(value: unknown): value is AppStateStatus {
  return typeof value === 'string' && (APP_STATE_STATUSES as readonly string[]).includes(value);
}

/** The lifecycle attribute and its allowed values on this platform, or undefined where there is none. */
function lifecyclePlatform(): { attribute: string; states: readonly string[] } | undefined {
  if (Platform.OS === 'ios') {
    return { attribute: IOS_APP_STATE_ATTRIBUTE, states: IOS_APP_STATES };
  }
  if (Platform.OS === 'android') {
    return { attribute: ANDROID_APP_STATE_ATTRIBUTE, states: ANDROID_APP_STATES };
  }
  return undefined;
}

/**
 * App lifecycle instrumentation for React Native.
 *
 * Emits the OpenTelemetry `device.app.lifecycle` event with one attribute, `ios.app.state` on iOS or
 * `android.app.state` on Android. The states come from the native module, not from React Native's
 * `AppState`: the five `UIApplication` notifications on iOS, and process visibility (a count of
 * started activities) on Android. Each event carries the time the native code observed the change.
 * The first event is the starting state, when there is one: the state the app was in when native
 * observation started. Then one event per change; a value that repeats the last one sends nothing. Other platforms send nothing.
 *
 * The events describe the app, not a user action: an open user action doesn't hold them or link them
 * to itself. `background` and `terminate` also skip the batching queue.
 *
 * `getCurrentState()`, `isActive()`, `isBackground()` and `getCurrentStateDuration()` still report
 * React Native's `AppState`.
 */
export class AppStateInstrumentation extends BaseInstrumentation {
  readonly name = '@grafana/faro-react-native:instrumentation-appstate';
  readonly version = VERSION;

  private currentState: AppStateStatus | undefined;
  private stateStartTime: number | undefined;
  private appStateSubscription: ReturnType<typeof AppState.addEventListener> | undefined;
  private lifecycleSubscription: ReturnType<NativeEventEmitter['addListener']> | undefined;
  private lifecycleModule: LifecycleNativeModule | undefined;
  private lastLifecycleState: string | undefined;
  private nativeLifecycleRunning = false;

  initialize(): void {
    // The same instance can be added to another Faro instance: release the previous one first.
    this.unpatch();

    const initialState = AppState.currentState;
    this.currentState = isAppStateStatus(initialState) ? initialState : undefined;
    this.stateStartTime = dateNow();

    this.logInfo('AppState instrumentation initialized', {
      initialState: this.currentState,
    });

    this.appStateSubscription = AppState.addEventListener('change', this.handleAppStateChange);

    this.startNativeLifecycle();
  }

  private startNativeLifecycle(): void {
    const platform = lifecyclePlatform();
    if (!platform) {
      return;
    }

    const nativeModule = NativeModules['FaroReactNativeModule'] as LifecycleNativeModule | undefined;
    if (!nativeModule || typeof nativeModule.startAppLifecycle !== 'function') {
      this.logWarn('Native module not available for app lifecycle events');
      return;
    }

    try {
      const emitter = new NativeEventEmitter(nativeModule as ConstructorParameters<typeof NativeEventEmitter>[0]);
      // Subscribe first: the native side delivers the changes it kept as soon as it is started.
      this.lifecycleSubscription = emitter.addListener(NATIVE_APP_LIFECYCLE_EVENT, (...args: readonly Object[]) => {
        // Unlike `pushEvent`, the direct send doesn't catch errors, such as from a `beforeSend` hook.
        try {
          this.handleNativeLifecycleChange(args[0] as NativeLifecycleChange | undefined);
        } catch (error) {
          this.logError('Failed to send app lifecycle event', error);
        }
      });
      this.lifecycleModule = nativeModule;
      nativeModule.startAppLifecycle();
      this.nativeLifecycleRunning = true;
      setNativeLifecycleRunning(true);
    } catch (error) {
      this.logError('Failed to start app lifecycle events', error);
    }
  }

  private handleNativeLifecycleChange(change: NativeLifecycleChange | undefined): void {
    const platform = lifecyclePlatform();
    const state = change?.state;
    if (!platform || typeof state !== 'string' || !platform.states.includes(state)) {
      this.logDebug('Ignoring unknown app lifecycle state', { state });
      return;
    }

    if (state === this.lastLifecycleState) {
      return;
    }
    this.lastLifecycleState = state;

    const timestamp = typeof change?.timestamp === 'number' && change.timestamp > 0 ? change.timestamp : undefined;

    const isStartingState = change?.isStartingState === true;

    // Not through `pushEvent`: faro-core holds an event pushed during an open user action until the
    // action ends, then sends a copy linked to it. A suspended app doesn't end the action, and the copy
    // loses the starting-state mark.
    const pushLifecycleEvent = () => {
      const payload: EventEvent = {
        name: EVENT_APP_LIFECYCLE,
        domain: this.config.eventDomain,
        attributes: stringifyObjectValues({ [platform.attribute]: state }),
        timestamp: timestamp !== undefined ? new Date(timestamp).toISOString() : getCurrentTimestamp(),
        trace: this.api.getTraceContext(),
      };
      if (isStartingState) {
        startingStatePayloads.add(payload);
      }
      const item: TransportItem<EventEvent> = {
        type: TransportItemType.EVENT,
        payload,
        // faro-core before 2.12.0 has no `capture`.
        meta: this.metas.capture?.() ?? { ...this.metas.value },
      };
      this.transports.execute(item);
    };

    if (SENT_AT_ONCE_STATES.includes(state)) {
      // The app can be suspended or killed before the next batch flush, and faro-core only
      // flushes early when the `document` visibility changes, which React Native doesn't have.
      pushWithoutBatching(this.transports, this.config, pushLifecycleEvent);
    } else {
      pushLifecycleEvent();
    }
  }

  /** Tracks React Native's `AppState` for the state queries. It emits no event. */
  private handleAppStateChange = (nextAppState: AppStateStatus): void => {
    const previousState = this.currentState;
    const now = dateNow();
    const duration = this.stateStartTime ? now - this.stateStartTime : 0;

    this.currentState = nextAppState;
    this.stateStartTime = now;

    this.logDebug('App state changed', {
      from: previousState,
      to: nextAppState,
      duration,
    });
  };

  /**
   * Get the last `device.app.lifecycle` value sent (`ios.app.state` or `android.app.state`)
   */
  getLifecycleState(): string | undefined {
    return this.lastLifecycleState;
  }

  /**
   * Get the current React Native app state
   */
  getCurrentState(): AppStateStatus | undefined {
    return this.currentState;
  }

  /**
   * Get the duration the app has been in the current React Native app state (in milliseconds)
   */
  getCurrentStateDuration(): number {
    if (!this.stateStartTime) {
      return 0;
    }
    return dateNow() - this.stateStartTime;
  }

  /**
   * Check if app is currently in the foreground (React Native `active` state)
   */
  isActive(): boolean {
    return this.currentState === 'active';
  }

  /**
   * Check if app is currently in the background (React Native `background` state)
   */
  isBackground(): boolean {
    return this.currentState === 'background';
  }

  /**
   * Cleanup: remove the listeners and stop native delivery
   */
  unpatch(): void {
    if (this.appStateSubscription) {
      this.appStateSubscription.remove();
      this.appStateSubscription = undefined;
      this.logInfo('AppState instrumentation unpatched');
    }

    if (this.lifecycleSubscription) {
      this.lifecycleSubscription.remove();
      this.lifecycleSubscription = undefined;
    }

    if (this.nativeLifecycleRunning) {
      this.nativeLifecycleRunning = false;
      setNativeLifecycleRunning(false);
    }

    if (this.lifecycleModule) {
      // Every instance in this JavaScript runtime shares the native delivery, so the last one stops it.
      if (!isNativeLifecycleRunning()) {
        try {
          this.lifecycleModule.stopAppLifecycle?.();
        } catch (error) {
          this.logDebug('Failed to stop app lifecycle events', { error });
        }
      }
      this.lifecycleModule = undefined;
    }
  }

  destroy(): void {
    this.unpatch();
  }
}
