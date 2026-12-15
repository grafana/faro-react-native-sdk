import type { TransportItem, Transports } from '@grafana/faro-core';

// Session bookkeeping runs when an item is captured, before faro-core queues it
// for batching, because beforeSend hooks only run when the queue is sent. Each
// transports object is wrapped once; the wrapper routes items to the handler of
// the instrumentation that currently owns it, so a superseded instance yields.
export type SessionCaptureHandler = (item: TransportItem) => TransportItem | null;
export type SessionEligibility = (sessionId: string) => boolean;

const activeSessionCaptures = new WeakMap<
  Transports,
  { handler: SessionCaptureHandler; eligible: SessionEligibility }
>();
const sessionBoundItems = new WeakMap<TransportItem, SessionEligibility>();
const sessionCaptureWrappers = new WeakMap<
  Transports,
  { wrapped: Transports['execute']; original: Transports['execute'] }
>();

/**
 * Applies session attribution and sampling to an item, as if it was captured
 * now. Code that sends without `transports.execute`, such as recovered crash
 * replay, must call this before the beforeSend hooks. Returns `null` when the
 * item belongs to an unsampled session.
 */
export function captureSessionItem(transports: Transports, item: TransportItem): TransportItem | null {
  const active = activeSessionCaptures.get(transports);
  const expected = sessionBoundItems.get(item);
  if (expected) {
    const id = item.meta.session?.id;
    return active?.eligible === expected && id && expected(id) ? item : null;
  }
  return active == null ? item : active.handler(item);
}

/** A queued frame report must never create, extend, or migrate to another session. */
export function getSessionEligibility(transports: Transports): SessionEligibility | undefined {
  return activeSessionCaptures.get(transports)?.eligible;
}

export function executeForCapturedSession(
  transports: Transports,
  item: TransportItem,
  eligible: SessionEligibility
): void {
  if (getSessionEligibility(transports) !== eligible || transports.isPaused()) {
    return;
  }
  // The marker stays with this item if another extension defers or retries execute().
  sessionBoundItems.set(item, eligible);
  transports.execute(item);
}

export function isActiveSessionCaptureHandler(transports: Transports, handler: SessionCaptureHandler): boolean {
  return activeSessionCaptures.get(transports)?.handler === handler;
}

export function installSessionCaptureHandler(
  transports: Transports,
  handler: SessionCaptureHandler,
  eligible: SessionEligibility
): void {
  if (!sessionCaptureWrappers.has(transports)) {
    const original = transports.execute;
    const wrapped: Transports['execute'] = (item) => {
      // Paused transports drop items, so they do not count as session activity.
      const capturedItem = transports.isPaused() ? item : captureSessionItem(transports, item);
      if (capturedItem != null) {
        original(capturedItem);
      }
    };
    transports.execute = wrapped;
    sessionCaptureWrappers.set(transports, { wrapped, original });
  }

  activeSessionCaptures.set(transports, { handler, eligible });
}

export function uninstallSessionCaptureHandler(transports: Transports, handler: SessionCaptureHandler): void {
  if (!isActiveSessionCaptureHandler(transports, handler)) {
    return;
  }

  activeSessionCaptures.delete(transports);
  const wrapper = sessionCaptureWrappers.get(transports);
  // If something else wrapped `execute` since, keep ours as a pass-through.
  if (wrapper != null && transports.execute === wrapper.wrapped) {
    transports.execute = wrapper.original;
    sessionCaptureWrappers.delete(transports);
  }
}
