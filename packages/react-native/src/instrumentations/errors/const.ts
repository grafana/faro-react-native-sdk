/**
 * Error mechanism values (source of the error).
 * Aligns with Web SDK and market conventions (Datadog error.source, Sentry mechanism.type).
 */
export const ErrorMechanism = {
  UNCAUGHT: 'uncaught',
  UNHANDLED_REJECTION: 'unhandledrejection',
  CONSOLE: 'console',
  /** Used by CrashReportingInstrumentation */
  CRASH: 'crash',
  /** Used by ANRInstrumentation */
  ANR: 'anr',
} as const;

export type ErrorMechanismType = (typeof ErrorMechanism)[keyof typeof ErrorMechanism];

/** Type for non-Error promise rejections (primitives, plain objects). Matches Web SDK. */
export const primitiveUnhandledType = 'UnhandledRejection';

/** Values of the exception `category` field in the Faro spec. It replaces `fatal`. */
export const ExceptionCategory = {
  /** The process ended. Reported on the next launch. */
  CRASH: 'crash',
  /** The main thread did not respond. */
  HANG: 'hang',
  /** The OS ended the app for a resource reason while the app was in use. */
  OS_KILL: 'os_kill',
  /** The app caught the error and reported it. */
  HANDLED_ERROR: 'handled_error',
  /** The error reached a global handler. */
  UNHANDLED_ERROR: 'unhandled_error',
} as const;

export type ExceptionCategoryType = (typeof ExceptionCategory)[keyof typeof ExceptionCategory];

/** Reserved exception `type` of a watchdog ANR: the main thread was blocked. The app can recover. */
export const ANR_TYPE = 'ANR';

/** Reserved exception `type` of an ApplicationExitInfo `REASON_ANR`: the OS ended the app after an ANR. */
export const ANR_KILL_TYPE = 'ANRKill';

/** Exception `value` of `type=ANR` and `type=ANRKill`. The Android description goes in `context`. */
export const ANR_EXCEPTION_VALUE = 'Application Not Responding';
