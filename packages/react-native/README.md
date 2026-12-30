# @grafana/faro-react-native

Grafana Faro React Native SDK - Real User Monitoring for React Native applications.

## Installation

```bash
npm install @grafana/faro-react-native
# or
yarn add @grafana/faro-react-native
```

### iOS: Xcode 27

Xcode 27 rejects pod targets with an iOS deployment target below 15.0. The SDK depends on PLCrashReporter, which declares iOS 12.0, so the build fails with an error like this one:

```text
The iOS Simulator deployment target 'IPHONEOS_DEPLOYMENT_TARGET' is set to 12.0, but the range of supported deployment target versions is 15.0 to 27.0.x. (in target 'PLCrashReporter-PLCrashReporter' from project 'Pods')
```

To fix it, add this to the `post_install` block in `ios/Podfile`, after `react_native_post_install`. It raises pod targets to at least 15.0, or to your React Native minimum if that is higher. Then run `pod install`.

```ruby
minimum_ios = Gem::Version.new('15.0')
if respond_to?(:min_ios_version_supported, true)
  minimum_ios = [minimum_ios, Gem::Version.new(min_ios_version_supported)].max
end
installer.pods_project.targets.each do |target|
  target.build_configurations.each do |build_config|
    deployment_target = build_config.build_settings['IPHONEOS_DEPLOYMENT_TARGET']
    if deployment_target && Gem::Version.new(deployment_target) < minimum_ios
      build_config.build_settings['IPHONEOS_DEPLOYMENT_TARGET'] = minimum_ios.to_s
    end
  end
end
```

If your React Native version targets iOS below 15.0, also set your app target's iOS Deployment Target to 15.0 in Xcode.

### PerformanceObserver changes

When the SDK loads, it patches the global `PerformanceObserver` to avoid native React Native crashes. The patch applies to every library in the app, not only Faro:

- **iOS:** `PerformanceObserver` is a no-op. Observer callbacks never run.
- **Android on React Native 0.83.0-0.83.4, 0.84.x and 0.85.0-0.85.2:** `'resource'` entries are never observed, because these versions can crash with heap corruption in `NativePerformance::takeRecords` while observing them. Other entry types (`mark`, `measure`, `event`, `longtask`) work as usual. React Native 0.83.5, 0.85.3 and 0.86+ fix the crash and keep the original `PerformanceObserver`.

The patch applies when the app first loads `@grafana/faro-react-native`. With Metro's inline requires (the default in release builds), that is the first use of a Faro export, usually `initializeFaro`. Initialize Faro at app startup, before other code creates resource observers.

## Quick Start

```tsx
import { initializeFaro } from '@grafana/faro-react-native';

// Initialize Faro in your app entry point (e.g., App.tsx or index.js)
initializeFaro({
  // Required
  app: {
    name: 'your-app-name',
    version: '1.0.0',
    environment: 'production', // optional
  },
  url: 'https://faro-collector-prod-YOUR-REGION.grafana.net/collect/YOUR_TOKEN_HERE', // required when fetch transport enabled

  // Transports - optional
  apiKey: 'your-api-key',
  enableTransports: {
    fetch: true, // default
    offline: false, // optional, caches telemetry while offline and sends it when back online
    console: false, // optional, logs to Metro for debugging
  },
  transports: [], // optional, extra transports

  // Instrumentation flags - optional
  enableConsoleCapture: true,
  enableErrorReporting: true,
  enableUserActions: true,
  enableCrashReporting: false,
  anrTracking: false, // optional, Android only
  anrOptions: {}, // optional
  cpuUsageVitals: true,
  memoryUsageVitals: true,
  refreshRateVitals: false,
  fetchVitalsInterval: 30000, // optional, ms
  frameMonitoringOptions: {}, // optional, when refreshRateVitals true
  enableTracing: false, // optional, requires @grafana/faro-react-native-tracing
  tracingOptions: {
    instrumentationOptions: {
      // Traces fetch() by default. Enable this for axios/direct XHR apps.
      enableXhrInstrumentation: false,
    },
  }, // optional

  // Instrumentation options - optional
  consoleCaptureOptions: {},
  userActionsOptions: {},
  ignoreUrls: [],

  // Batching - optional, off by default. See "Batching" below.
  batching: { enabled: true, sendTimeout: 2000, itemLimit: 200 },

  // Session - optional
  sessionTracking: {
    enabled: true,
    persistent: true,
    maxSessionPersistenceTime: 15 * 60 * 1000,
    // Optional: sampling: new SamplingRate(0.1) or new SamplingFunction((ctx) => ...)
    // Omit sampling to record all sessions (default).
    // generateSessionId, onSessionChange, session.attributes - optional
  },

  // faro-core - optional
  dedupe: true,
  metas: [],
  instrumentations: [], // extra instrumentations (built-ins from flags above)
  // ignoreErrors, beforeSend, preserveOriginalError, internalLoggerLevel, parseStacktrace - optional
});
```

## Error symbolication

This section ties together **SDK configuration**, **release builds**, **uploaded source maps**, and **errors/crashes** so stacks from Hermes release binaries show up as your real source files in Grafana.

### What you configure in the app

1. **`initializeFaro({ app: { name: '…' }, … })`** — `app.name` must match **`appName`** in [@grafana/faro-metro-plugin](https://www.npmjs.com/package/@grafana/faro-metro-plugin) (`metro.config.js`).
2. **`releaseBundleFilename`** (e.g. `index.android.bundle` or `main.jsbundle`) — must match the **bundle basename** your composed source map uses in its top-level **`file`** field (same as Metro’s `sourceMapFile` when you override it). This keeps stack **filenames** aligned with the map the backend will look up.
3. **Metro** — wrap config with **`withFaroConfig`** so the release bundle gets the Faro preamble and the right map shape for Hermes.

See [Android release upload](#error-symbolication-android-release-upload) and [iOS release upload](#error-symbolication-ios-release-upload) below.

You do **not** set `app.bundleId` in `initializeFaro` for this flow.

### What happens when you ship a new release

For **Android** and **iOS** release builds, the native pipeline (Metro → Hermes → **`compose-source-maps.js`**) produces a single **composed** `.map` file for that binary. **`@grafana/faro-react-native`** autolinking runs **`faro-upload-source-map`** (→ **`faro-cli metro upload`**) after that file exists, as long as you provide **`FARO_BUNDLE_ID`** and the **`FARO_SOURCEMAP_*`** variables (see [Android](#error-symbolication-android-release-upload) / [iOS](#error-symbolication-ios-release-upload) below). The map is stored in Grafana’s source map API **keyed by that bundle id**.

The Metro preamble, baked in at bundle time, sets a global like **`globalThis['__faroBundleId_<appName>']`** to the same **`FARO_BUNDLE_ID`** value so runtime telemetry can reference the correct map record.

### What happens at runtime (errors and crashes)

When the app starts, **`@grafana/faro-core`** runs **`getBundleId(app.name)`** during meta registration. That helper reads the preamble global above (see [getBundleId](https://github.com/grafana/faro-web-sdk/blob/main/packages/core/src/utils/sourceMaps.ts) in **`@grafana/faro-core`**) and sets **`meta.app.bundleId`** on outgoing Faro payloads. You get a stable link between “`this app binary`” and “`this uploaded map`” without hard-coding the id in JS.

When the SDK reports an error or crash, it parses the stack into **structured frames** (`filename`, `lineno`, `colno`, …). Those values describe positions **in the shipped JS bundle / Hermes stack space** (and filenames normalized to match the map, e.g. stripping `address at …` prefixes so **`frame.filename`** matches the map’s **`file`** field). The SDK **does not** load the `.map` on the device and **does not** rewrite frames to `src/**/*.tsx` paths inside the payload sent to the collector.

### How those frames connect to your real source files

**In Grafana (Frontend Observability)**, the ingest stack resolves frames using the **composed** source map whose **`bundleId`** matches **`meta.app.bundleId`**. That step turns bundle-relative **line/column** (and the bundle **`file`** name) into human-readable paths such as **`src/...tsx`** in the UI. If **`meta.app.bundleId`** is missing or wrong, or the wrong map was uploaded, symbolication will not line up with this build.

So end-to-end: **same bundle id** in the binary preamble, in **`meta.app.bundleId`**, and in the source map upload → **correct map lookup** → **readable stacks**.

---

### Error symbolication: Android release upload

Hermes release builds produce the composed map at:

`app/build/generated/sourcemaps/react/release/index.android.bundle.map`

This package’s **`android/build.gradle`** registers **`faroUploadComposedSourceMapAndroidRelease`** on your **`:app`** project and finalizes **`bundleReleaseJsAndAssets`** / **`createBundleReleaseJsAndAssets`**.

**Setup:**

1. `npm install @grafana/faro-react-native @grafana/faro-metro-plugin`
2. Wrap **`metro.config.js`** with `withFaroConfig({...}, faroOpts)` (see the metro plugin README).
3. Export **`FARO_BUNDLE_ID`** and **`FARO_SOURCEMAP_*`** (`FARO_SOURCEMAP_ENDPOINT`, `FARO_SOURCEMAP_APP_ID`, `FARO_SOURCEMAP_STACK_ID`, `FARO_SOURCEMAP_API_KEY`) before release builds.
4. `yarn android --mode=release` (or `installRelease` / `assembleRelease` / `bundleRelease`).

**No `android/app/build.gradle` edits** are required. The task runs **`node_modules/@grafana/faro-metro-plugin/bin/faro-upload-source-map.js`**. Use **`FARO_SKIP_SOURCEMAP_UPLOAD=1`** to skip upload when iterating offline.

### Error symbolication: iOS release upload

**`pod install`** adds **`[Faro] Upload composed source map (Release)`** (from **`react-native.config.js`**). On **Release**, it runs **`ios/faro-upload-composed-source-map.sh`**, which invokes the same shim after the composed **`main.jsbundle.map`** exists.

**Setup:**

1. Same installs and **`metro.config.js`** as Android.
2. Ensure **`SOURCEMAP_FILE`** is set when **`react-native-xcode.sh`** runs (Release). React Native has **no default**; without it, **`main.jsbundle.map`** is not written. Prefer **`ios/.xcode.env`** or **`ios/.xcode.env.local`** (sourced before bundling):

   ```sh
   export SOURCEMAP_FILE="${DERIVED_FILE_DIR}/main.jsbundle.map"
   ```

   **`DERIVED_FILE_DIR`** is set by Xcode for the bundle phase. Alternatively, set the same value as a **User-Defined** build setting on the app target (`SOURCEMAP_FILE = $(DERIVED_FILE_DIR)/main.jsbundle.map`). Exporting **`SOURCEMAP_FILE`** only in an outer shell before `yarn ios` is unreliable because **`${DERIVED_FILE_DIR}`** is not your shell’s variable.

3. Export the same **`FARO_*`** variables for the Release build environment.

**Debug** skips upload. **`FARO_SKIP_SOURCEMAP_UPLOAD=1`** skips on Release when needed.

**Manual / CI:** run **`faro-cli metro upload`** with **`--map`** pointing at the **composed** map and the same flags.

## Features

### Core Instrumentations

**Always enabled:**

- **Session Instrumentation** - Tracks user sessions
- **View Instrumentation** - Tracks screen/route changes
- **App State Instrumentation** - Tracks when app goes to background/foreground
- **Performance Instrumentation** - Monitors CPU usage, memory usage, and app startup time using native OS APIs
- **Startup Instrumentation** - Automatically tracks app startup duration from process start
- **HTTP Instrumentation** - Tracks `fetch()` requests and correlates them with user actions
- **XHR Instrumentation** - Tracks `XMLHttpRequest` calls when tracing is disabled; with `enableTracing: true`, enable XHR tracing via `tracingOptions.instrumentationOptions.enableXhrInstrumentation`

**Enabled by default** (opt-out via config):

- **Console Instrumentation** - Captures console logs, warnings, and errors — `enableConsoleCapture` (default: true)
- **Errors Instrumentation** - Captures unhandled errors and promise rejections — `enableErrorReporting` (default: true)
- **User Actions Instrumentation** - Tracks user interactions with components — `enableUserActions` (default: true)

**Disabled by default** (opt-in via config):

- **Frame Monitoring Instrumentation** - Monitors slow and frozen frames — `refreshRateVitals` (default: false)
- **ANR Instrumentation** - Detects Application Not Responding (Android only) — `anrTracking` (default: false)
- **Crash Reporting Instrumentation** - Captures native crashes — `enableCrashReporting` (default: false)
- **Tracing Instrumentation** - OpenTelemetry distributed tracing (requires `@grafana/faro-react-native-tracing`) — `enableTracing` (default: false)

On iOS and Android 11 or newer, recovered native crashes are reported on the next launch with the session ID
and timestamp from the process that crashed. Failed deliveries remain pending for a later launch; Android
retries reports for up to seven days, while PLCrashReporter keeps one pending iOS report. The newly started
session continues to identify live telemetry. If the original session context is unavailable, the recovered
crash is skipped rather than assigned to the newly started session.

### React Integration

- **Error Boundary** - Catch and report React component errors with `FaroErrorBoundary`

### Tracking User Actions

The SDK provides intelligent user action tracking with:

- **Intelligent Duration Tracking**: Automatically determines when actions complete
- **HTTP Request Correlation**: Tracks HTTP requests triggered by user actions
- **Automatic Lifecycle Management**: No manual `end()` calls needed with HOC
- **Halt State**: Waits for pending async operations before ending actions

#### 1. Using the HOC (Higher-Order Component) - Recommended

Wrap your touchable components with `withFaroUserAction` for automatic tracking. Create one HOC per action (as in the [demo app](../../demo)):

```tsx
import { TouchableOpacity, Text } from 'react-native';
import { withFaroUserAction } from '@grafana/faro-react-native';

// Create tracked components at module level (one per action name)
const SubmitButton = withFaroUserAction(TouchableOpacity, 'submit_form');
const LoadDataButton = withFaroUserAction(TouchableOpacity, 'load_data');

function MyForm() {
  return (
    <SubmitButton onPress={handleSubmit}>
      <Text>Submit</Text>
    </SubmitButton>
  );
}

function DataLoader() {
  return (
    <LoadDataButton onPress={handleLoadData}>
      <Text>Load Data</Text>
    </LoadDataButton>
  );
}
```

**Automatic Features:**

- User action starts on press
- HTTP requests triggered by the action are automatically correlated
- Action ends ~100ms after the last activity (HTTP request completion)
- If HTTP requests are pending, enters "halt" state and waits up to 10 seconds
- No manual `end()` call required!

You can override the action name and add context per instance with `faroActionName` and `faroContext`:

```tsx
<SubmitButton
  onPress={handleSubmit}
  faroActionName="custom_action_name"
  faroContext={{ formType: 'contact', userId: '123' }}
>
  <Text>Submit</Text>
</SubmitButton>
```

**Example with HTTP** (matches demo's FetchButton pattern):

```tsx
const FetchButton = withFaroUserAction(TouchableOpacity, 'tap_with_http_request');

function DataLoader() {
  const handleLoad = async () => {
    // HTTP request correlated with the action; action waits for it before ending
    const response = await fetch('https://api.example.com/data');
    const data = await response.json();
    setData(data);
  };

  return (
    <FetchButton onPress={handleLoad}>
      <Text>Load Data</Text>
    </FetchButton>
  );
}
```

#### 2. Using Manual Tracking

For workflows where you need explicit control. The action auto-ends after ~100ms if no HTTP requests are pending; call `action?.end()` when done for accurate duration with async work.

**Simple (fire-and-forget)** — matches [demo](../../demo) pattern:

```tsx
import { trackUserAction } from '@grafana/faro-react-native';

function handleManualAction() {
  trackUserAction('manual_user_action_demo', {
    source: 'my_screen',
    count: '1',
  });
  // Controller auto-ends after ~100ms
}
```

**Complex (async work)** — call `end()` when done:

```tsx
async function handleComplexAction() {
  const action = trackUserAction('complex_workflow', {
    step: '1',
    userId: '123',
  });

  await performSomeWork();

  // End when done for accurate duration (otherwise auto-ends ~100ms after start)
  action?.end();
}
```

#### How Intelligent Duration Tracking Works

1. **User Action Starts**: When button is pressed or `trackUserAction()` is called
2. **Monitor Activity**: Tracks HTTP requests started during the action
3. **Detect Completion**:
   - If no HTTP requests: Ends after ~100ms
   - If HTTP requests pending: Enters "halt" state
4. **Wait for HTTP**: Action stays in halt state until all HTTP requests complete
5. **Auto-End**: Once all activity stops, action automatically ends
6. **Timeout**: If pending operations take too long (>10s), action forcibly ends

**Benefits:**

- Accurate action duration including async operations
- Correlate errors/events with the user action that triggered them
- Better understanding of user flows and performance
- No need to manually manage action lifecycle

### User Identification

Associate telemetry data with specific users:

```tsx
import { faro } from '@grafana/faro-react-native';

faro.api.setUser({
  id: 'user-123',
  username: 'john_doe',
  email: 'john@example.com',
  attributes: {
    plan: 'premium',
    signupDate: '2024-01-01',
  },
});
```

### Custom Events

Track custom business events:

```tsx
import { faro } from '@grafana/faro-react-native';

faro.api.pushEvent('purchase_completed', {
  productId: 'abc123',
  amount: '99.99',
  currency: 'USD',
});
```

### Logging

Send log messages with different severity levels using the `LogLevel` enum:

```tsx
import { faro, LogLevel } from '@grafana/faro-react-native';

// Default level (LogLevel.LOG) when no level is specified
faro.api.pushLog(['Application started']);

// Explicit log levels
faro.api.pushLog(['User signed in'], { level: LogLevel.INFO });
faro.api.pushLog(['Cache hit ratio: 0.95'], { level: LogLevel.DEBUG });
faro.api.pushLog(['Retrying request, attempt 3'], { level: LogLevel.WARN });
faro.api.pushLog(['Payment processing failed'], { level: LogLevel.ERROR });
faro.api.pushLog(['Entering auth flow'], { level: LogLevel.TRACE });
```

**Available log levels** (from `LogLevel` enum):

| Level            | Description                                        |
| ---------------- | -------------------------------------------------- |
| `LogLevel.TRACE` | Fine-grained diagnostic information                |
| `LogLevel.DEBUG` | Detailed information useful during development     |
| `LogLevel.INFO`  | General informational messages                     |
| `LogLevel.LOG`   | Standard log messages (default when omitted)       |
| `LogLevel.WARN`  | Potentially harmful situations                     |
| `LogLevel.ERROR` | Error events that might still allow the app to run |

You can also attach additional context to log messages:

```tsx
faro.api.pushLog(['Order placed'], {
  level: LogLevel.INFO,
  context: {
    orderId: 'order-456',
    userId: 'user-123',
  },
});
```

### Performance Measurements

Track performance metrics:

```tsx
import { faro } from '@grafana/faro-react-native';

const startTime = Date.now();
await performHeavyOperation();
const duration = Date.now() - startTime;

faro.api.pushMeasurement({
  type: 'heavy_operation',
  values: {
    duration,
  },
});
```

### Manual Error Tracking

Report errors manually:

```tsx
import { faro } from '@grafana/faro-react-native';

try {
  await riskyOperation();
} catch (error) {
  faro.api.pushError(error, {
    context: {
      operation: 'riskyOperation',
      userId: '123',
    },
  });
}
```

### React Error Boundary

Catch and report React component errors automatically with Faro's Error Boundary:

#### Using the Component

```tsx
import { FaroErrorBoundary } from '@grafana/faro-react-native';
import { Text, View } from 'react-native';

function App() {
  return (
    <FaroErrorBoundary fallback={<Text>Something went wrong</Text>}>
      <YourApp />
    </FaroErrorBoundary>
  );
}
```

#### Using the HOC

```tsx
import { withFaroErrorBoundary } from '@grafana/faro-react-native';
import { Text } from 'react-native';

const MyComponent = () => <Text>Hello</Text>;

export default withFaroErrorBoundary(MyComponent, {
  fallback: <Text>Error occurred</Text>,
});
```

#### Advanced Configuration

```tsx
import { FaroErrorBoundary } from '@grafana/faro-react-native';

function App() {
  return (
    <FaroErrorBoundary
      // Static fallback UI
      fallback={<ErrorScreen />}
      // OR: Dynamic fallback with error details and reset function
      fallback={(error, resetError) => (
        <View>
          <Text>Error: {error.message}</Text>
          <Button title="Try Again" onPress={resetError} />
        </View>
      )}
      // Modify error before it's sent to Faro
      beforeCapture={(error) => {
        console.log('About to capture:', error);
      }}
      // React to errors
      onError={(error) => {
        console.error('Error caught:', error);
      }}
      // Lifecycle hooks
      onMount={() => console.log('Error boundary mounted')}
      onUnmount={(error) => console.log('Unmounting, had error:', error)}
      onReset={(error) => console.log('Resetting from error:', error)}
      // Pass additional options to faro.api.pushError
      pushErrorOptions={{
        context: {
          screen: 'HomeScreen',
        },
      }}
    >
      <YourApp />
    </FaroErrorBoundary>
  );
}
```

**Error Boundary Props:**

| Prop               | Type                                             | Description                                                              |
| ------------------ | ------------------------------------------------ | ------------------------------------------------------------------------ |
| `fallback`         | `ReactElement \| (error, reset) => ReactElement` | UI to show when an error occurs. Can be static or a render function.     |
| `beforeCapture`    | `(error: Error) => void`                         | Called before error is sent to Faro. Use to modify or inspect the error. |
| `onError`          | `(error: Error) => void`                         | Called after error is caught. Use for logging or analytics.              |
| `onMount`          | `() => void`                                     | Called when error boundary mounts.                                       |
| `onReset`          | `(error: Error \| null) => void`                 | Called when error boundary is reset (via `resetError` function).         |
| `onUnmount`        | `(error: Error \| null) => void`                 | Called when error boundary unmounts. Receives error if one was caught.   |
| `pushErrorOptions` | `PushErrorOptions`                               | Additional options passed to `faro.api.pushError()`.                     |
| `children`         | `ReactNode \| () => ReactNode`                   | Component(s) to wrap with error boundary.                                |

**Features:**

- ✅ **Automatic Error Reporting**: Errors are automatically sent to Faro
- ✅ **Component Stack Traces**: Includes React component stack in error reports
- ✅ **Custom Fallback UI**: Show user-friendly error messages
- ✅ **Error Reset**: Programmatically recover from errors
- ✅ **Lifecycle Hooks**: React to error boundary lifecycle events
- ✅ **Flexible Configuration**: Static or dynamic fallback, custom error handling

**Best Practices:**

1. **Wrap your entire app** for global error catching:

   ```tsx
   <FaroErrorBoundary fallback={<GlobalErrorScreen />}>
     <App />
   </FaroErrorBoundary>
   ```

2. **Wrap critical sections** for granular error handling:

   ```tsx
   <FaroErrorBoundary fallback={<CheckoutError />}>
     <CheckoutFlow />
   </FaroErrorBoundary>
   ```

3. **Use dynamic fallback** for better UX:

   ```tsx
   fallback={(error, resetError) => (
     <ErrorView error={error} onRetry={resetError} />
   )}
   ```

4. **Combine with ErrorsInstrumentation** for comprehensive error tracking:
   - Error Boundary catches React component errors
   - ErrorsInstrumentation catches unhandled errors and promise rejections

## Configuration

### Instrumentation Flags

Instrumentations are controlled by flags in `ReactNativeConfig`. Pass these to `initializeFaro()`:

```tsx
// Key instrumentation flags (all in ReactNativeConfig)
enableErrorReporting?: boolean;     // default: true
enableConsoleCapture?: boolean;     // default: true
enableUserActions?: boolean;        // default: true
enableCrashReporting?: boolean;     // default: false
anrTracking?: boolean;              // default: false (Android only)
cpuUsageVitals?: boolean;           // default: true
memoryUsageVitals?: boolean;        // default: true
refreshRateVitals?: boolean;        // default: false
```

### Console Instrumentation Configuration

The console instrumentation can be configured with advanced options:

```tsx
import { initializeFaro, LogLevel } from '@grafana/faro-react-native';

initializeFaro({
  url: 'https://your-faro-collector-url',
  app: {
    name: 'my-app',
    version: '1.0.0',
  },
  consoleCaptureOptions: {
    // Configure which log levels to capture
    // By default: [LogLevel.DEBUG, LogLevel.TRACE, LogLevel.LOG] are disabled
    disabledLevels: [LogLevel.DEBUG, LogLevel.TRACE],

    // Treat console.error as log instead of error (default: false)
    consoleErrorAsLog: false,

    // Enable advanced error serialization for better error details (default: false)
    // When enabled, payloads may become larger but include more error context
    serializeErrors: true,

    // Optional: Custom error serializer function
    errorSerializer: (args) => {
      return args
        .map((arg) => {
          if (typeof arg === 'object') {
            return JSON.stringify(arg, null, 2); // Pretty print objects
          }
          return String(arg);
        })
        .join(' ');
    },
  },
});
```

**Console Instrumentation Features:**

- **Configurable Log Levels**: Choose which console methods to capture (log, info, warn, error, debug, trace)
- **Smart Object Serialization**: Automatically converts objects to JSON strings instead of `[object Object]`
- **Advanced Error Serialization**: Extract detailed error information including:
  - Error message and type
  - Stack frames with file, function, line, and column information
  - Better handling of Error objects in console.error
- **Flexible Error Handling**: Choose to send console.error as:
  - Errors (default): Appears in error tracking views
  - Logs: Appears in log views with error context
- **Custom Serializers**: Provide your own logic for converting console arguments to strings
- **Unpatch Support**: Clean up console patching when needed

**Example Use Cases:**

```tsx
// Capture all console levels including debug
initializeFaro({
  url: 'https://your-faro-collector-url',
  app: { name: 'my-app', version: '1.0.0' },
  enableConsoleCapture: true,
  consoleCaptureOptions: {
    disabledLevels: [], // Capture everything
  },
});

// Send console.error as logs instead of errors
initializeFaro({
  // ...
  consoleCaptureOptions: {
    consoleErrorAsLog: true,
  },
});

// Enable detailed error serialization
initializeFaro({
  // ...
  consoleCaptureOptions: {
    serializeErrors: true, // Extract stack frames and error details
  },
});
```

### Errors Instrumentation Configuration

The errors instrumentation now includes enhanced features for React Native error tracking:

```tsx
import { initializeFaro, ErrorsInstrumentation } from '@grafana/faro-react-native';

initializeFaro({
  url: 'https://your-faro-collector-url',
  app: {
    name: 'my-app',
    version: '1.0.0',
  },
  instrumentations: [
    new ErrorsInstrumentation({
      // Ignore specific errors by message pattern
      ignoreErrors: [/network timeout/i, /cancelled/i, /aborted/i],

      // Enable error deduplication (default: true)
      // Prevents sending the same error multiple times within a time window
      enableDeduplication: true,

      // Deduplication time window in milliseconds (default: 5000)
      // Errors with same message/stack within this window are considered duplicates
      deduplicationWindow: 5000,

      // Maximum number of errors to track for deduplication (default: 50)
      maxDeduplicationEntries: 50,
    }),
  ],
});
```

**Enhanced Errors Instrumentation Features:**

- **React Native Stack Trace Parsing**: Automatically parses React Native stack traces into structured stack frames
  - Supports multiple formats: Dev mode, Release/minified, Metro bundler, Native calls
  - Extracts function name, filename, line number, and column number
  - Handles platform-specific stack trace formats (iOS/Android)

- **Platform Context**: Automatically includes platform information with every error:
  - Platform OS (ios/android)
  - Platform version
  - JavaScript engine (Hermes detection)

- **Error Deduplication**: Prevents duplicate error reports
  - Tracks errors by message and stack trace
  - Configurable time window (default: 5 seconds)
  - Memory-efficient with configurable maximum entries

- **Error Filtering**: Ignore specific errors using regex patterns
  - Filter by error message
  - Useful for ignoring known non-critical errors
  - Reduces noise in error tracking

- **Automatic Error Capture**:
  - Unhandled JavaScript errors (via ErrorUtils)
  - Unhandled promise rejections
  - Preserves original error handlers

**Example - Different Stack Trace Formats Handled:**

```
// Dev mode: at functionName (file.js:123:45)
// Release: functionName@123:456
// Native: at functionName (native)
// Metro: at Object.functionName (/path/to/file.js:123:456)
```

All formats are automatically parsed and converted to structured stack frames sent to Grafana Cloud.

**Example - Platform Context Included:**

Every error report includes:

```tsx
{
  platform: "ios",           // or "android"
  platformVersion: "17.0",   // iOS/Android version
  isHermes: "true"          // JavaScript engine
}
```

**Use Cases:**

```tsx
// Ignore network-related errors
new ErrorsInstrumentation({
  ignoreErrors: [/network/i, /fetch failed/i],
});

// Increase deduplication window for high-frequency errors
new ErrorsInstrumentation({
  deduplicationWindow: 10000, // 10 seconds
});

// Disable deduplication for debugging
new ErrorsInstrumentation({
  enableDeduplication: false,
});
```

### Custom Configuration

```tsx
import { initializeFaro } from '@grafana/faro-react-native';
import { ConsoleInstrumentation, ErrorsInstrumentation } from '@grafana/faro-react-native';

initializeFaro({
  url: 'https://your-faro-collector-url',
  app: {
    name: 'my-app',
    version: '1.0.0',
    environment: 'production',
  },
  instrumentations: [new ConsoleInstrumentation(), new ErrorsInstrumentation()],
  // Add custom metas
  metas: [
    // Your custom meta implementations
  ],
});
```

### Batching

Batching is off by default: the SDK sends each signal (log, event, measurement, error) in its own request as soon as it is captured. Turn batching on to queue signals and send them together in fewer requests.

```tsx
initializeFaro({
  url: 'https://faro-collector-prod-YOUR-REGION.grafana.net/collect/YOUR_TOKEN_HERE',
  app: { name: 'my-app', version: '1.0.0' },
  batching: {
    enabled: true,
    sendTimeout: 2000, // send the queue every 2 seconds
    itemLimit: 200, // or as soon as 200 signals are queued
  },
});
```

| Option        | Default | Description                                                        |
| ------------- | ------- | ------------------------------------------------------------------ |
| `enabled`     | `false` | Queue signals instead of sending them one by one.                  |
| `sendTimeout` | `250`   | How often, in milliseconds, the queue is sent. `0` turns this off. |
| `itemLimit`   | `50`    | Send the queue early when it reaches this many signals.            |

Good to know:

- The queue is sent when either `sendTimeout` or `itemLimit` is reached, whichever comes first.
- Each request carries one set of app, user, and screen details. If these change while signals are queued (for example, the user moves to another screen), the queue is sent as several requests. The same applies when `beforeSend` changes these details for some signals only. Those requests go out one after another, so a `beforeSend` that gives every signal different details turns one send into many sequential requests and takes longer to deliver. The SDK keeps a limited number of requests pending, so if requests are slow and many sends overlap, signals that don't fit are dropped.
- Queued signals keep the session they were captured in, even if `startNewSession()` runs before they are sent.
- `beforeSend` runs when the queue is sent. With the console transport also enabled, it runs a second time for the console copy, so keep `beforeSend` free of side effects (for example, don't count or deduplicate signals in it).
- Traces are batched by [`@grafana/faro-react-native-tracing`](../react-native-tracing/README.md) first, then pass through `batching` like other signals.
- Moving to the background sends the `device.app.lifecycle` `background` event right away, but not the rest of the queue. Queued signals are lost if the OS stops the app before the next send, so avoid very long `sendTimeout` values.
- Fatal JavaScript errors skip the queue and are sent right away, because the app may exit right after. An open user action can still hold a fatal error until the action ends, and delivery before the app exits is best effort. Other signals still queued when the app stops are lost.

### Session Configuration

Session persistence is enabled by default. The SDK does not bundle storage, so
apps using the default configuration must install the optional
`react-native-mmkv` peer dependency:

```bash
yarn add react-native-mmkv
```

Rebuild the native projects after installing or upgrading the SDK. A JavaScript-only
or OTA update cannot add the native process-coordination methods; when they are
unavailable, Faro uses an in-memory session rather than risking concurrent writes.
Apps using `persistent: false` use in-memory sessions and do not need MMKV.

Use `maxSessionPersistenceTime` to control the inactivity and cold-start linking window. A session's
maximum lifetime is fixed at four hours.

The inactivity window is refreshed only by meaningful activity:

| Activity source                                                           | Activity category |
| ------------------------------------------------------------------------- | ----------------- |
| Navigation and view changes                                               | Meaningful        |
| Return to the foreground (`device.app.lifecycle` with `foreground`)       | Meaningful        |
| Telemetry linked to a tracked user action                                 | Meaningful        |
| React Native touch starts inside `FaroSessionActivityBoundary`            | Meaningful        |
| Explicit `notifySessionActivity()` calls                                  | Meaningful        |
| Other app lifecycle events                                                | Passive           |
| Unmarked events, logs, errors, measurements, and traces                   | Passive           |
| Unmarked HTTP and XHR requests                                            | Passive           |
| Unmarked session, startup, ANR, frame, console, and performance telemetry | Passive           |

Passive telemetry still checks whether the session has expired, but it does not
keep the session alive. To refresh inactivity for ordinary touches without
emitting user-action telemetry, wrap the application once with
`FaroSessionActivityBoundary`:

```tsx
import { FaroSessionActivityBoundary } from '@grafana/faro-react-native';

export function App() {
  return (
    <FaroSessionActivityBoundary>
      <AppNavigator />
    </FaroSessionActivityBoundary>
  );
}
```

The boundary observes touch-start responder negotiation from descendants
without becoming the responder. This covers standard React Native presses,
scrolling, dragging, and touches that focus inputs on Android and iOS.
Continued keyboard input after focus is not another touch. Interactions
rendered outside the boundary's React Native responder tree, or native and
accessibility interactions that do not produce a React Native touch event, are
also not observed. Call `notifySessionActivity()` from those paths. The
boundary renders a `flex: 1` view for root usage; pass `style` to override its
layout when wrapping a subtree. Use `withFaroUserAction` or `trackUserAction`
only when the interaction should also emit user-action telemetry and correlate
related work.

```tsx
import { initializeFaro, SamplingFunction, SamplingRate } from '@grafana/faro-react-native';

initializeFaro({
  url: 'https://your-faro-collector-url',
  app: {
    name: 'my-app',
    version: '1.0.0',
  },
  sessionTracking: {
    enabled: true, // default: true
    persistent: true, // default: true
    // Inactivity and cold-start linking window (ms):
    maxSessionPersistenceTime: 15 * 60 * 1000, // default: 15 min

    // Optional: session sampling (omit = all sessions recorded)
    // sampling: new SamplingRate(0.1), // 10% fixed
    // sampling: new SamplingFunction((context) =>
    //   context.meta.app?.environment === 'production' ? 0.1 : 1
    // ),

    // Optional: Custom session ID generator
    generateSessionId: () => 'custom-session-id',

    // Optional: Callback when session changes
    onSessionChange: (previousSession, newSession) => {
      console.log('Session changed:', previousSession?.id, '->', newSession?.id);
    },

    // Optional: Initial session attributes
    session: {
      attributes: {
        customAttribute: 'value',
      },
    },
  },
});
```

**Session Types:**

- **Persistent Sessions** (`persistent: true`, default): A versioned record is stored in MMKV. Every process start creates a new session and links the previous ID when the record is valid. The live session is never resumed across a process start.

- **Volatile Sessions** (`persistent: false`): Stored in memory only. Each app launch creates a new session.

The persisted record contains only the current and previous session IDs, start and last-activity timestamps, the sampling decision, and a schema version. Session attributes, device state, and overrides remain in memory. Records older than `maxSessionPersistenceTime` are discarded. Unversioned records from earlier SDK versions, corrupt records, and unsupported schema versions are removed and start an unlinked session.

Persistent storage is isolated by native process:

- On Android, the main process keeps the existing MMKV storage ID. A process declared with `android:process` uses a separate record based on its full process name.
- On iOS, the host app keeps the existing MMKV storage ID. Each extension uses a separate record based on its `Bundle.main.bundleIdentifier`. Each target that initializes Faro must include the Faro native module and MMKV. Extension persistence requires `react-native-mmkv` v3 or newer so Faro can enable MMKV's multi-process mode; older versions fall back to memory in extensions.
- Each process maintains its own previous-session link. The `process_name` session attribute identifies which process or extension produced the telemetry.

Only one React Native runtime at a time may write a native process's record. An overlapping runtime that has already fallen back remains in memory for its lifetime. After the owning runtime is invalidated, a newly created replacement runtime can claim persistence. The SDK also falls back to memory when native process identity is unavailable, MMKV cannot be initialized safely, or exclusive ownership cannot be established, and logs a warning rather than risking concurrent writes.

A single session shared across Android processes or between an iOS host app and extension is not supported. Configuring an App Group does not merge Faro session chains between a host app and its extensions because their record IDs remain distinct. If multiple host apps share the same App Group, they share Faro's fixed host record ID; only one of those apps may use `persistent: true`, and the others must use `persistent: false`. Shared sessions would require a multi-process-safe store and native writer coordination. Use `persistent: false` for runtimes where an independent persisted chain is not wanted.

**Sampling:** Set `sessionTracking.sampling` to a `SamplingRate` (fixed 0–1) or `SamplingFunction` (dynamic, receives `context.meta`). Omit `sampling` to record all sessions. The decision is made once per session.

**Defaults:** `persistent=true`, `maxSessionPersistenceTime=15min`. The maximum session lifetime is four hours.

**Session events:**

The SDK emits `session_start` when a new session is created, including each cold start and when session metadata changes to a new session ID.

**Starting a new linked session:**

Use `startNewSession()` after changing or clearing the current user at an
application-defined boundary. It immediately creates a new session, links the
previous session ID, restarts the lifetime, inactivity, and sampling windows,
and creates the normal `session_start` event. As with other telemetry, the event
is not exported when the new session is sampled out. Persistent sessions attempt
the synchronous MMKV write before the call returns; write failures are logged
and the new session remains active in memory.

```tsx
import { startNewSession } from '@grafana/faro-react-native';

function logout() {
  faro.api.resetUser();
  startNewSession();
}

function switchAccount(nextUserId: string) {
  faro.api.setUser({ id: nextUserId });
  startNewSession();
}
```

Any active user action is ended before the new session starts so its buffered telemetry
stays with the previous session. Calls made before Faro initializes, after
teardown, or while session tracking is disabled have no effect.

### Default Session Attributes

Every telemetry event automatically includes default session attributes with device and SDK information.

**Automatically Collected Attributes:**

| Attribute              | Description          | iOS Example      | Android Example       |
| ---------------------- | -------------------- | ---------------- | --------------------- |
| `react_native_version` | React Native version | `0.75.1`         | `0.75.1`              |
| `process_name`         | Process identity     | `com.acme.share` | `com.acme.app:sync`   |
| `device_os`            | Operating system     | `iOS`            | `Android`             |
| `device_os_version`    | OS version           | `17.0`           | `15`                  |
| `device_os_detail`     | Detailed OS info     | `iOS 17.0`       | `Android 15 (SDK 35)` |
| `device_manufacturer`  | Manufacturer         | `apple`          | `samsung`             |
| `device_model`         | Raw model identifier | `iPhone16,1`     | `SM-A155F`            |
| `device_model_name`    | Human-readable model | `iPhone 15 Pro`  | `SM-A155F`\*          |
| `device_brand`         | Device brand         | `Apple`          | `samsung`             |
| `device_is_physical`   | Physical or emulator | `true`           | `true`                |
| `device_id`            | Installation ID      | `uuid`           | `uuid`                |

\*Android does not provide a mapping from model codes to marketing names, so `device_model_name` equals `device_model`.
On iOS, `device_model_name` is omitted when `react-native-device-info` does not know the model identifier yet.

`device_id` is deprecated. Use `meta.app.installationId`, which holds the same value. The SDK still sends `device_id`.
It is not a device ID. It holds the installation ID, which the SDK keeps in AsyncStorage. A reinstall usually creates
a new ID. On Android, Auto Backup can restore the old ID when the app is reinstalled. A backup restore to a new device
can also keep the old ID.

The SDK version is not a session attribute. It is in `meta.sdk.version` (for example `1.4.1`). The `@grafana/faro-core`
version is in `meta.sdk.integrations`.

**How It Works:**

- Attributes are collected automatically during session initialization
- No manual configuration needed
- Uses existing `react-native-device-info` dependency
- Attributes are included with every telemetry event (logs, errors, measurements, etc.)
- Custom attributes can be added via `sessionTracking.session.attributes` (default attributes take precedence)

**Example Grafana Query:**

```logql
# Filter events by device OS
{app_name="my-app"} | json | device_os="iOS"

# Filter by specific device model
{app_name="my-app"} | json | device_model="iPhone16,1"

# Group by manufacturer
{app_name="my-app"} | json | count by device_manufacturer

# Filter emulator vs physical devices
{app_name="my-app"} | json | device_is_physical="false"
```

### App Lifecycle Tracking

The SDK automatically sends the OpenTelemetry `device.app.lifecycle` event when the app's lifecycle state changes. This is enabled by default and requires no additional configuration.

```tsx
import { initializeFaro } from '@grafana/faro-react-native';

initializeFaro({
  url: 'https://your-faro-collector-url',
  app: {
    name: 'my-app',
    version: '1.0.0',
  },
});
```

The states are read from the platform in native code, not from React Native's `AppState`. Each event has exactly one attribute and carries the time the native code observed the change:

| Platform | Attribute           | Values                                                                                                                                   |
| -------- | ------------------- | ---------------------------------------------------------------------------------------------------------------------------------------- |
| iOS      | `ios.app.state`     | `active`, `inactive`, `foreground`, `background`, `terminate`, from the `UIApplication` notifications                                    |
| Android  | `android.app.state` | `created` (no activity visible yet in this process), `foreground` (the first activity started), `background` (the last activity stopped) |

```typescript
{
  name: "device.app.lifecycle",
  timestamp: "2026-12-15T09:12:04.318Z",
  attributes: { "ios.app.state": "background" }
}
```

- The first event in each process is the starting state, when there is one: the state the app was in when native observation started. Then one event per change. A repeated value sends nothing.
- Native code records changes before Faro starts, normally from process start. An app that starts Faro later, for example after the user gives consent, also sends the changes from before that, with their original times (the last 32 at most).
- On iOS the starting state is `active` or `background`. `inactive` always means `willResignActive`, so an app that is inactive when the state is read sends no starting state, and its next change is the first event. A foreground cold start of a scene-based app sends `background`, then `foreground`, `active`. An app without scenes is inactive at launch, so it sends no starting state, then `active`.
- On Android, a permission dialog, the notification shade or a rotation is not a change: the app stays visible.
- Only `foreground` counts as meaningful session activity, and it is the return to the app: while the native module runs, React Native's `AppState` changing from `background` to `active` is not. The other values don't extend a session.
- On Android a content provider starts observing before `Application.onCreate`, so a cold start sends `created`, then `foreground`. Without it (removed with `tools:node="remove"`), the starting state is derived when the SDK starts: `foreground` if an activity is started then. If the SDK can't tell `created` from `background`, it sends no starting state, and the first change is the first event.
- `background` and `terminate` skip the batching queue and are sent right away. Delivery before the app is suspended or killed is still best effort, and `terminate` is usually lost because iOS doesn't call `willTerminate` for a suspended app. With batching on, an earlier state still in the queue, such as `inactive`, can arrive after them. Their timestamps keep the order.
- An open user action doesn't hold lifecycle events or link them to itself, since they describe the app.
- Other platforms send nothing.

**Migration:** earlier versions sent `app_lifecycle_changed` with `fromState`, `toState`, `duration` and `timestamp` in React Native `AppState` names. That event is no longer sent. Update dashboards and alerts that query it.

`AppStateInstrumentation` still reports React Native's `AppState` through `getCurrentState()`, `getCurrentStateDuration()`, `isActive()` and `isBackground()`, and the last lifecycle value sent through `getLifecycleState()`.

**Example Query (Grafana Explore with Loki):**

```logql
# View all lifecycle changes
{app_name="my-app", kind="event"}
| json
| event_name="device.app.lifecycle"
```

For a complete example of app state tracking in action, see the [demo](../../demo) application.

### Performance Instrumentation Configuration

The Performance Instrumentation reports **app CPU**, **app memory**, and **app startup time**.

#### App CPU and Memory

`cpuUsageVitals` and `memoryUsageVitals` (both default `true`) report how much CPU and memory your app uses while it is on screen. They send two events, `app.cpu_usage` and `app.memory`. The older `app_cpu_usage` and `app_memory` measurements are no longer sent, so dashboards built on them show no new data.

**Configuration:**

```tsx
import { initializeFaro } from '@grafana/faro-react-native';

initializeFaro({
  url: 'https://your-faro-collector-url',
  app: {
    name: 'my-app',
    version: '1.0.0',
  },
  cpuUsageVitals: true, // default
  memoryUsageVitals: true, // default
  fetchVitalsInterval: 30000, // sampling window in ms (default: 30000)
});
```

**What the values mean:**

- **CPU** is the percentage of the device's available CPU time your app used during the window, from 0 to 100. It covers all of the app's threads and is divided by the number of CPU cores, so one fully busy thread on an 8-core phone reads 12.5. An idle app reports 0.
- **Memory** is the physical memory your app uses at that moment, in MB (1 MB = 1,048,576 bytes). Android reports resident memory (RSS) and iOS reports the memory footprint that Xcode shows. The two are measured differently, so compare memory within one platform.

<details>
<summary>Platform sources</summary>

| Platform | CPU time                                 | Clock                                     | CPU count                          | Memory                                          |
| -------- | ---------------------------------------- | ----------------------------------------- | ---------------------------------- | ----------------------------------------------- |
| Android  | `utime` + `stime` from `/proc/self/stat` | `SystemClock.elapsedRealtimeNanos()`      | `Runtime.availableProcessors()`    | `VmRSS` from `/proc/self/status`                |
| iOS      | `getrusage(RUSAGE_SELF)` user + system   | `clock_gettime_nsec_np(CLOCK_UPTIME_RAW)` | `ProcessInfo.activeProcessorCount` | `phys_footprint` from `task_info(TASK_VM_INFO)` |

CPU is `100 × CPU time used ÷ (window length × CPU count)`. Values outside 0–100 are dropped, not clamped.

</details>

**When samples are sent:**

- Only while the app is visible. Nothing is sampled in the background.
- Every `fetchVitalsInterval` the SDK sends one `app.cpu_usage` for the past window and one `app.memory`.
- One extra `app.memory` is sent 2 seconds after the app starts or comes back to the foreground, so short visits still get a memory sample.
- A window is dropped when the app goes to the background or when a reading fails. When a window ran much longer than expected (for example because a timer stalled), only its CPU sample is dropped; memory is still sent. Visits shorter than one interval have no CPU sample.

Readings are taken on a background thread and never block the UI or JavaScript thread.

**Events:**

| Event           | Attributes                                                                                                                     |
| --------------- | ------------------------------------------------------------------------------------------------------------------------------ |
| `app.cpu_usage` | `value` (percent, at most 2 decimals), `unit: "percent"`, `cpu.logical_count`, `window_ms`, `cpu.basis: "process_utilization"` |
| `app.memory`    | `value` (MB, at most 1 decimal), `unit: "MB"`, `memory.basis: "rss"` (Android) or `"phys_footprint"` (iOS)                     |

All attribute values are strings, for example:

```json
[
  {
    "name": "app.cpu_usage",
    "attributes": {
      "value": "7.81",
      "unit": "percent",
      "cpu.logical_count": "8",
      "window_ms": "30004",
      "cpu.basis": "process_utilization"
    }
  },
  {
    "name": "app.memory",
    "attributes": { "value": "212.4", "unit": "MB", "memory.basis": "phys_footprint" }
  }
]
```

**Example Grafana Queries (Loki):**

```logql
# Average app CPU
avg(avg_over_time({service_name="my-app", kind="event"}
| logfmt
| event_name="app.cpu_usage"
| unwrap event_data_value [5m]))

# Highest app memory
max(max_over_time({service_name="my-app", kind="event"}
| logfmt
| event_name="app.memory"
| unwrap event_data_value [5m]))
```

**Platform Requirements:**

- **iOS**: Requires iOS 13.4+
- **Android**: Any version supported by React Native

**No Manual Setup Required!**

- Native modules are automatically linked via CocoaPods (iOS) and Gradle (Android)
- OS-level APIs are used - no permissions needed
- Works out of the box with default configuration

#### Startup Performance Monitoring

The SDK automatically tracks app startup time from process start to Faro initialization. No configuration needed; it is always enabled.

**Startup Metric** (`app_startup` measurement):

- `appStartDuration` - Time from process start to Faro init (milliseconds)
- `coldStart` - 1 for cold start, 0 for warm start
- Measured using native OS APIs:
  - **iOS**: `sysctl()` with `KERN_PROC` to get process start time
  - **Android**: Parses process start time from system

**Example Query:**

```logql
# Average app startup time
{app_name="my-app", kind="measurement"}
| logfmt
| type="app_startup"
| unwrap value_total_duration_ms
| avg
```

#### Frame Monitoring (Slow & Frozen Frames)

Enable with `refreshRateVitals: true`. The default reporter uses native frame callbacks
(`CADisplayLink` on iOS, `Choreographer` on Android).

**Defaults** (override via `frameMonitoringOptions`):

- **Frozen frame threshold**: 700ms (aligned with Android Vitals)
- **Slow frame target**: 60 FPS (event-based grouping; events ≥50ms count)
- **Poll interval**: 30s (`refreshRatePollingInterval`)

Slow and frozen frames are **polled** on both platforms (no duplicate
Android event stream). Refresh-rate values are not collected or sent.
`refreshRateVitals` retains its name and still enables slow/frozen frame monitoring.
`refreshRatePollingInterval` still sets the frame-count polling cadence.
`normalizedRefreshRate` still controls iOS slow-frame classification on ProMotion.

**Metrics:**

| Type               | Values                             | Notes                                                 |
| ------------------ | ---------------------------------- | ----------------------------------------------------- |
| `app_frames_rate`  | `slow_frames`                      | Count of slow frame **events**, not individual frames |
| `app_frozen_frame` | `frozen_frames`, `frozen_duration` | Frames above threshold; duration in ms                |

**Configuration example:**

```tsx
initializeFaro({
  url: 'https://your-faro-collector-url',
  app: { name: 'my-app', version: '1.0.0' },
  refreshRateVitals: true,
  frameMonitoringOptions: {
    frozenFrameThresholdMs: 700,
    refreshRatePollingInterval: 30000,
  },
});
```

**Per-visit Android frames.** To count individual frames for each screen, enable
`refreshRateVitals: true` and set `frameMonitoringOptions: { androidPerViewFrames: true }`.
Rebuild the Android app to include the native observer. On API 26 and later,
per-visit events replace `app_frames_rate` and `app_frozen_frame`. Update alerts
that use those measurements before opting in. Per-visit counts use fixed thresholds
of 16 ms and 700 ms, regardless of `targetFps` and `frozenFrameThresholdMs`.

On Android API 25 and earlier, the SDK keeps sending the existing slow and
frozen frame measurements. It also falls
back to those measurements if the installed app lacks the observer or Faro Core
keeps its pause state private (as in 2.8.2 and 2.9.0).
Per-visit reporting was verified with Core 2.10.0 and 2.15.0. On Android API 26
or later, the SDK can start listening as soon as a sampled session has a focused,
hardware-accelerated activity window. Counting starts only when a view has a name.
The built-in React Navigation handler distinguishes
separate visits to routes with the same name. A visit changes when the handler
runs. If the new screen starts drawing before that callback, frames that finish
before the callback still belong to the previous visit.

Each complete window reports the count of frames above 16 ms through 700 ms,
and the count above 700 ms. Positive counts use `app.jank`. An observed zero uses
`faro.jank.coverage`. Tracking targets 30 seconds and can report a shorter
visit after navigation. Both events keep the screen and session from capture.

Android can miss a draw already in progress when the listener attaches. If the
first visit starts before the listener has observed a complete UI frame, the SDK
skips that window rather than reporting zero. The next full window can still
report counts, even on the same screen. The same rule applies after focus returns.
A slow frame crossing a screen switch leaves the affected visits without counts.
If a dialog takes focus, the SDK drops any windows it hasn't verified and keeps up to
64 verified reports for the next poll. Backgrounding clears the buffer; returning
to the app starts a fresh window.

#### Performance Best Practices

**For Production:**

```tsx
initializeFaro({
  url: '...',
  app: { name: 'my-app', version: '1.0.0' },
  cpuUsageVitals: true,
  memoryUsageVitals: true,
  fetchVitalsInterval: 30000, // 30 seconds - good balance
});
```

**For Debugging/Testing:**

```tsx
initializeFaro({
  url: '...',
  app: { name: 'my-app', version: '1.0.0' },
  cpuUsageVitals: true,
  memoryUsageVitals: true,
  fetchVitalsInterval: 5000, // 5 seconds - more frequent for testing
});
```

**Use Cases:**

- **Detect Memory Leaks**: Monitor memory growth over time
- **Identify CPU Bottlenecks**: Correlate CPU spikes with user actions
- **Track Startup Performance**: Measure app launch time improvements
- **Performance Regression Testing**: Compare metrics across app versions
- **Resource-Based Crash Analysis**: Correlate crashes with high memory/CPU usage

## Navigation Integration

Faro provides seamless integration with React Navigation to automatically track screen changes.

### Quick Start

```tsx
import { useNavigationContainerRef } from '@react-navigation/native';
import { useFaroNavigation } from '@grafana/faro-react-native';

function App() {
  const navigationRef = useNavigationContainerRef();

  // Automatically track navigation changes
  useFaroNavigation(navigationRef);

  return <NavigationContainer ref={navigationRef}>{/* Your navigation */}</NavigationContainer>;
}
```

### Static Navigation API

For React Navigation 7+ static navigation:

```tsx
import { createStaticNavigation, useNavigationContainerRef } from '@react-navigation/native';
import { createNativeStackNavigator } from '@react-navigation/native-stack';
import { useFaroNavigation } from '@grafana/faro-react-native';

const RootStack = createNativeStackNavigator({
  screens: {
    Home: { screen: HomeScreen, options: { title: 'Welcome' } },
    Profile: { screen: ProfileScreen },
  },
});

const Navigation = createStaticNavigation(RootStack);

function App() {
  const navigationRef = useNavigationContainerRef();
  useFaroNavigation(navigationRef);

  return <Navigation ref={navigationRef} />;
}
```

For detailed integration guides, advanced usage, and troubleshooting, see [NAVIGATION_INTEGRATION.md](./NAVIGATION_INTEGRATION.md).

## Enhanced Device Meta

The Faro React Native SDK automatically collects comprehensive device information to provide better context for debugging and analytics.

### Automatically Collected Information

The SDK collects the following device information synchronously:

- **Device Info**: Brand, model, installation ID, CPU architecture, screen size and density, total memory
- **System Info**: OS name, OS version, app version
- **Locale/Language**: Device locales, timezone, primary language

## Device Information

The SDK automatically collects device information and sends it as **session attributes** with every telemetry event.

### Session Attributes

All device information is sent as session attributes (not browser meta):

**Core Attributes:**

- `react_native_version` - React Native version (e.g., "0.75.1")
- `device_os` - Operating system name ("iOS" or "Android")
- `device_os_version` - OS version (e.g., "17.0", "14")
- `device_os_detail` - Detailed OS info (e.g., "iOS 17.0", "Android 14 (SDK 34)")
- `device_manufacturer` - Manufacturer: "apple" on iOS, `Build.MANUFACTURER` as reported on Android (e.g., "samsung", "Google")
- `device_model` - Raw model identifier (e.g., "iPhone16,1", "SM-A155F")
- `device_model_name` - Human-readable name (e.g., "iPhone 15 Pro"); omitted for iOS models unknown to `react-native-device-info`
- `device_brand` - Device brand (e.g., "Apple", "samsung")
- `device_is_physical` - Physical device or emulator ("true" or "false")
- `device_id` - Deprecated: use `meta.app.installationId`, which holds the same value. Installation ID (UUID). It identifies the app installation, not the device. A reinstall usually creates a new ID, but a backup restore can keep the old one

**Additional Monitoring Attributes (React Native specific):**

- `device_memory_total` - Total device memory in bytes
- `device_memory_used` - Memory used by the app process in bytes, not by the whole device
- `device_battery_level` - Battery percentage (e.g., "85") - if available
- `device_is_charging` - Whether the device is connected to power ("true" or "false"), also when the battery is full or charging is paused - if available
- `device_low_power_mode` - iOS Low Power Mode or Android Battery Saver on ("true" or "false") - if available
- `device_carrier` - Mobile carrier name (e.g., "Verizon") - if available. Android only: the SDK never collects a carrier on iOS

These four legacy attributes are a snapshot from when Faro initializes, so they go stale. Read the current values from
`meta.device` and `meta.network`, described in [Dynamic device and network metadata](#dynamic-device-and-network-metadata).

These attributes are automatically collected during Faro initialization and included with all telemetry events.

### Dynamic device and network metadata

Values that change while the app runs are in typed `meta`, not in session attributes. Each signal carries the values
that were current when it was captured, so two signals sent seconds apart can differ.

| Field                             | Value                                                    |
| --------------------------------- | -------------------------------------------------------- |
| `meta.device.battery_level`       | Integer percent, 0–100                                   |
| `meta.device.is_charging`         | Connected to AC, USB or wireless power, charging or full |
| `meta.device.low_power_mode`      | iOS Low Power Mode or Android Battery Saver              |
| `meta.device.thermal_state`       | `nominal`, `fair`, `serious` or `critical`               |
| `meta.network.connection_type`    | `wifi`, `cell`, `wired`, `unavailable` or `unknown`      |
| `meta.network.connection_subtype` | Cellular technology, for example `lte` or `nr`           |
| `meta.network.carrier_name`       | Carrier name. Android only.                              |

Android API 29 and later map the system thermal status `NONE`, `LIGHT`, `MODERATE`, and `SEVERE` and above to
`nominal`, `fair`, `serious`, and `critical`. Older Android versions omit `thermal_state`. A field is omitted when the
platform cannot read it.

Native listeners keep these values current, and the SDK reads them from a native cache without waiting, at most every
250 milliseconds. A change shows in a signal captured after that. Two Android fields have no listener that works
without a runtime permission, so a background thread polls the system for them: `connection_subtype` and
`carrier_name`. The poll runs at start, on each network change, and at most every 5 seconds after a read. Android reads the connection with
`ACCESS_NETWORK_STATE`, which the SDK adds to the manifest. On Android 13 (API 33) and later,
`connection_subtype` comes from `TelephonyManager` and needs `READ_BASIC_PHONE_STATE`. The SDK adds this normal,
install-time permission to the manifest, so the user sees no prompt. An app that removes it loses
`connection_subtype`. Older Android versions read the subtype from the deprecated `NetworkInfo`, which needs no
permission.

#### Turn off a group

Every group is on by default. Set a group to `false` in `dynamicDeviceState` to stop collecting it:

```ts
initializeFaro({
  // ...
  dynamicDeviceState: { battery: false, thermal: true, network: false },
});
```

| Group     | Fields it controls                                                              | Legacy attributes it controls                                         |
| --------- | ------------------------------------------------------------------------------- | --------------------------------------------------------------------- |
| `battery` | `device.battery_level`, `device.is_charging`, `device.low_power_mode`           | `device_battery_level`, `device_is_charging`, `device_low_power_mode` |
| `thermal` | `device.thermal_state`                                                          | none                                                                  |
| `network` | `network.connection_type`, `network.connection_subtype`, `network.carrier_name` | `device_carrier`                                                      |

Faro does not collect a group that is off. It registers none of its own native listeners for the group, does not request
its values, and omits its fields from every signal and from the session attributes. With every group off, the SDK makes
no native call for these values. `react-native-device-info`, which the SDK uses for the static device fields, still
turns on battery monitoring on its own. Set `dynamicDeviceState` before you call `initializeFaro`: the SDK reads it once.

A crash sent on the next launch does not carry these values or the legacy `device_battery_level`, `device_is_charging`,
`device_low_power_mode` and `device_carrier` attributes. They would describe the relaunch, not the crashed process.

### Typed Device and OS Meta

The SDK also sends device and OS information in typed `meta.device` and `meta.os`. These fields are read once when
Faro initializes:

- `meta.device`: `manufacturer`, `model_identifier`, `model_name`, `brand`, and `is_physical`
- `meta.device.arch` - CPU architecture as the platform reports it: the preferred ABI from `Build.SUPPORTED_ABIS` on Android (e.g., "arm64-v8a"), the architecture the app is built for on iOS (e.g., "arm64", or "x86_64" on an Intel simulator). iOS has no runtime call that returns an architecture string, so the compiler sets this value
- `meta.device.screen_width`, `meta.device.screen_height` - Screen width and height in physical pixels, as the OS reports them. They are not swapped.
  - iOS: `UIScreen.nativeBounds`, which is always in portrait orientation
  - Android: the real display size in the orientation when the SDK starts, so an app that starts in landscape reports a width larger than the height
- `meta.device.screen_density` - Physical pixels per point on iOS (`UIScreen.nativeScale`) or per density-independent pixel on Android (e.g., `3`)
- `meta.device.memory_total` - Total device memory in whole MB (1 MB is 1,048,576 bytes)
- `meta.os`: `name`, `version`, `build_id`, `detail`
- `meta.os.api_level` - Android API level (e.g., 35), Android only

The Faro payload specification does not define `arch`, `screen_width`, `screen_height`, `screen_density`,
`memory_total`, and `api_level` yet, so Grafana Cloud does not store them yet.

### Querying Device Information

**Debug device-specific issues:**

```logql
{service_name="MyApp", device_manufacturer="samsung"}
| logfmt
| kind="exception"
```

**Filter by OS version:**

```logql
{service_name="MyApp", device_os="Android", device_os_version="14"}
| logfmt
```

**Find emulator vs physical device issues:**

```logql
{service_name="MyApp", device_is_physical="false"}
| logfmt
| kind="exception"
```

**Track memory-related issues:**

```logql
{service_name="MyApp"}
| logfmt
| device_memory_used > 1000000000
| kind="exception"
```

**Monitor low battery scenarios:**

```logql
{service_name="MyApp"}
| logfmt
| device_battery_level <= "20"
| kind="exception"
```

### Notes

- All device info is collected automatically when Faro initializes
- Session attributes are included with every telemetry event
- All fields are optional and gracefully handle permission errors
- The React Native SDK sends an empty `page` meta field to override faro-core's default web-specific page meta
- Screen tracking is handled via `view` meta instead of `page` meta
- Battery, carrier, and low power mode info may not be available on all devices/OS versions

## TypeScript

The package is written in TypeScript and includes type definitions out of the box.

```tsx
import type { ReactNativeConfig, WithFaroUserActionProps } from '@grafana/faro-react-native';
```

## Examples

See the [demo](../../demo) directory for a complete example application.

## API Reference

### Core API

- `initializeFaro(config: ReactNativeConfig): void` - Initialize the Faro SDK
- `faro.api.pushEvent(name: string, attributes?: Record<string, string>)` - Track custom events
- `faro.api.pushLog(message: string[], options?: PushLogOptions)` - Send log messages. Use `options.level` with the `LogLevel` enum (`TRACE`, `DEBUG`, `INFO`, `LOG`, `WARN`, `ERROR`) to set severity. Defaults to `LogLevel.LOG`.
- `faro.api.pushError(error: Error, options?: PushErrorOptions)` - Report errors
- `faro.api.pushMeasurement(measurement: Measurement)` - Track performance
- `faro.api.setUser(user: User)` - Identify users
- `faro.api.resetUser()` - Clear user identification
- `startNewSession()` - Top-level API that starts a new session linked to the current session

### User Actions API

- `withFaroUserAction<P>(Component, defaultActionName)` - HOC for tracking component interactions
- `trackUserAction(actionName, context?)` - Manual user action tracking

### Session Activity API

- `FaroSessionActivityBoundary` - Refresh session inactivity for touch starts
  inside a React Native responder subtree without emitting user-action telemetry
- `notifySessionActivity()` - Refresh session inactivity for supported
  interactions outside the boundary

### Error Boundary API

- `FaroErrorBoundary` - React component for catching and reporting component errors
- `withFaroErrorBoundary<P>(Component, errorBoundaryProps)` - HOC for wrapping components with error boundary

### Transports

Transports control where and how telemetry data is sent.

#### FetchTransport

Sends telemetry to a remote Faro collector (default):

```tsx
import { initializeFaro, FetchTransport } from '@grafana/faro-react-native';

initializeFaro({
  url: 'https://faro-collector-prod-YOUR-REGION.grafana.net/collect/YOUR_TOKEN_HERE',
  app: { name: 'my-app', version: '1.0.0' },
  // FetchTransport is automatically configured from the url
});
```

#### ConsoleTransport

Logs telemetry to the console for debugging (useful during development). Enable via flag; no need to add it to `transports`:

```tsx
initializeFaro({
  url: 'https://faro-collector-prod-YOUR-REGION.grafana.net/collect/YOUR_TOKEN_HERE',
  app: { name: 'my-app', version: '1.0.0' },
  enableTransports: {
    fetch: true,
    console: true, // Logs to Metro with DEBUG level
  },
});
```

For custom options (e.g. different log level), add it to `transports` and set `console: false` to avoid duplicates:

```tsx
import { initializeFaro, ConsoleTransport, LogLevel } from '@grafana/faro-react-native';

initializeFaro({
  url: '...',
  app: { name: 'my-app', version: '1.0.0' },
  enableTransports: { fetch: true, console: false },
  transports: [new ConsoleTransport({ level: LogLevel.INFO })],
});
```

The ConsoleTransport prints formatted telemetry data to the console, showing:

- All metadata (device info, session, user, etc.)
- Event payloads (logs, errors, events, measurements)
- Structured JSON format for easy inspection

**Use Cases:**

- Local development and debugging
- Verify instrumentation is working correctly
- Inspect exact structure of events before they reach Grafana
- Test without sending data to production
- Run alongside FetchTransport for dual output

**Example Output:**

```javascript
console.debug('New event', {
  meta: {
    browser: { name: 'iOS', version: '18.0', ... },
    session: { id: 'abc123', ... },
    ...
  },
  logs: [{ message: 'Hello', level: 'info', ... }]
})
```

#### OfflineTransport

Stores telemetry that could not be sent, for example while the device is offline or the collector is unreachable, and sends it later. Turn it on in one of two ways:

**With default options**, set the flag:

```tsx
initializeFaro({
  url: 'https://faro-collector-prod-YOUR-REGION.grafana.net/collect/YOUR_TOKEN_HERE',
  app: { name: 'my-app', version: '1.0.0' },
  enableTransports: { offline: true },
});
```

**With your own options**, add an `OfflineTransport` to `transports` and leave the flag off:

```tsx
import { initializeFaro, OfflineTransport } from '@grafana/faro-react-native';

initializeFaro({
  url: '...',
  app: { name: 'my-app', version: '1.0.0' },
  transports: [
    new OfflineTransport({
      maxCacheDurationMs: 24 * 60 * 60 * 1000, // default: 3 days
      maxCacheSize: 500, // payloads; oldest are dropped first. Default: 1000
      maxCacheBytes: 1024 * 1024, // total serialized size; oldest are dropped first. Default: 2 MB
      storageKeyPrefix: 'faro_offline_cache', // AsyncStorage key prefix (default); don't use it for other keys
    }),
  ],
});
```

If you do both, the one in `transports` is used and the flag is ignored (a warning is logged).

In both cases the SDK still creates the `FetchTransport` for `url`, and cached telemetry is sent through it.

**How it works:**

- When the `FetchTransport` cannot deliver telemetry, it is stored in AsyncStorage instead of being dropped: the request failed or timed out, the collector answered 408, 429 or 5xx, or the transport was backing off or had too many requests in flight. `beforeSend` hooks have already run, and they don't run again when it is sent.
- Stored telemetry is sent in storage order through the `FetchTransport` at app start, after a retry delay (5 s, growing to 5 min), after a live request is accepted, and when the app returns to the foreground. Concurrent live requests can fail and be stored in a different order than they were captured. While Faro is paused, nothing is sent; sending resumes within 5 s of `unpause()`.
- Stored telemetry is dropped, oldest first, when it is older than `maxCacheDurationMs` or the cache exceeds `maxCacheSize` or `maxCacheBytes`. It is also dropped when the collector rejects it with another 4xx status, or keeps answering 5xx or 408 to it: five times, with the first more than an hour ago, so a collector outage does not drop it. A single item larger than 256 KB is not stored.
- Delivery is at least once: a request that timed out after the collector accepted it, or stored telemetry sent just before the app stopped, can be sent again.

**Connectivity:** no connectivity checks are needed. If `@react-native-community/netinfo` is installed, telemetry is stored and nothing is sent while it reports the device offline. When it reports the device online again, stored telemetry is sent right away, without waiting for a backoff caused by earlier failed requests; a `Retry-After` from the collector is still respected. `connectivityCheckIntervalMs` is deprecated and has no effect.

**Other transports** in `transports`, such as `ConsoleTransport`, still receive every item as it is captured. `setOtherTransports()` replaces the transports that stored telemetry is sent through. With faro-core's `initializeFaro` instead of this package's, call `setOtherTransports()` with your `FetchTransport` before initializing; telemetry left from an earlier run is then sent after the first accepted live request or `forceReplay()`, not at app start.

**Several transports of one kind:** the SDK uses one offline transport; others in `transports` are disposed with a warning. Telemetry is stored and sent once for each collector URL that did not accept it. Without a `FetchTransport` (or `setOtherTransports()` targets), nothing is stored.

`OfflineTransport` also has `getCachedCount()`, `forceReplay()` and `clearCache()`.

### Instrumentations

- `ConsoleInstrumentation` - Console logging
- `ErrorsInstrumentation` - Error tracking
- `SessionInstrumentation` - Session management
- `ViewInstrumentation` - View/screen tracking
- `AppStateInstrumentation` - App state changes
- `UserActionInstrumentation` - User interaction tracking
- `HttpInstrumentation` - HTTP request tracking with user action correlation
- `PerformanceInstrumentation` - CPU and memory usage monitoring
- `StartupInstrumentation` - App startup time tracking

### React Components

- `FaroErrorBoundary` - Error boundary component for catching React errors
- `FaroSessionActivityBoundary` - Touch activity boundary for session inactivity
- `withFaroErrorBoundary` - HOC for wrapping components with error boundary

## Future Enhancements

### TODO: PerformanceObserver Support

React Native Next (upcoming version) will include native `PerformanceObserver` support, which will enable greater feature parity with the web SDK's performance monitoring capabilities.

**Planned Enhancements:**

- Implement `PerformanceObserver`-based instrumentation similar to web SDK
- Support for performance entry types: `mark`, `measure`, `event`, `longtask`
- Real-time performance monitoring via observer callbacks
- Better integration with React Native's native performance APIs
- Enhanced performance timeline tracking

**References:**

- [React Native PerformanceObserver API Documentation](https://reactnative.dev/docs/next/global-PerformanceObserver)
- Web SDK Performance Instrumentation: `packages/web-sdk/src/instrumentations/performance/`

**Current State:**
The current implementation uses custom performance utilities (`performanceUtils.ts`) that provide basic timing and marker functionality. Once React Native's `PerformanceObserver` is stable, we can migrate to a more comprehensive solution that matches the web SDK's capabilities.

## License

Apache-2.0
