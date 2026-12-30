import { type ExceptionEvent, initializeFaro, type TransportItem, TransportItemType } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import type { ExceptionPayload } from '../errors/exceptionPayload';

import { ANRInstrumentation } from './instrumentation';

const MAIN_THREAD_STACK = [
  'com.example.app.MainActivity.onClick(MainActivity.kt:42)',
  'android.view.View.performClick(View.java:7448)',
].join('\n');

type NativeAnrModule = {
  acknowledgeANRs: ReturnType<typeof jest.fn>;
  getPendingANRs: ReturnType<typeof jest.fn>;
};

type TestableAnrInstrumentation = {
  checkANRStatus: (nativeModule: NativeAnrModule) => Promise<void>;
  drainPendingANRs: (nativeModule: NativeAnrModule) => Promise<void>;
  handleLiveAnrEvent: (nativeModule: NativeAnrModule, anrJson: string) => Promise<void>;
};

function anrJson(overrides: Record<string, unknown> = {}): string {
  return JSON.stringify({
    duration: 5000,
    source: 'ANRTracker',
    stacktrace: MAIN_THREAD_STACK,
    timestamp: 1710000000000,
    type: 'ANR',
    ...overrides,
  });
}

function createNativeModule({ pending = [] }: { pending?: string[] } = {}): NativeAnrModule {
  return {
    acknowledgeANRs: jest.fn().mockResolvedValue(undefined),
    getPendingANRs: jest.fn().mockResolvedValue(pending),
  };
}

function setup() {
  const transport = new MockTransport();
  const instrumentation = new ANRInstrumentation();
  initializeFaro(
    mockConfig({
      transports: [transport],
      instrumentations: [instrumentation],
    })
  );

  return { testable: instrumentation as unknown as TestableAnrInstrumentation, transport };
}

function exceptions(transport: MockTransport): Array<TransportItem<ExceptionPayload>> {
  return transport.items.filter((item) => item.type === TransportItemType.EXCEPTION) as unknown as Array<
    TransportItem<ExceptionPayload>
  >;
}

describe('ANRInstrumentation', () => {
  it('reports a watchdog ANR as a hang with the main-thread stack as raw text', async () => {
    const { testable, transport } = setup();

    await testable.checkANRStatus(createNativeModule({ pending: [anrJson()] }));

    const [item] = exceptions(transport);
    expect(item?.payload).toMatchObject({
      type: 'ANR',
      category: 'hang',
      value: 'Application Not Responding',
      context: { duration: '5000', mechanism: 'anr', source: 'ANRTracker', timestamp: '1710000000000' },
    });
    expect(item?.payload).not.toHaveProperty('fatal');
    expect(item?.payload.context).not.toHaveProperty('stacktrace');
    expect(item?.payload.stacktrace?.raw).toBe(
      [
        '    at com.example.app.MainActivity.onClick(MainActivity.kt:42)',
        '    at android.view.View.performClick(View.java:7448)',
      ].join('\n')
    );
    expect(item?.payload.stacktrace?.frames).toEqual([
      { module: 'com.example.app.MainActivity', function: 'onClick', filename: 'MainActivity.kt', lineno: 42 },
      { module: 'android.view.View', function: 'performClick', filename: 'View.java', lineno: 7448 },
    ]);
  });

  it('keeps the contract value and puts a native description in context', async () => {
    const { testable, transport } = setup();

    await testable.checkANRStatus(createNativeModule({ pending: [anrJson({ description: 'Main thread blocked' })] }));

    const [item] = exceptions(transport);
    expect(item?.payload.value).toBe('Application Not Responding');
    expect(item?.payload.context?.['description']).toBe('Main thread blocked');
  });

  it('skips a watchdog ANR without a main-thread stack', async () => {
    const { testable, transport } = setup();
    const nativeModule = createNativeModule({ pending: [anrJson({ stacktrace: '' })] });

    await testable.checkANRStatus(nativeModule);

    expect(exceptions(transport)).toEqual([]);
    expect(nativeModule.acknowledgeANRs).toHaveBeenCalledWith([1710000000000]);
  });

  it('reports a tracker ANR once when the live event and the poll both deliver it', async () => {
    const { testable, transport } = setup();
    const nativeModule = createNativeModule({ pending: [anrJson()] });

    await testable.handleLiveAnrEvent(nativeModule, anrJson());
    await testable.checkANRStatus(nativeModule);

    expect(exceptions(transport)).toHaveLength(1);
    expect(nativeModule.acknowledgeANRs).toHaveBeenCalledWith([1710000000000]);
  });

  it('does not send an anr measurement', async () => {
    const { testable, transport } = setup();

    await testable.drainPendingANRs(createNativeModule({ pending: [anrJson()] }));
    await testable.handleLiveAnrEvent(createNativeModule(), anrJson({ timestamp: 1710000060000 }));

    expect(transport.items.filter((item) => item.type === TransportItemType.MEASUREMENT)).toEqual([]);
    expect(exceptions(transport)).toHaveLength(2);
  });

  it('skips a stack sampled on the crash handler instead of the blocked main thread', async () => {
    const { testable, transport } = setup();
    const nativeModule = createNativeModule({
      pending: [
        anrJson({ stacktrace: 'com.grafana.faro.reactnative.FaroUncaughtExceptionHandler.uncaughtException(X.kt:1)' }),
      ],
    });

    await testable.checkANRStatus(nativeModule);

    expect(exceptions(transport)).toEqual([]);
    expect(nativeModule.acknowledgeANRs).toHaveBeenCalledWith([1710000000000]);
  });

  it('reports an unreadable pending ANR as a hang', async () => {
    const { testable, transport } = setup();

    await testable.checkANRStatus(createNativeModule({ pending: ['not json'] }));

    const [item] = exceptions(transport) as unknown as Array<TransportItem<ExceptionEvent>>;
    expect(item?.payload).toMatchObject({
      type: 'ANR',
      category: 'hang',
      value: 'Application Not Responding',
      context: { mechanism: 'anr', raw: 'not json' },
    });
    expect(item?.payload).not.toHaveProperty('fatal');
  });
});
