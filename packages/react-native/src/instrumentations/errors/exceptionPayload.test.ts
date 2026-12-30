import { initializeFaro, type TransportItem, TransportItemType } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import { ExceptionCategory } from './const';
import { type ExceptionPayload, pushException, withExceptionDefaults } from './exceptionPayload';

function exceptionPayloads(transport: MockTransport): ExceptionPayload[] {
  return transport.items
    .filter((item) => item.type === TransportItemType.EXCEPTION)
    .map((item) => item.payload as ExceptionPayload);
}

function setup(config: Parameters<typeof mockConfig>[0] = {}) {
  const transport = new MockTransport();
  const faro = initializeFaro(mockConfig({ transports: [transport], ...config }));
  return { faro, transport };
}

describe('pushException', () => {
  it('sets the category and removes fatal', () => {
    const { faro, transport } = setup();

    pushException(faro.api, faro.transports, new Error('boom'), {
      category: ExceptionCategory.HANG,
      type: 'ANR',
    });

    const [payload] = exceptionPayloads(transport);
    expect(payload).toMatchObject({ type: 'ANR', value: 'boom', category: 'hang' });
    expect(payload).not.toHaveProperty('fatal');
  });

  it('sends an OS kill without a value', () => {
    const { faro, transport } = setup();

    pushException(faro.api, faro.transports, new Error(''), {
      category: ExceptionCategory.OS_KILL,
      type: 'LowMemoryKill',
    });

    const [payload] = exceptionPayloads(transport);
    expect(payload).toMatchObject({ type: 'LowMemoryKill', category: 'os_kill' });
    expect(payload).not.toHaveProperty('value');
  });

  it('sends the raw stack next to the parsed frames', () => {
    const { faro, transport } = setup();
    const stackFrames = [{ filename: 'Foo.kt', function: 'bar', lineno: 1 }];

    pushException(faro.api, faro.transports, new Error('boom'), {
      category: ExceptionCategory.CRASH,
      rawStacktrace: 'at Foo.bar(Foo.kt:1)',
      stackFrames,
    });

    expect(exceptionPayloads(transport)[0]?.stacktrace).toEqual({ frames: stackFrames, raw: 'at Foo.bar(Foo.kt:1)' });
  });

  it('sends a raw stack without frames when none were parsed', () => {
    const { faro, transport } = setup();
    const error = new Error('boom');
    error.stack = undefined;

    pushException(faro.api, faro.transports, error, {
      category: ExceptionCategory.CRASH,
      rawStacktrace: 'unparsed',
    });

    expect(exceptionPayloads(transport)[0]?.stacktrace).toEqual({ raw: 'unparsed' });
  });

  it('sets the category on an error buffered by an active user action', () => {
    const { faro, transport } = setup();
    const action = faro.api.startUserAction('tap');

    pushException(faro.api, faro.transports, new Error('boom'), { category: ExceptionCategory.UNHANDLED_ERROR });
    expect(exceptionPayloads(transport)).toHaveLength(0);
    (action as unknown as { end: () => void }).end();

    expect(exceptionPayloads(transport)[0]?.category).toBe('unhandled_error');
  });

  it('applies the item transform and restores the transports', () => {
    const { faro, transport } = setup();
    const execute = faro.transports.execute;
    const transformItem = jest.fn((item: TransportItem) => ({ ...item, meta: { ...item.meta, view: { name: 'x' } } }));

    pushException(faro.api, faro.transports, new Error('boom'), { category: ExceptionCategory.CRASH }, transformItem);

    expect(transformItem).toHaveBeenCalledTimes(1);
    expect(transport.items[0]?.meta.view).toEqual({ name: 'x' });
    expect(faro.transports.execute).toBe(execute);
  });

  it('leaves later pushes unchanged', () => {
    const { faro, transport } = setup();

    pushException(faro.api, faro.transports, new Error('first'), { category: ExceptionCategory.CRASH });
    faro.api.pushError(new Error('second'));

    expect(exceptionPayloads(transport).map((payload) => payload.category)).toEqual(['crash', undefined]);
  });
});

describe('withExceptionDefaults', () => {
  it('sets handled_error on an exception the app pushes', () => {
    const { faro, transport } = setup({ beforeSend: withExceptionDefaults() });

    faro.api.pushError(new Error('caught'), { fatal: true });

    const [payload] = exceptionPayloads(transport);
    expect(payload?.category).toBe('handled_error');
    expect(payload).not.toHaveProperty('fatal');
  });

  it('keeps a category that is already set', () => {
    const { faro, transport } = setup({ beforeSend: withExceptionDefaults() });

    pushException(faro.api, faro.transports, new Error('hang'), { category: ExceptionCategory.HANG });

    expect(exceptionPayloads(transport)[0]?.category).toBe('hang');
  });

  it('runs the app hook after the defaults and respects its result', () => {
    const appHook = jest.fn((item: TransportItem) => (item.type === TransportItemType.EXCEPTION ? null : item));
    const { faro, transport } = setup({ beforeSend: withExceptionDefaults(appHook) });

    faro.api.pushError(new Error('dropped'));
    faro.api.pushEvent('kept');

    expect(appHook.mock.calls[0]?.[0].payload).toMatchObject({ category: 'handled_error' });
    expect(exceptionPayloads(transport)).toHaveLength(0);
    expect(transport.items).toHaveLength(1);
  });

  it('does not change other items', () => {
    const hook = withExceptionDefaults();
    const event: TransportItem = {
      type: TransportItemType.EVENT,
      meta: {},
      payload: { name: 'x', domain: 'test', timestamp: '2026-01-01T00:00:00.000Z' },
    };

    expect(hook(event)).toBe(event);
  });
});
