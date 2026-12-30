import { EVENT_VIEW_CHANGED, TransportItemType } from '@grafana/faro-core';
import type { TransportItem } from '@grafana/faro-core';

import { EVENT_NAVIGATION } from '../../navigation/utils';
import { ANDROID_APP_STATE_ATTRIBUTE, EVENT_APP_LIFECYCLE, IOS_APP_STATE_ATTRIBUTE } from '../appState';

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
      'iOS foreground returns',
      item(TransportItemType.EVENT, {
        name: EVENT_APP_LIFECYCLE,
        attributes: { [IOS_APP_STATE_ATTRIBUTE]: 'foreground' },
      }),
    ],
    [
      'Android foreground returns',
      item(TransportItemType.EVENT, {
        name: EVENT_APP_LIFECYCLE,
        attributes: { [ANDROID_APP_STATE_ATTRIBUTE]: 'foreground' },
      }),
    ],
    ['tracked actions', item(TransportItemType.EXCEPTION, { action: { name: 'checkout' } })],
  ])('treats %s as meaningful', (_name, transportItem) => {
    expect(classifySessionActivity(transportItem)).toBe(SessionActivityKind.Meaningful);
  });

  it.each<[string, TransportItem]>([
    ['generic events', item(TransportItemType.EVENT, { name: 'poll_complete' })],
    ['unmarked HTTP events', item(TransportItemType.EVENT, { name: 'faro.tracing.fetch' })],
    ...['active', 'inactive', 'background', 'terminate'].map(
      (state) =>
        [
          `iOS ${state} lifecycle events`,
          item(TransportItemType.EVENT, {
            name: EVENT_APP_LIFECYCLE,
            attributes: { [IOS_APP_STATE_ATTRIBUTE]: state },
          }),
        ] as [string, TransportItem]
    ),
    ...['created', 'background'].map(
      (state) =>
        [
          `Android ${state} lifecycle events`,
          item(TransportItemType.EVENT, {
            name: EVENT_APP_LIFECYCLE,
            attributes: { [ANDROID_APP_STATE_ATTRIBUTE]: state },
          }),
        ] as [string, TransportItem]
    ),
    [
      'the legacy background-to-active app_lifecycle_changed event',
      item(TransportItemType.EVENT, {
        name: 'app_lifecycle_changed',
        attributes: { fromState: 'background', toState: 'active' },
      }),
    ],
    [
      'a foreground value under another event name',
      item(TransportItemType.EVENT, {
        name: 'custom_lifecycle',
        attributes: { [IOS_APP_STATE_ATTRIBUTE]: 'foreground' },
      }),
    ],
    ['logs', item(TransportItemType.LOG, { message: 'heartbeat' })],
    ['errors', item(TransportItemType.EXCEPTION, { type: 'error', value: 'failure' })],
    ['measurements', item(TransportItemType.MEASUREMENT, { type: 'cpu', values: { usage: 1 } })],
    ['traces', item(TransportItemType.TRACE, { trace_id: 'trace-id' })],
  ])('treats %s as passive', (_name, transportItem) => {
    expect(classifySessionActivity(transportItem)).toBe(SessionActivityKind.Passive);
  });

  it('recognizes a fatal crash recovered from a previous session', () => {
    const recoveredCrash = item(
      TransportItemType.EXCEPTION,
      { fatal: true, type: 'crash', value: 'native crash' },
      'previous'
    );

    expect(isRecoveredCrashItem(recoveredCrash, 'current')).toBe(true);
    expect(isRecoveredCrashItem(recoveredCrash, 'previous')).toBe(false);
  });
});
