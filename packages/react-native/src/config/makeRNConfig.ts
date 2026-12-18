import { defaultGlobalObjectKey, defaultUnpatchedConsole } from '@grafana/faro-core';
import type { Config, MetaApp } from '@grafana/faro-core';

import { withExceptionDefaults } from '../instrumentations/errors/exceptionPayload';
import { getStackFramesFromError } from '../instrumentations/errors/stackTraceParser';
import type { PreloadedMobileMeta } from '../instrumentations/session/sessionAttributes';
import { defaultSessionTrackingConfig } from '../instrumentations/session/sessionManager/sessionConstants';
import { InternalLoggerLevel, LogLevel } from '../internalLogger';
import { getMetroInjectedBundleId } from '../metas/appBuildIdentity';
import { getDynamicDeviceStateMeta, resolveDynamicDeviceStateGroups } from '../metas/dynamicDeviceState';
import { getPageMeta } from '../metas/page';
import { getScreenMeta } from '../metas/screen';
import { getSdkMeta } from '../metas/sdk';
import { ConsoleTransport } from '../transports/console';
import { FetchTransport } from '../transports/fetch';
import { OfflineTransport } from '../transports/offline';

import { getRNInstrumentations } from './getRNInstrumentations';
import type { ReactNativeConfig, ReactNativeFullConfig } from './types';

const DEFAULT_OFFLINE_CACHE_MS = 3 * 24 * 60 * 60 * 1000; // 3 days

// Batching stays off unless the app opts in, so each item is sent as soon as it is captured.
const defaultBatchingConfig = {
  enabled: false,
  sendTimeout: 250,
  itemLimit: 50,
} satisfies NonNullable<Config['batching']>;

/**
 * Resolves `meta.app.bundleId` when it is not already supplied by faro-core from
 * the Metro preamble (`registerInitialMetas` / `__faroBundleId_<appName>`).
 *
 * Priority: explicit `config.app.bundleId` → Metro preamble (core) → DeviceInfo
 * fallback (`applicationId@versionCode@versionName`, same shape Gradle/Metro use).
 */
function resolveAppBundleId(
  configApp: MetaApp | undefined,
  appName: string | undefined,
  appSymbolsBundleId?: string
): string | undefined {
  if (configApp?.bundleId) {
    return configApp.bundleId;
  }
  const metroId = getMetroInjectedBundleId(appName);
  if (metroId) {
    return metroId;
  }
  return appSymbolsBundleId;
}

/**
 * Builds transports. FetchTransport is always added when url is provided.
 * User can enable offline and console via enableTransports.
 *
 * At most one OfflineTransport is kept. The first one in `config.transports`
 * wins over `enableTransports.offline`, so its options apply; extra ones are
 * disposed.
 */
function buildTransports(config: ReactNativeConfig): Config['transports'] {
  const { enableTransports = { offline: false, console: false } } = config;

  if (!config.url) {
    throw new Error('url is required. Provide the Faro collector URL.');
  }

  const extraTransports = config.transports ?? [];
  const [suppliedOffline, ...extraOffline] = Array.from(
    new Set(extraTransports.filter((transport): transport is OfflineTransport => transport instanceof OfflineTransport))
  );
  const warn = (message: string) => (config.unpatchedConsole ?? defaultUnpatchedConsole).warn(`Faro: ${message}`);

  if (suppliedOffline && enableTransports.offline) {
    warn('enableTransports.offline is ignored: using the OfflineTransport from transports');
  }
  if (extraOffline.length > 0) {
    warn('Only one OfflineTransport is used; the others in transports were disposed');
    extraOffline.forEach((transport) => transport.dispose());
  }

  const builtTransports: Config['transports'] = [];

  const offline =
    suppliedOffline ??
    (enableTransports.offline ? new OfflineTransport({ maxCacheDurationMs: DEFAULT_OFFLINE_CACHE_MS }) : undefined);
  if (offline) {
    builtTransports.push(offline);
  }

  builtTransports.push(
    new FetchTransport({
      url: config.url,
      apiKey: config.apiKey,
    })
  );

  if (enableTransports.console) {
    builtTransports.push(new ConsoleTransport({ level: LogLevel.DEBUG }));
  }

  const transports = [
    ...builtTransports,
    ...extraTransports.filter((transport) => !(transport instanceof OfflineTransport)),
  ];
  // Before core initialization, so sends made while instrumentations initialize can be stored.
  offline?.connectTransportList(transports);
  return transports;
}

/**
 * Builds instrumentations from config flags.
 */
function buildInstrumentations(config: ReactNativeConfig): Config['instrumentations'] {
  const baseInstrumentations = getRNInstrumentations(config);
  const extraInstrumentations = config.instrumentations ?? [];
  return [...baseInstrumentations, ...extraInstrumentations];
}

/**
 * React Native stacktrace parser. Uses getStackFramesFromError for RN-specific formats.
 */
function createParseStacktrace(releaseBundleFilename: string | undefined): Config['parseStacktrace'] {
  return (err) => ({
    frames: getStackFramesFromError(err, { releaseBundleFilename }),
  });
}

/**
 * Creates a full Faro config from React Native flag-based config.
 *
 * Based on flags, builds instrumentations and transports automatically.
 * Client just enables what they need; makeRNConfig does the rest.
 *
 * @param preloadedMobileMeta Device/session fields and structured mobile meta (passed from async `initializeFaro`).
 * @param appSymbolsBundleId Encoded `meta.app.bundleId` for server-side symbol retrace.
 */
export function makeRNConfig(
  config: ReactNativeConfig,
  preloadedMobileMeta?: PreloadedMobileMeta,
  appSymbolsBundleId?: string
): ReactNativeFullConfig {
  const { app: preloadedAppMeta, device: staticDeviceMeta, ...structuredMobileMeta } = preloadedMobileMeta?.meta ?? {};
  const mobileMetas = Object.keys(structuredMobileMeta).length > 0 ? [structuredMobileMeta] : [];
  const defaultMetas = [
    getSdkMeta(),
    getPageMeta(),
    getScreenMeta(),
    ...mobileMetas,
    getDynamicDeviceStateMeta(staticDeviceMeta, resolveDynamicDeviceStateGroups(config.dynamicDeviceState)),
  ];
  const customMetas = config.metas ?? [];
  const transports = buildTransports(config);
  const instrumentations = buildInstrumentations(config);
  const installationId = config.app.installationId ?? preloadedAppMeta?.installationId;

  const releaseBundleFilename = config.releaseBundleFilename;
  const bundleIdValue = resolveAppBundleId(config.app, config.app?.name, appSymbolsBundleId);
  const app = {
    ...preloadedAppMeta,
    ...config.app,
    ...(installationId && { installationId }),
    ...(bundleIdValue && { bundleId: bundleIdValue }),
  };
  // Core merges metadata shallowly. Supply the complete app object so native
  // metadata cannot replace configured fields such as version and environment.
  const appMetasIfPresent = preloadedAppMeta || bundleIdValue ? [{ app }] : [];

  return {
    app,
    ...(preloadedMobileMeta != null && {
      preloadedMobileMeta: preloadedMobileMeta.meta,
      preloadedSessionDeviceAttributes: preloadedMobileMeta.sessionAttributes,
    }),
    dedupe: config.dedupe ?? true,
    globalObjectKey: config.globalObjectKey ?? defaultGlobalObjectKey,
    internalLoggerLevel: config.internalLoggerLevel ?? InternalLoggerLevel.ERROR,
    isolate: config.isolate ?? false,
    parseStacktrace: config.parseStacktrace ?? createParseStacktrace(releaseBundleFilename),
    paused: config.paused ?? false,
    preventGlobalExposure: config.preventGlobalExposure ?? false,
    unpatchedConsole: config.unpatchedConsole ?? defaultUnpatchedConsole,
    batching: {
      ...defaultBatchingConfig,
      ...config.batching,
    },
    sessionTracking: {
      ...defaultSessionTrackingConfig,
      ...config.sessionTracking,
    },
    metas: [...defaultMetas, ...customMetas, ...appMetasIfPresent],
    instrumentations,
    transports,
    ignoreUrls: config.ignoreUrls ?? [],
    ignoreErrors: config.ignoreErrors,
    beforeSend: withExceptionDefaults(config.beforeSend),
    preserveOriginalError: config.preserveOriginalError,
    userActionsInstrumentation: config.userActionsOptions,
    consoleInstrumentation: config.consoleCaptureOptions,
  };
}
