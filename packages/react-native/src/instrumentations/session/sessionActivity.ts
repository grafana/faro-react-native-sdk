import { EVENT_VIEW_CHANGED, TransportItemType } from '@grafana/faro-core';
import type { EventAttributes, TransportItem } from '@grafana/faro-core';

import { EVENT_NAVIGATION } from '../../navigation/utils';
import {
  ANDROID_APP_STATE_ATTRIBUTE,
  APP_LIFECYCLE_FOREGROUND,
  EVENT_APP_LIFECYCLE,
  IOS_APP_STATE_ATTRIBUTE,
  isStartingStateLifecycleEvent,
} from '../appState';

export enum SessionActivityKind {
  Meaningful = 'meaningful',
  Passive = 'passive',
}

type ActivityEventPayload = {
  action?: unknown;
  attributes?: EventAttributes;
  name?: string;
};

/** Classifies how a transport item affects the session inactivity window. */
export function classifySessionActivity(item: TransportItem): SessionActivityKind {
  const payload = item.payload as ActivityEventPayload;

  if (payload.action != null) {
    return SessionActivityKind.Meaningful;
  }

  if (item.type !== TransportItemType.EVENT) {
    return SessionActivityKind.Passive;
  }

  if (payload.name === EVENT_VIEW_CHANGED || payload.name === EVENT_NAVIGATION) {
    return SessionActivityKind.Meaningful;
  }

  // Only the return to the foreground counts. The starting state and every other value are passive.
  if (
    payload.name === EVENT_APP_LIFECYCLE &&
    !isStartingStateLifecycleEvent(item.payload) &&
    (payload.attributes?.[IOS_APP_STATE_ATTRIBUTE] === APP_LIFECYCLE_FOREGROUND ||
      payload.attributes?.[ANDROID_APP_STATE_ATTRIBUTE] === APP_LIFECYCLE_FOREGROUND)
  ) {
    return SessionActivityKind.Meaningful;
  }

  return SessionActivityKind.Passive;
}

type CrashPayload = {
  fatal?: unknown;
  type?: unknown;
};

/** Recovered crashes keep the session captured by the previous process. */
export function isRecoveredCrashItem(item: TransportItem, currentSessionId: string | undefined): boolean {
  if (item.type !== TransportItemType.EXCEPTION || item.meta.session?.id == null) {
    return false;
  }

  const payload = item.payload as CrashPayload;
  return payload.type === 'crash' && payload.fatal === true && item.meta.session.id !== currentSessionId;
}
