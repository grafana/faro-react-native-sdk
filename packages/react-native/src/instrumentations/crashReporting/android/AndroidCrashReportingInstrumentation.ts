import { VERSION } from '@grafana/faro-core';

import { ANR_EXCEPTION_VALUE, ANR_KILL_TYPE, ANR_TYPE, ErrorMechanism, ExceptionCategory } from '../../errors/const';
import type { CrashReportDetails } from '../BaseCrashReportingInstrumentation';
import { RecoveredCrashReportingInstrumentation } from '../RecoveredCrashReportingInstrumentation';
import type { CrashReport } from '../types';

import {
  isAnrKill,
  isSavedWatchdogAnr,
  osKillType,
  resolveCrashErrorMessage,
  resolveCrashType,
  shouldSkipCrashReport,
} from './crashErrorMessage';
import {
  normalizeJavaStackTraceForRetrace,
  parseAndroidCrashTrace,
  type ParsedAndroidCrashTrace,
} from './parseAndroidCrashTrace';

/**
 * Android Crash Reporting Instrumentation.
 *
 * Uses ApplicationExitInfo API (Android 11+ / API 30+) to retrieve crash reports
 * from previous sessions. Captures:
 * - CRASH: Java/Kotlin exception crashes
 * - CRASH_NATIVE: Native (NDK) crashes
 * - ANR: App killed after an ANR, sent as `type=ANRKill` with `category=hang`
 * - Watchdog ANRs that the process saved but did not deliver, sent as `type=ANR` with `category=hang`
 * - LOW_MEMORY: App killed due to low memory, sent as an OS kill
 * - EXCESSIVE_RESOURCE_USAGE: App killed due to excessive resource usage, sent as an OS kill
 *
 * Native code sends an OS kill only when the app was in use (importance below
 * IMPORTANCE_SERVICE). ANRInstrumentation reports the watchdog `type=ANR` of a live process.
 */
export class AndroidCrashReportingInstrumentation extends RecoveredCrashReportingInstrumentation {
  readonly name = '@grafana/faro-react-native:instrumentation-crash-android';
  readonly version = VERSION;

  protected parseCrashTrace(trace: string): ParsedAndroidCrashTrace | null {
    return parseAndroidCrashTrace(trace, {
      releaseBundleFilename: this.options.releaseBundleFilename,
    });
  }

  protected resolveCrashErrorMessage(crash: CrashReport, parsedTrace: ParsedAndroidCrashTrace | null): string {
    return resolveCrashErrorMessage(crash, parsedTrace);
  }

  protected resolveCrashType(crash: CrashReport, parsedTrace: ParsedAndroidCrashTrace | null): string {
    return resolveCrashType(crash, parsedTrace);
  }

  protected override getOsKillType(crash: CrashReport): string | undefined {
    return osKillType(crash);
  }

  protected override buildCrashReportDetails(crash: CrashReport): CrashReportDetails {
    if (isSavedWatchdogAnr(crash)) {
      return this.buildAnrDetails(crash, ANR_TYPE, {
        ...(crash.duration ? { duration: String(crash.duration) } : {}),
        ...(crash.source ? { source: crash.source } : {}),
      });
    }
    if (isAnrKill(crash)) {
      return this.buildAnrDetails(crash, ANR_KILL_TYPE, {});
    }
    return super.buildCrashReportDetails(crash);
  }

  private buildAnrDetails(
    crash: CrashReport,
    type: typeof ANR_TYPE | typeof ANR_KILL_TYPE,
    anrContext: Record<string, string>
  ): CrashReportDetails {
    const stack = crash.trace?.trim();
    const rawStacktrace = stack ? normalizeJavaStackTraceForRetrace(stack) : undefined;
    const stackFrames = rawStacktrace ? (this.parseCrashTrace(rawStacktrace)?.frames ?? []) : [];

    return {
      category: ExceptionCategory.HANG,
      context: { ...this.buildCrashContext(crash), ...anrContext, mechanism: ErrorMechanism.ANR },
      errorMessage: ANR_EXCEPTION_VALUE,
      rawStacktrace,
      stackFrames,
      type,
    };
  }

  protected shouldSkipCrashReport(crash: CrashReport): boolean {
    return shouldSkipCrashReport(crash);
  }

  protected getStackFrames(parsedTrace: ParsedAndroidCrashTrace | null): any[] {
    if (!parsedTrace) {
      return [];
    }
    // Android has JS frames, Java/Kotlin frames (R8 retrace), and NDK tombstone rows (.so retrace).
    return [...(parsedTrace.jsFrames ?? []), ...(parsedTrace.frames ?? []), ...(parsedTrace.nativeFrames ?? [])];
  }

  protected buildPlatformContext(parsedTrace: ParsedAndroidCrashTrace | null, context: Record<string, string>): void {
    // The exception class is also the exception `type`. Kept for consumers that read this key.
    if (parsedTrace?.exceptionType) {
      context['nativeExceptionType'] = parsedTrace.exceptionType;
    }
  }

  protected getParseFailureWarning(): string {
    return 'Native crash trace present but no frames parsed; check Android trace format or UncaughtExceptionHandler cache';
  }

  protected getTraceUnavailableWarning(): string {
    return 'Native crash trace unavailable (ApplicationExitInfo traceInputStream was null at crash time)';
  }
}
