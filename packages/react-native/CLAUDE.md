# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this directory.

## Package Overview

`@grafana/faro-react-native` is the core SDK package providing instrumentations, metas, and transports for React Native applications.

**Main exports** (see `src/index.ts`):

- `initializeFaro()` - SDK initialization
- `getRNInstrumentations()` - Default instrumentation bundle
- Individual instrumentations (ErrorsInstrumentation, ConsoleInstrumentation, etc.)
- React components (FaroErrorBoundary, withFaroUserAction, etc.)
- Transports (FetchTransport, ConsoleTransport)
- Metas (device, screen, SDK)
- Navigation utilities (useFaroNavigation, ReactNativeNavigationIntegration)

## Commands

```bash
# Run tests
yarn quality:test

# Run tests in watch mode
yarn quality:test --watch

# Run specific test file
npx jest src/instrumentations/errors/instrumentation.test.ts

# Build (CJS + ESM + types)
yarn build

# Watch mode (development)
yarn watch

# Lint
yarn quality:lint

# Format code
yarn quality:format

# Check circular dependencies
yarn quality:circular-deps
```

## Directory Structure

```
src/
├── config/                    # SDK configuration
│   ├── getRNInstrumentations.ts   # Default instrumentation bundle
│   └── types.ts                    # Config TypeScript types
├── errorBoundary/             # React error boundary components
├── instrumentations/          # Core instrumentations
│   ├── appState/              # App foreground/background tracking
│   ├── console/               # Console log capture
│   ├── errors/                # Error and promise rejection tracking
│   ├── http/                  # HTTP request instrumentation
│   ├── performance/           # CPU/memory monitoring (native)
│   ├── session/               # Session management with AsyncStorage
│   ├── startup/               # App startup time (native)
│   ├── userActions/           # User interaction tracking
│   └── view/                  # Screen/navigation tracking
├── metas/                     # Metadata providers
│   ├── device.ts              # Device information
│   ├── page.ts                # Page/screen meta
│   ├── screen.ts              # Screen tracking
│   └── sdk.ts                 # SDK version info
├── navigation/                # React Navigation integration
├── transports/                # Transport implementations
│   ├── console/               # Console debug transport
│   └── fetch/                 # HTTP transport to Faro collector
└── initialize.ts              # Main initialization logic
```

## Architecture Patterns

### Instrumentation Lifecycle

All instrumentations extend `BaseInstrumentation` from `@grafana/faro-core`:

```typescript
export class MyInstrumentation extends BaseInstrumentation {
  readonly name = '@grafana/faro-react-native:instrumentation-name';
  readonly version = VERSION;

  initialize(): void {
    // Called by Faro during initializeFaro()
    // Set up listeners, patch globals, etc.
  }

  unpatch(): void {
    // Optional cleanup
    // Restore original APIs, remove listeners
  }

  destroy(): void {
    this.unpatch();
  }
}
```

**Critical patterns:**

1. Store references to original APIs before patching
2. Use `this.api` to access Faro API (pushEvent, pushLog, pushError, etc.)
3. Use `this.logDebug()` / `this.logInfo()` for internal logging (never console.log)
4. Handle missing globals gracefully (check if API exists before patching)
5. Keep `unpatch()` idempotent and forward `destroy()` to it; Faro Core's
   instrumentation lifecycle invokes `destroy()`

### Session Management

Sessions are managed by `SessionInstrumentation` with two modes:

**Persistent (MMKV):**

- Minimal session state is stored between app processes
- Every process start creates a new session linked to the previous ID when available
- Sessions have a four-hour maximum lifetime and a 15-minute inactivity timeout by default

**Volatile (in-memory):**

- New session each app launch
- No storage overhead

**Session bookkeeping runs at capture time.** `SessionInstrumentation` wraps `faro.transports.execute` so expiry, activity, attribution, and sampling are handled before faro-core queues an item for batching. Only a stateless sampling `beforeSend` hook remains, as a safety net for items that still carry the internal `isSampled` marker. The wrapper is installed once per transports object, routes to the owning instance's handler, and is restored in `unpatch()`. Code that sends without `transports.execute`, such as recovered crash replay, must call `captureSessionItem()` from `session/sessionCapture.ts` first.

**Session attributes** are automatically collected via `getSessionAttributes()`:

- Device OS, version, manufacturer, model
- React Native version
- No device type: Android has no reliable phone or tablet signal, so `device_type` is not sent
- Emulator detection
- No SDK version: it is in `meta.sdk.version` (`getSdkMeta` in `metas/sdk.ts`)

### User Actions System

User actions track user interactions and correlate them with HTTP requests and errors.

**Two APIs:**

1. **HOC (Recommended):**

```typescript
const TrackedButton = withFaroUserAction(TouchableOpacity, 'action_name');
```

- Automatically starts action on press
- Tracks HTTP requests triggered during action
- Ends action after ~100ms of inactivity
- Enters "halt" state if HTTP pending (waits up to 10s)

2. **Manual API:**

```typescript
const action = trackUserAction('action_name', { context });
// ... do work
action?.end();
```

**HTTP Correlation:**
`HttpInstrumentation` checks if a user action is active and adds correlation metadata.

### Error Handling

`ErrorsInstrumentation` patches React Native's `ErrorUtils`:

- Captures unhandled errors
- Captures promise rejections
- Parses React Native stack traces (multiple formats)
- Deduplicates errors (configurable window)
- Filters errors by regex patterns

**Stack trace parsing** handles:

- Dev mode: `at functionName (file.js:123:45)`
- Release: `functionName@123:456`
- Native: `at functionName (native)`
- Metro: `at Object.functionName (/path/to/file.js:123:456)`

### Error Type Conventions

Every exception sets `category` and never `fatal`. faro-core's `pushError` cannot set `category` or `stacktrace.raw` yet, so instrumentations push through `pushException()` (`src/instrumentations/errors/exceptionPayload.ts`). `makeRNConfig` adds a `beforeSend` step that sets `category=handled_error` on exceptions without one, such as app `faro.api.pushError` calls, and removes `fatal`.

| `category`        | Sent for                                                                    |
| ----------------- | --------------------------------------------------------------------------- |
| `crash`           | Native crashes recovered on the next launch                                 |
| `hang`            | `type=ANR` (watchdog) and `type=ANRKill` (ApplicationExitInfo `REASON_ANR`) |
| `os_kill`         | `type=LowMemoryKill` or `ExcessiveResourceUsageKill`, importance below 300  |
| `unhandled_error` | Global handler JS errors, fatal or not, and unhandled promise rejections    |
| `handled_error`   | App `pushError` calls and `console.error`                                   |

`ANR` and `ANRKill` have the value `Application Not Responding`. The Android description goes in `context.description`. `ANRInstrumentation` sends only the watchdog `ANR`s of the current process. Crash reporting (`FaroCrashReporter.kt`) replays, with the session of the process that hung, the `REASON_ANR` exits as `ANRKill` at the kill time, and the watchdog `ANR`s that an earlier process saved in `FaroAnrCache` but did not deliver, at the detection time. Each saved watchdog `ANR` carries `pid` and `processStartMs`, which identify its process. An `ANRKill` is sent even without a stack. A watchdog `ANR` without a valid main-thread stack is dropped. A fatal JS error is `unhandled_error`, not `crash`. When it ends the app, native crash reporting sends the crash on the next launch, so `crash` would count it twice.

`type` is the real exception class or signal: `TypeError`, `java.lang.IllegalStateException`, `NSInvalidArgumentException`, `SIGSEGV`. Default to `Error`. Never use a category (`crash`) or a generic bucket (`react_native_error`, `flutter_error`) as `type`. Only `ANR`, `ANRKill`, `LowMemoryKill` and `ExcessiveResourceUsageKill` are reserved types.

The native Android and iOS stack goes in `stacktrace.raw`, next to the parsed frames, not in `context`. The normative contract is the Faro exception convention in the [Frontend Observability Knowledge Workbench](https://github.com/grafana/frontend-o11y-knowledge-workbench).

```typescript
// ✅ Good - real error type and an explicit category
pushException(this.api, this.transports, error, {
  category: ExceptionCategory.UNHANDLED_ERROR,
  type: error.name || 'Error',
});

// ❌ Bad - category as type, deprecated fatal
this.api.pushError(error, { type: 'crash', fatal: true });
```

### Transport System

**Batching** is handled by faro-core, not by the transports:

- Off by default; `makeRNConfig` merges the app's `batching` config over `{ enabled: false, sendTimeout: 250, itemLimit: 50 }`
- When enabled, core queues items and runs `beforeSend` hooks at flush time, not capture time. Session logic must not live in a `beforeSend` hook (see Session Management)
- With an unbatched transport (such as `ConsoleTransport`) present, faro-core 2.8.2 runs `beforeSend` hooks on both delivery paths, so hooks must be free of side effects
- Fatal JS errors are pushed through `pushWithoutBatching()` (`src/transports/pushWithoutBatching.ts`), which temporarily replaces `transports.execute` to apply session capture and `beforeSend` hooks once and send to every transport immediately. faro-core still holds errors pushed during an active user action until the action ends
- Core only flushes early on `document` visibility changes, so nothing is sent early when an RN app goes to the background
- Core groups a flush by `meta` before `beforeSend` hooks run, and `getTransportBody()` uses the first item's `meta`. `FetchTransport.send()` regroups by final `meta` and sends the groups sequentially, so each `send()` call holds at most one request-buffer slot at a time. Core calls `send()` once per pre-hook group without awaiting and flushes can overlap, so concurrent sends still share the buffer limit, and groups that find it full are dropped. Groups after a 429 or circuit-breaker backoff are skipped. `sendWithResult()` sends one request and expects items that share `meta`. Custom batched transports still receive mixed post-hook `meta` from faro-core

**FetchTransport:**

- Respects 429 rate limiting
- Circuit breaker after 3 consecutive failures
- 30-second backoff when offline
- Automatically filters collector URLs from HttpInstrumentation

**ConsoleTransport:**

- Logs telemetry to console for debugging
- Configurable log level
- Shows full metadata structure

**Critical:** Both transports must handle failures silently to prevent infinite loops.

## Native Modules

### Performance Instrumentation

Native code only reads raw process counters through the async `getPerformanceSnapshot(cpu, memory)` method, on a background thread or queue. `src/instrumentations/performance/` computes CPU utilization per window, converts memory to MB, applies the foreground cadence and emits `app.cpu_usage` / `app.memory` events.

**iOS (`ios/CPUInfo.swift`, `ios/FaroReactNative.swift`, `ios/FaroReactNativeModule.mm`):**

- CPU time: `getrusage(RUSAGE_SELF)` user + system, in ms
- Clock: `clock_gettime_nsec_np(CLOCK_UPTIME_RAW)`; CPU count: `ProcessInfo.activeProcessorCount`
- Memory: `phys_footprint` from `task_info(TASK_VM_INFO)`, in bytes

**Android (`android/src/main/java/com/grafana/faro/reactnative/ProcessUsage.kt`):**

- CPU time: `utime + stime` from `/proc/self/stat` (no child time), in ms
- Clock: `SystemClock.elapsedRealtimeNanos()`; CPU count: `Runtime.availableProcessors()`
- Memory: `VmRSS` from `/proc/self/status`, in bytes

### Startup Instrumentation

Measures app startup time from process start:

**iOS (`ios/FaroReactNative.swift`):**

- Uses `sysctl()` with `KERN_PROC_PID` to query process start time
- Returns milliseconds since process start

**Android (`android/`):**

- Uses `Process.getStartElapsedRealtime()` (API 24+)
- Currently blocked by workspace gradle issues (code is ready)

**Native module configuration:**

- `react-native.config.js` enables autolinking
- `FaroReactNative.podspec` configures iOS pod
- Forces Old Architecture mode (no TurboModule/Fabric)

## Testing Practices

### Test File Organization

Co-locate tests with implementation:

```
src/instrumentations/errors/
├── index.ts
├── instrumentation.test.ts
├── stackTraceParser.ts
└── stackTraceParser.test.ts
```

### Common Test Patterns

**Testing instrumentations:**

```typescript
describe('MyInstrumentation', () => {
  let transport: MockTransport;

  beforeEach(() => {
    transport = new MockTransport();
    initializeFaro(
      mockConfig({
        transports: [transport],
        instrumentations: [new MyInstrumentation()],
      })
    );
  });

  it('should capture event', () => {
    // Trigger behavior
    triggerEvent();

    // Assert telemetry sent
    expect(transport.items).toHaveLength(1);
    expect(transport.items[0].payload.name).toBe('expected_event');
  });
});
```

**Testing React components:**

```typescript
import { render, fireEvent } from '@testing-library/react-native';

it('should track user action', () => {
  const mockPushEvent = jest.fn();
  faro.api.pushEvent = mockPushEvent;

  const { getByText } = render(<MyComponent />);
  fireEvent.press(getByText('Button'));

  expect(mockPushEvent).toHaveBeenCalledWith('action_name', expect.any(Object));
});
```

**Testing time-based behavior:**

```typescript
it('should timeout after delay', () => {
  jest.useFakeTimers();

  // Trigger behavior
  startTimer();

  // Advance time
  jest.advanceTimersByTime(5000);

  // Assert
  expect(timeoutOccurred()).toBe(true);

  jest.useRealTimers();
});
```

### Test Utilities

Use `@grafana/faro-test-utils` for mocks:

- `mockConfig()` - Creates test Faro config
- `MockTransport` - Captures telemetry items
- `mockInternalLogger` - Mock logger

## React Navigation Integration

Two integration approaches:

**1. Hook (Recommended):**

```typescript
import { useFaroNavigation } from '@grafana/faro-react-native';

function App() {
  const navigationRef = useNavigationContainerRef();
  useFaroNavigation(navigationRef);
  return <NavigationContainer ref={navigationRef}>...</NavigationContainer>;
}
```

**2. Manual:**

```typescript
import { onNavigationStateChange } from '@grafana/faro-react-native';

<NavigationContainer onStateChange={onNavigationStateChange}>
```

**Integration works by:**

1. Listening to navigation state changes
2. Extracting current route name
3. Calling `ViewInstrumentation.setView(screenName)`
4. Emitting navigation event with route params

## Code Style

### Defensive Programming

Always check for null/undefined - never use `!`:

```typescript
// ❌ Bad
const value = object.property!.nested!;

// ✅ Good
if (object?.property?.nested) {
  const value = object.property.nested;
}
```

### Error Handling

Instrumentations must never throw - catch and log internally:

```typescript
try {
  // risky operation
} catch (error) {
  this.logDebug('Operation failed', { error });
  // Continue gracefully
}
```

### Performance Considerations

- Coalesce high-frequency native writes while keeping runtime state current
- Batch telemetry items when possible
- Avoid synchronous heavy operations in hot paths
- Clean up listeners and timers in an idempotent `unpatch()`, and call it from
  `destroy()`

## Common Maintenance Tasks

### Adding a New Instrumentation

1. Create directory: `src/instrumentations/my-feature/`
2. Implement class extending `BaseInstrumentation`
3. Add tests co-located with implementation
4. Export from `src/index.ts`
5. Add to `getRNInstrumentations()` if it should be included by default
6. Document in main README.md
7. Implement `destroy()` as the Faro lifecycle bridge to `unpatch()`

### Updating @grafana/faro-core

**Be very careful** - `@grafana/faro-core` is declared with a caret range. Check
both `package.json` and the lockfile before relying on lifecycle behavior:

1. Check changelog for breaking changes
2. Update version in package.json
3. Run full test suite: `yarn quality:test`
4. Test demo app on both iOS and Android
5. Update any types that changed
6. Document migration if breaking changes

### Debugging Native Modules

**iOS:**

```bash
# Enable native logging
cd demo
npx react-native log-ios

# Clean build
cd ios
rm -rf Pods Podfile.lock
pod install
cd ..
yarn ios
```

**Android:**

```bash
# View native logs
npx react-native log-android

# Currently blocked by workspace gradle issues
# Native code is complete and ready
```

## API Stability Guarantees

Public APIs (exported from `src/index.ts`) follow semver:

- Breaking changes require major version bump
- New features require minor version bump
- Bug fixes require patch version bump

Internal APIs (not exported) can change without version bump.
