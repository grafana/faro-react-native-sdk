// How many app state instrumentations have native lifecycle delivery running. While one has, its
// `foreground` event is the session return, so the session managers don't treat `AppState` as one.
// They share the native delivery, so only the last one to stop calls `stopAppLifecycle()`.
let runningCount = 0;

/** Records that native lifecycle delivery started or stopped for one instrumentation. */
export function setNativeLifecycleRunning(running: boolean): void {
  runningCount = Math.max(0, runningCount + (running ? 1 : -1));
}

/** Whether native code is sending `device.app.lifecycle`, so its `foreground` event is the session return. */
export function isNativeLifecycleRunning(): boolean {
  return runningCount > 0;
}
