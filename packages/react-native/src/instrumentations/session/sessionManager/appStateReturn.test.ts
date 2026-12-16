/**
 * The session managers treat `AppState` from `background` to `active` as a return only without the
 * native lifecycle module. With it, the native `foreground` event is the return, and React Native's
 * Android `AppState` also goes to `background` on pause, for example under a permission dialog.
 */

import { NativeModules } from 'react-native';

import type { Metas } from '@grafana/faro-core';

type AppStateHandler = { handleAppStateChange: (state: 'active' | 'background') => void };
type Manager = { checkSession: (...args: unknown[]) => unknown; unpatch: () => void };

const originalNativeModule = NativeModules.FaroReactNativeModule;
const metas = { addListener: jest.fn(), removeListener: jest.fn() } as unknown as Metas;

function load(
  managerName: 'VolatileSessionsManager' | 'MmkvPersistentSessionsManager',
  nativeLifecycleRunning: boolean
) {
  let manager: Manager | undefined;
  let meaningful: unknown;

  jest.isolateModules(() => {
    jest.doMock('react-native-mmkv', () => ({
      createMMKV: jest.fn(() => ({ getString: jest.fn(), set: jest.fn(), remove: jest.fn() })),
    }));
    jest.doMock('../sessionProcess', () => ({
      claimSessionPersistenceStorageId: jest.fn(() => 'grafana-faro-react-native-session'),
      getSessionProcessInfo: jest.fn(() => ({ identifier: 'com.example.myapp', isMain: true })),
      releaseSessionPersistenceOwnership: jest.fn(() => true),
    }));
    const { setNativeLifecycleRunning } = require('../../appState/nativeLifecycle');
    meaningful = require('../sessionActivity').SessionActivityKind.Meaningful;
    if (nativeLifecycleRunning) {
      setNativeLifecycleRunning(true);
    }
    const module =
      managerName === 'VolatileSessionsManager'
        ? require('./VolatileSessionManager')
        : require('./MmkvPersistentSessionsManager');
    manager = new module[managerName](metas);
  });

  if (!manager) {
    throw new Error(`${managerName} did not load`);
  }

  const checkSession = jest.spyOn(manager, 'checkSession').mockImplementation(() => undefined);
  const returnFromBackground = () => {
    const handler = manager as unknown as AppStateHandler;
    handler.handleAppStateChange('background');
    handler.handleAppStateChange('active');
  };

  return { manager, checkSession, meaningful, returnFromBackground };
}

beforeEach(() => {
  NativeModules.FaroReactNativeModule = {
    claimSessionPersistence: () => true,
    getSessionProcessIdentifier: () => 'com.example.myapp',
    isMainSessionProcess: () => true,
    releaseSessionPersistence: () => true,
  };
});

afterAll(() => {
  NativeModules.FaroReactNativeModule = originalNativeModule;
});

describe.each(['VolatileSessionsManager', 'MmkvPersistentSessionsManager'] as const)('%s AppState return', (name) => {
  it('is not a return while native lifecycle runs, as under an Android permission dialog', () => {
    const { manager, checkSession, returnFromBackground } = load(name, true);

    returnFromBackground();

    expect(checkSession).not.toHaveBeenCalled();
    manager.unpatch();
  });

  it('is still a return without the native lifecycle module', () => {
    const { manager, checkSession, meaningful, returnFromBackground } = load(name, false);

    returnFromBackground();

    expect(checkSession).toHaveBeenCalledTimes(1);
    expect(checkSession).toHaveBeenCalledWith(meaningful);
    manager.unpatch();
  });
});
