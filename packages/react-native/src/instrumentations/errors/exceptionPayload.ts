import { TransportItemType } from '@grafana/faro-core';
import type {
  API,
  BeforeSendHook,
  ExceptionEvent,
  ExceptionStackFrame,
  PushErrorOptions,
  TransportItem,
  Transports,
} from '@grafana/faro-core';

import { ExceptionCategory, type ExceptionCategoryType } from './const';

/**
 * Exception payload with the Faro spec fields that faro-core does not type yet: `category` and
 * `stacktrace.raw`. `value` is optional because an OS kill has none.
 */
export type ExceptionPayload = Omit<ExceptionEvent, 'fatal' | 'stacktrace' | 'value'> & {
  category?: ExceptionCategoryType;
  stacktrace?: { frames?: ExceptionStackFrame[]; raw?: string };
  value?: string;
};

export interface PushExceptionOptions extends Omit<PushErrorOptions, 'fatal'> {
  category: ExceptionCategoryType;
  /** The stack as text, sent as `stacktrace.raw`. */
  rawStacktrace?: string;
}

type UserActionWithBuffer = { addItem?: (item: TransportItem) => boolean };

/**
 * Pushes an error with the fields that faro-core's `pushError` cannot set yet. `pushError` builds the
 * item and hands it on synchronously, to `transports.execute` or, during an active user action, to
 * the action buffer, so both entry points are wrapped for the call. `addItem` is not part of
 * faro-core's public types.
 *
 * `transformItem` runs on every item sent during the call, after the exception fields are set.
 */
export function pushException(
  api: API,
  transports: Transports,
  error: Error,
  { category, rawStacktrace, ...options }: PushExceptionOptions,
  transformItem: (item: TransportItem) => TransportItem = (item) => item
): void {
  const apply = (item: TransportItem) => transformItem(withExceptionFields(item, category, rawStacktrace));

  const execute = transports.execute;
  transports.execute = (item) => execute(apply(item));

  const action = api.getActiveUserAction() as UserActionWithBuffer | undefined;
  const addItem = action?.addItem;
  if (action && typeof addItem === 'function') {
    action.addItem = (item) => addItem.call(action, apply(item));
  }

  try {
    api.pushError(error, options);
  } finally {
    transports.execute = execute;
    if (action && typeof addItem === 'function') {
      action.addItem = addItem;
    }
  }
}

function withExceptionFields(
  item: TransportItem,
  category: ExceptionCategoryType,
  rawStacktrace: string | undefined
): TransportItem {
  if (item.type !== TransportItemType.EXCEPTION) {
    return item;
  }

  const { fatal: _fatal, ...payload } = item.payload as ExceptionPayload & { fatal?: boolean };
  if (category === ExceptionCategory.OS_KILL) {
    // An OS kill has no message. pushError always sets one.
    delete payload.value;
  }
  const exception: ExceptionPayload = {
    ...payload,
    category,
    ...(rawStacktrace ? { stacktrace: { ...payload.stacktrace, raw: rawStacktrace } } : {}),
  };

  return { ...item, payload: exception } as TransportItem;
}

/**
 * Sets `category=handled_error` on an exception that has no category, such as one the app pushes
 * with `faro.api.pushError`, and removes the deprecated `fatal` field. Runs before the app's own
 * `beforeSend` hook.
 */
export function withExceptionDefaults(beforeSend?: BeforeSendHook): BeforeSendHook {
  return (item) => {
    const normalized = setExceptionDefaults(item);
    return beforeSend ? beforeSend(normalized) : normalized;
  };
}

function setExceptionDefaults(item: TransportItem): TransportItem {
  if (item.type !== TransportItemType.EXCEPTION) {
    return item;
  }

  const payload = item.payload as ExceptionPayload & { fatal?: boolean };
  if (payload.category && !('fatal' in payload)) {
    return item;
  }

  const { fatal: _fatal, ...exception } = payload;
  return {
    ...item,
    payload: { ...exception, category: exception.category ?? ExceptionCategory.HANDLED_ERROR },
  } as TransportItem;
}
