import { EVENT_VIEW_CHANGED, TransportItemType } from '@grafana/faro-core';
import type { TransportItem } from '@grafana/faro-core';

import { EVENT_NAVIGATION } from '../../navigation/utils';
import { EVENT_APP_STATE_CHANGED } from '../appState';

import { classifySessionActivity, isRecoveredCrashItem, SessionActivityKind } from './sessionActivity';

function item(type: TransportItemType, payload: Record<string, unknown>, sessionId = 'current'): TransportItem {
  return {
    type,
    payload: payload as TransportItem['payload'],
    meta: { session: { id: sessionId } },
  };
}

describe('session activity classification', () => {
  it.each([
    ['view changes', item(TransportItemType.EVENT, { name: EVENT_VIEW_CHANGED })],
    ['navigation', item(TransportItemType.EVENT, { name: EVENT_NAVIGATION })],
    [
      'foreground returns',
      item(TransportItemType.EVENT, {
        name: EVENT_APP_STATE_CHANGED,
        attributes: { fromState: 'background', toState: 'active' },
      }),
    ],
    ['tracked actions', item(TransportItemType.EXCEPTION, { action: { name: 'checkout' } })],
  ])('treats %s as meaningful', (_name, transportItem) => {
    expect(classifySessionActivity(transportItem)).toBe(SessionActivityKind.Meaningful);
  });

  it.each([
    ['generic events', item(TransportItemType.EVENT, { name: 'poll_complete' })],
    ['unmarked HTTP events', item(TransportItemType.EVENT, { name: 'faro.tracing.fetch' })],
    [
      'background lifecycle events',
      item(TransportItemType.EVENT, {
        name: EVENT_APP_STATE_CHANGED,
        attributes: { toState: 'background' },
      }),
    ],
    [
      'returns from an inactive overlay',
      item(TransportItemType.EVENT, {
        name: EVENT_APP_STATE_CHANGED,
        attributes: { fromState: 'inactive', toState: 'active' },
      }),
    ],
    ['logs', item(TransportItemType.LOG, { message: 'heartbeat' })],
    ['errors', item(TransportItemType.EXCEPTION, { type: 'error', value: 'failure' })],
    ['measurements', item(TransportItemType.MEASUREMENT, { type: 'cpu', values: { usage: 1 } })],
    ['traces', item(TransportItemType.TRACE, { trace_id: 'trace-id' })],
  ])('treats %s as passive', (_name, transportItem) => {
    expect(classifySessionActivity(transportItem)).toBe(SessionActivityKind.Passive);
  });

  it.each([
    ['a crash', { category: 'crash', type: 'java.lang.IllegalStateException', value: 'native crash' }],
    ['an ANR kill', { category: 'hang', type: 'ANRKill', value: 'Application Not Responding' }],
    ['an OS kill', { category: 'os_kill', type: 'LowMemoryKill' }],
  ])('recognizes %s recovered from a previous session', (_name, payload) => {
    const recoveredCrash = item(TransportItemType.EXCEPTION, payload, 'previous');

    expect(isRecoveredCrashItem(recoveredCrash, 'current')).toBe(true);
    expect(isRecoveredCrashItem(recoveredCrash, 'previous')).toBe(false);
  });

  it('does not treat a handled error from another session as a recovered crash', () => {
    const handledError = item(TransportItemType.EXCEPTION, { category: 'handled_error', type: 'Error' }, 'previous');

    expect(isRecoveredCrashItem(handledError, 'current')).toBe(false);
  });
});
