import type { Config } from '@grafana/faro-core';

// Faro and transports each expose a reference to the pause function. Both write
// this same config field, even when an app saved the function before registration.
export function observePause(config: Config, isPaused: () => boolean, changed: () => void): (() => void) | undefined {
  const descriptor = Object.getOwnPropertyDescriptor(config, 'paused');
  if (descriptor ? !descriptor.configurable || !descriptor.writable : !Object.isExtensible(config)) {
    return undefined;
  }
  let paused = config.paused;
  let observed = false;
  const get = () => {
    observed = true;
    return paused;
  };
  Object.defineProperty(config, 'paused', {
    configurable: true,
    enumerable: descriptor?.enumerable ?? true,
    get,
    set(value: Config['paused']) {
      if (value !== paused) {
        paused = value;
        changed();
      }
    },
  });
  const restore = () => {
    if (Object.getOwnPropertyDescriptor(config, 'paused')?.get !== get) {
      return;
    }
    if (descriptor || paused !== undefined) {
      Object.defineProperty(config, 'paused', {
        configurable: true,
        enumerable: true,
        writable: true,
        ...descriptor,
        value: paused,
      });
    } else {
      Reflect.deleteProperty(config, 'paused');
    }
  };
  // Some older core versions keep a private pause flag. A pause and resume
  // between two callbacks would leave an unobserved gap on those versions.
  try {
    isPaused();
  } finally {
    if (!observed) {
      restore();
    }
  }
  return observed ? restore : undefined;
}
