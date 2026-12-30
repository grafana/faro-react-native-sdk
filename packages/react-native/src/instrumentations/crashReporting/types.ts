/**
 * Crash report data structure returned from native module.
 */
export interface CrashReport {
  reportId?: string;
  trace?: string;
  signal?: string;
  timestamp?: number;
  description?: string;
  processName?: string;
  pid?: number;
  importance?: number;
  // Android: `ANRTracker` for a watchdog ANR that an earlier process saved but did not deliver.
  source?: string;
  // Android watchdog ANR: the detection threshold in milliseconds.
  duration?: number;
  // iOS-specific fields
  reason?: string; // Signal name (e.g., 'SIGSEGV')
  status?: number; // Exit status code
  // Recovered-crash session context
  sessionId?: string;
  isSampled?: boolean;
  appVersion?: string;
  appRelease?: string;
  appBundleId?: string;
  // Metadata of the crashed process. Absent on a record saved by an older SDK.
  meta?: unknown;
  // Dynamic device and network values that native code captured at crash time.
  dynamicDeviceState?: unknown;
}

/**
 * Configuration options for crash reporting instrumentation.
 */
export interface CrashReportingOptions {
  /**
   * Enable or disable crash reporting. Defaults to true.
   */
  enabled?: boolean;

  /**
   * Optional release bundle filename hint for R8 retracing.
   * e.g., "index.android.bundle"
   */
  releaseBundleFilename?: string;
}
