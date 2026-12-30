import { NativeEventEmitter } from 'react-native';

import { initializeFaro, type TransportItem } from '@grafana/faro-core';
import { mockConfig, MockTransport } from '@grafana/faro-test-utils';

import { AppStateInstrumentation, EVENT_APP_LIFECYCLE } from './index';

// The package allows faro-core versions from before 2.12.0, which have neither `captureMetas` nor
// `metas.capture`.
jest.mock('@grafana/faro-core', () => ({ ...jest.requireActual('@grafana/faro-core'), captureMetas: undefined }));

jest.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  AppState: { currentState: 'active', addEventListener: jest.fn(() => ({ remove: jest.fn() })) },
  NativeModules: { FaroReactNativeModule: { startAppLifecycle: jest.fn(), stopAppLifecycle: jest.fn() } },
  NativeEventEmitter: jest.fn(() => ({ addListener: jest.fn(() => ({ remove: jest.fn() })) })),
}));

it('sends lifecycle events with a faro-core that cannot capture metas', () => {
  const transport = new MockTransport();
  const instrumentation = new AppStateInstrumentation();
  const { metas } = initializeFaro(mockConfig({ transports: [transport], instrumentations: [instrumentation] }));
  delete (metas as { capture?: unknown }).capture;
  metas.add({ session: { id: 'session-1' } });

  const emitter = (NativeEventEmitter as unknown as jest.Mock).mock.results[0]?.value as { addListener: jest.Mock };
  const listener = emitter.addListener.mock.calls[0]?.[1] as (change: unknown) => void;
  listener({ state: 'background', timestamp: Date.now() });
  instrumentation.unpatch();

  const items = transport.items as TransportItem[];
  expect(items).toHaveLength(1);
  expect(items[0]?.payload).toMatchObject({ name: EVENT_APP_LIFECYCLE });
  expect(items[0]?.meta.session?.id).toBe('session-1');
});
