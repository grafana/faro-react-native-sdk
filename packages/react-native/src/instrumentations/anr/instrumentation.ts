import { NativeEventEmitter, NativeModules, Platform } from 'react-native';

import { BaseInstrumentation, VERSION } from '@grafana/faro-core';

import { normalizeJavaStackTraceForRetrace, parseAndroidCrashTrace } from '../crashReporting/android';
import { ANR_EXCEPTION_VALUE, ANR_TYPE, ErrorMechanism, ExceptionCategory } from '../errors/const';
import { pushException } from '../errors/exceptionPayload';

import { isInvalidAnrCaptureStack } from './anrStack';
import type { ANREvent, ANRInstrumentationOptions } from './types';

/**
 * Default timeout for ANR detection (5 seconds, matching Android's threshold)
 */
const DEFAULT_TIMEOUT = 5000;

/**
 * Default polling interval for ANR status. Kept short so debug ANRs surface without
 * waiting a full minute; native also emits onANRDetected for immediate delivery.
 */
const DEFAULT_POLLING_INTERVAL = 10000;

/**
 * ANR (Application Not Responding) Detection Instrumentation.
 *
 * The ANRTracker watchdog reports a blocked main thread as `type=ANR` with `category=hang`.
 * This instrumentation sends the ANRs of the current process. Crash reporting sends, on the next
 * launch and with the session of the process that hung, an ANR that the process saved but did not
 * deliver, and the ApplicationExitInfo record of an ANR kill as `type=ANRKill`. One stall can
 * produce both an `ANR` and an `ANRKill`; the receiver removes the duplicate.
 */
export class ANRInstrumentation extends BaseInstrumentation {
  readonly name = '@grafana/faro-react-native:instrumentation-anr';
  readonly version = VERSION;

  private readonly options: Required<ANRInstrumentationOptions>;
  private pollingIntervalId: ReturnType<typeof setInterval> | null = null;
  private anrEventSubscription: ReturnType<NativeEventEmitter['addListener']> | null = null;
  // The live event and the pending-cache poll can deliver the same tracker record.
  private readonly reportedTrackerAnrTimestamps = new Set<number>();

  constructor(options: ANRInstrumentationOptions = {}) {
    super();
    this.options = {
      timeout: options.timeout ?? DEFAULT_TIMEOUT,
      pollingInterval: options.pollingInterval ?? DEFAULT_POLLING_INTERVAL,
    };
  }

  initialize(): void {
    if (Platform.OS !== 'android') {
      this.logDebug('ANR detection is only available on Android');
      return;
    }

    const nativeModule = this.getNativeModule();
    if (!nativeModule) {
      this.logWarn('Native module not available for ANR detection');
      return;
    }

    this.logDebug('Initializing ANR detection instrumentation');

    void this.drainPendingANRs(nativeModule);

    this.startNativeTracking(nativeModule);

    const emitter = new NativeEventEmitter(nativeModule);
    this.anrEventSubscription = emitter.addListener('onANRDetected', (...args: readonly Object[]) => {
      const [anrJson] = args;

      if (typeof anrJson !== 'string') {
        this.logWarn('Ignoring onANRDetected event without a string payload');
        return;
      }

      void this.handleLiveAnrEvent(nativeModule, anrJson);
    });

    void this.checkANRStatus(nativeModule);
    this.pollingIntervalId = setInterval(() => {
      void this.checkANRStatus(nativeModule);
    }, this.options.pollingInterval);
  }

  private getNativeModule(): typeof NativeModules.FaroReactNativeModule | null {
    const { FaroReactNativeModule } = NativeModules;

    if (!FaroReactNativeModule) {
      return null;
    }

    return FaroReactNativeModule;
  }

  private startNativeTracking(nativeModule: typeof NativeModules.FaroReactNativeModule): void {
    try {
      if (typeof nativeModule.startANRTracking === 'function') {
        nativeModule.startANRTracking({
          timeout: this.options.timeout,
        });
        this.logDebug('Started native ANR tracking');
      }
    } catch (error) {
      this.logError('Failed to start native ANR tracking', error);
    }
  }

  private async drainPendingANRs(nativeModule: typeof NativeModules.FaroReactNativeModule): Promise<void> {
    const anrList = await this.fetchPendingANRs(nativeModule);
    if (!anrList?.length) {
      return;
    }

    await this.reportAndAcknowledgePendingANRs(nativeModule, anrList);
    this.logDebug(`Processed ${anrList.length} persisted ANR event(s) from tracker cache`);
  }

  private async handleLiveAnrEvent(
    nativeModule: typeof NativeModules.FaroReactNativeModule,
    anrJson: string
  ): Promise<void> {
    try {
      const anr = JSON.parse(anrJson) as ANREvent;
      this.reportTrackerAnr(anr);
      await this.acknowledgeANRs(nativeModule, [anr.timestamp]);
    } catch (error) {
      this.logError('Failed to parse native ANR event', error);
    }
  }

  private async fetchPendingANRs(nativeModule: typeof NativeModules.FaroReactNativeModule): Promise<string[] | null> {
    try {
      if (typeof nativeModule.getPendingANRs === 'function') {
        return (await nativeModule.getPendingANRs()) as string[] | null;
      }

      if (typeof nativeModule.getANRStatus === 'function') {
        return (await nativeModule.getANRStatus()) as string[] | null;
      }
    } catch (error) {
      this.logError('Failed to fetch pending ANRs', error);
    }

    return null;
  }

  private async acknowledgeANRs(
    nativeModule: typeof NativeModules.FaroReactNativeModule,
    timestamps: number[]
  ): Promise<void> {
    if (!timestamps.length || typeof nativeModule.acknowledgeANRs !== 'function') {
      return;
    }

    try {
      await nativeModule.acknowledgeANRs(timestamps);
    } catch (error) {
      this.logError('Failed to acknowledge ANRs', error);
    }
  }

  private async reportAndAcknowledgePendingANRs(
    nativeModule: typeof NativeModules.FaroReactNativeModule,
    anrList: string[]
  ): Promise<void> {
    const ackTimestamps: number[] = [];

    for (const anrJson of anrList) {
      try {
        const anr = JSON.parse(anrJson) as ANREvent;
        this.reportTrackerAnr(anr);
        ackTimestamps.push(anr.timestamp);
      } catch {
        const error = new Error(ANR_EXCEPTION_VALUE);
        error.stack = undefined;
        pushException(this.api, this.transports, error, {
          category: ExceptionCategory.HANG,
          context: {
            mechanism: ErrorMechanism.ANR,
            raw: anrJson,
          },
          type: ANR_TYPE,
        });
      }
    }

    if (ackTimestamps.length > 0) {
      await this.acknowledgeANRs(nativeModule, ackTimestamps);
    }
  }

  private reportTrackerAnr(anr: ANREvent): void {
    if (this.reportedTrackerAnrTimestamps.has(anr.timestamp)) {
      return;
    }

    this.reportedTrackerAnrTimestamps.add(anr.timestamp);

    // A watchdog ANR needs the blocked main-thread stack.
    const stack = anr.stacktrace?.trim();
    if (!stack || isInvalidAnrCaptureStack(stack)) {
      return;
    }

    const traceForRetrace = normalizeJavaStackTraceForRetrace(stack);
    const parsed = parseAndroidCrashTrace(traceForRetrace);

    const error = new Error(ANR_EXCEPTION_VALUE);
    error.stack = undefined;

    const context: Record<string, string> = {
      duration: String(anr.duration),
      mechanism: ErrorMechanism.ANR,
      timestamp: String(anr.timestamp),
    };
    const description = anr.description?.trim();
    if (description) {
      context['description'] = description;
    }
    if (anr.source) {
      context['source'] = anr.source;
    }

    const stackFrames = parsed?.frames ?? [];
    if (!stackFrames.length) {
      this.logWarn('ANR main-thread stack present but no Java/Kotlin frames parsed');
    }

    pushException(this.api, this.transports, error, {
      category: ExceptionCategory.HANG,
      type: ANR_TYPE,
      context,
      rawStacktrace: traceForRetrace,
      ...(stackFrames.length ? { stackFrames } : {}),
    });
  }

  private async checkANRStatus(nativeModule: typeof NativeModules.FaroReactNativeModule): Promise<void> {
    try {
      const anrList = await this.fetchPendingANRs(nativeModule);

      if (anrList && anrList.length > 0) {
        await this.reportAndAcknowledgePendingANRs(nativeModule, anrList);
        this.logDebug(`Polled ${anrList.length} ANR event(s) from pending cache`);
      }
    } catch (error) {
      this.logError('Failed to check ANR status', error);
    }
  }

  unpatch(): void {
    if (this.pollingIntervalId !== null) {
      clearInterval(this.pollingIntervalId);
      this.pollingIntervalId = null;
    }

    this.anrEventSubscription?.remove();
    this.anrEventSubscription = null;
    this.reportedTrackerAnrTimestamps.clear();

    if (Platform.OS === 'android') {
      const nativeModule = this.getNativeModule();
      if (nativeModule && typeof nativeModule.stopANRTracking === 'function') {
        try {
          nativeModule.stopANRTracking();
        } catch (error) {
          this.logError('Failed to stop native ANR tracking', error);
        }
      }
    }

    this.logDebug('ANR instrumentation stopped');
  }
}
