import { AppState, NativeModules } from 'react-native';

import { BaseInstrumentation, VERSION } from '@grafana/faro-core';
import type { API } from '@grafana/faro-core';

import type { StartupInstrumentationOptions } from './types';

const { FaroReactNativeModule } = NativeModules;
const MAX_STARTUP_DURATION_MS = 60_000;

function isValidDuration(duration: unknown): duration is number {
  return (
    typeof duration === 'number' && Number.isFinite(duration) && duration > 0 && duration <= MAX_STARTUP_DURATION_MS
  );
}

function getMonotonicTime(): number | undefined {
  try {
    const timestamp = global.performance?.now?.();
    return Number.isFinite(timestamp) && timestamp >= 0 ? timestamp : undefined;
  } catch {
    return undefined;
  }
}

/**
 * Measures React Native app startup time for both cold and warm starts.
 *
 * Uses native OS APIs for cold start and AppState for warm start:
 * - iOS: sysctl() to query kernel for process start time
 * - Android: Process.getStartElapsedRealtime() from Android OS (API 24+)
 *
 * **Key Features**:
 * - ✅ NO AppDelegate/MainActivity setup required - OS tracks process start automatically!
 * - ✅ Cold start: appStartDuration from native, coldStart: 1
 * - ✅ Warm start: appStartDuration (time to the next JS animation callback after resume), coldStart: 0
 *
 * **Metrics Captured**:
 * - Cold start: `appStartDuration`, `coldStart: 1`
 * - Warm start: `appStartDuration`, `coldStart: 0`
 *
 * **Requirements**:
 * - iOS 13.4+ (any iOS that supports React Native)
 * - Android API 24+ (Android 7.0 Nougat, ~99% of devices as of 2025)
 *
 * @example
 * ```tsx
 * import { initializeFaro } from '@grafana/faro-react-native';
 *
 * initializeFaro({
 *   app: { name: 'my-app', version: '1.0.0' },
 *   url: 'https://your-collector.com',
 * });
 * ```
 * StartupInstrumentation is included by default via makeRNConfig.
 */
export class StartupInstrumentation extends BaseInstrumentation {
  readonly name = '@grafana/faro-react-native:instrumentation-startup';
  readonly version = VERSION;

  private warmStartEligible = false;
  private warmStartFrame: ReturnType<typeof requestAnimationFrame> | undefined;
  private warmStartTimer: ReturnType<typeof setTimeout> | undefined;
  private warmStartGeneration = 0;
  private coldStartTimer: ReturnType<typeof setTimeout> | undefined;
  private initializedApi: API | undefined;
  private lifecycleGeneration = 0;
  private appStateSubscription: ReturnType<typeof AppState.addEventListener> | undefined;

  constructor(private options: StartupInstrumentationOptions = {}) {
    super();
  }

  initialize(): void {
    if (this.options.enabled === false || this.initializedApi === this.api) {
      return;
    }

    this.unpatch();
    this.initializedApi = this.api;
    this.captureColdStartMetrics();
    this.setupWarmStartTracking();
  }

  /**
   * Captures cold start duration from native (process start to Faro init).
   * Sends appStartDuration with coldStart: 1.
   */
  private captureColdStartMetrics(): void {
    try {
      if (!FaroReactNativeModule?.getAppStartDuration) {
        this.logWarn(
          'Native module not available. Startup instrumentation requires native module. ' +
            'Run `cd ios && pod install` and rebuild the app.'
        );
        return;
      }

      const appStartDuration = FaroReactNativeModule.getAppStartDuration();

      if (!isValidDuration(appStartDuration)) {
        this.logWarn('Native startup duration is invalid or unavailable; skipping the measurement.');
        return;
      }

      const values: Record<string, number> = {
        appStartDuration,
        coldStart: 1,
      };

      const generation = this.lifecycleGeneration;
      this.coldStartTimer = setTimeout(() => {
        if (generation !== this.lifecycleGeneration) {
          return;
        }
        this.coldStartTimer = undefined;
        this.api.pushMeasurement({ type: 'app_startup', values }, { skipDedupe: true });
      }, 100);

      this.logInfo(`Cold start metrics captured: ${appStartDuration}ms`);
    } catch (error) {
      this.logError('Failed to capture cold start metrics', error);
    }
  }

  /**
   * Tracks the legacy resume-to-JS-animation-callback interval after a background transition.
   */
  private setupWarmStartTracking(): void {
    const generation = this.lifecycleGeneration;
    this.appStateSubscription = AppState.addEventListener('change', (nextAppState) => {
      if (generation !== this.lifecycleGeneration) {
        return;
      }
      if (nextAppState !== 'active') {
        this.cancelWarmStart();
        if (nextAppState === 'background') {
          this.warmStartEligible = true;
        }
      } else if (this.warmStartEligible) {
        this.warmStartEligible = false;
        const resumeTimestamp = getMonotonicTime();
        if (resumeTimestamp === undefined) {
          return;
        }
        const generation = this.warmStartGeneration;

        // Native timers can fire early. Use the measurement clock and keep the deadline inclusive.
        let lastCheck = resumeTimestamp;
        const expire = () => {
          if (generation !== this.warmStartGeneration || this.warmStartFrame === undefined) {
            return;
          }
          const now = getMonotonicTime();
          if (now !== undefined && now > lastCheck && now - resumeTimestamp <= MAX_STARTUP_DURATION_MS) {
            lastCheck = now;
            const remaining = MAX_STARTUP_DURATION_MS - (now - resumeTimestamp);
            this.warmStartTimer = setTimeout(expire, Math.floor(remaining) + 1);
            return;
          }
          this.cancelWarmStart();
        };
        this.warmStartTimer = setTimeout(expire, MAX_STARTUP_DURATION_MS);
        this.warmStartFrame = requestAnimationFrame(() => {
          if (generation !== this.warmStartGeneration) {
            return;
          }
          this.warmStartFrame = undefined;
          const endTimestamp = getMonotonicTime();
          this.clearWarmStartTimer();
          if (endTimestamp === undefined) {
            return;
          }
          const appStartDuration = endTimestamp - resumeTimestamp;
          if (isValidDuration(appStartDuration)) {
            this.api.pushMeasurement(
              {
                type: 'app_startup',
                values: { appStartDuration, coldStart: 0 },
              },
              { skipDedupe: true }
            );
            this.logInfo(`Warm start metrics captured: ${appStartDuration}ms`);
          }
        });
      }
    });
  }

  private clearWarmStartTimer(): void {
    if (this.warmStartTimer !== undefined) {
      clearTimeout(this.warmStartTimer);
      this.warmStartTimer = undefined;
    }
  }

  private cancelWarmStart(): void {
    // Invalidate callbacks that may already have been queued for delivery.
    this.warmStartGeneration++;
    this.clearWarmStartTimer();
    if (this.warmStartFrame !== undefined) {
      global.cancelAnimationFrame(this.warmStartFrame);
      this.warmStartFrame = undefined;
    }
  }

  unpatch(): void {
    this.initializedApi = undefined;
    this.lifecycleGeneration++;
    this.warmStartEligible = false;
    this.cancelWarmStart();
    if (this.coldStartTimer !== undefined) {
      clearTimeout(this.coldStartTimer);
      this.coldStartTimer = undefined;
    }
    if (this.appStateSubscription) {
      this.appStateSubscription.remove();
      this.appStateSubscription = undefined;
    }
  }

  destroy(): void {
    this.unpatch();
  }
}
