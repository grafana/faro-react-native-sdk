#include <time.h>
#import "FaroReactNativeModule.h"
#import <React/RCTBridgeModule.h>
#if __has_include(<FaroReactNative/FaroReactNative-Swift.h>)
#import <FaroReactNative/FaroReactNative-Swift.h>
#else
#import "FaroReactNative-Swift.h"
#endif

static NSLock *FaroSessionPersistenceLock(void)
{
  static NSLock *lock;
  static dispatch_once_t onceToken;
  dispatch_once(&onceToken, ^{
    lock = [[NSLock alloc] init];
  });
  return lock;
}

// Weak ownership also clears the claim if teardown skips `invalidate`.
static __weak FaroReactNativeModule *FaroSessionPersistenceOwner;

@interface FaroReactNativeModule ()
@property (nonatomic, copy, nullable) NSDictionary<NSString *, NSNumber *> *screenMetrics;
@property (nonatomic, strong, readonly) NSObject *dynamicDeviceStateOwner;
- (BOOL)claimSessionPersistenceOwnership;
- (BOOL)releaseSessionPersistenceOwnership;
@end

@implementation FaroReactNativeModule

// Observe the app lifecycle from when the binary loads, before UIApplicationMain, so the starting
// state and the first changes are kept until JavaScript starts. RCT_EXPORT_MODULE owns +load.
__attribute__((constructor)) static void FaroAppLifecycleInstallAtLoad(void)
{
  [FaroAppLifecycle install];
}

RCT_EXPORT_MODULE(FaroReactNativeModule)

- (NSArray<NSString *> *)supportedEvents
{
  return @[ FaroAppLifecycle.eventName ];
}

/// Starts delivering `ios.app.state` changes as `onAppLifecycleChanged` events, each with `state` and
/// the `timestamp` it was observed (epoch milliseconds). Changes observed before this call, including
/// the starting state, are delivered first. JavaScript subscribes before calling.
RCT_EXPORT_METHOD(startAppLifecycle)
{
  [FaroAppLifecycle install];
  __weak FaroReactNativeModule *weakSelf = self;
  [FaroAppLifecycle attachWithOwner:self sink:^(NSString *state, double timestamp, BOOL isStartingState) {
    [weakSelf sendEventWithName:FaroAppLifecycle.eventName
                           body:@{ @"state" : state, @"timestamp" : @(timestamp), @"isStartingState" : @(isStartingState) }];
  }];
}

RCT_EXPORT_METHOD(stopAppLifecycle)
{
  [FaroAppLifecycle detachWithOwner:self];
}

// UIScreen is main-thread-only. With this, React Native creates the module on the main queue, so
// init can cache the static screen metrics. Synchronous methods run on the JS thread.
+ (BOOL)requiresMainQueueSetup
{
  return YES;
}

- (instancetype)init
{
  if (self = [super init]) {
    _dynamicDeviceStateOwner = [[NSObject alloc] init];
    if ([NSThread isMainThread]) {
      _screenMetrics = [FaroReactNative getScreenMetrics];
    }
  }
  return self;
}

/// Stable process identity used to isolate persisted session chains.
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(getSessionProcessIdentifier)
{
  return [FaroReactNative getSessionProcessIdentifier];
}

/// Whether this runtime belongs to the host application's main process.
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(isMainSessionProcess)
{
  return @([FaroReactNative isMainSessionProcess]);
}

/// Architecture the app is built for, such as "arm64" or "x86_64".
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(getCpuArchitecture)
{
  return [FaroReactNative getCpuArchitecture] ?: [NSNull null];
}

/// Screen width and height in physical pixels and the native scale, cached at init.
/// Null when init did not run on the main thread.
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(getScreenMetrics)
{
  return self.screenMetrics ?: [NSNull null];
}

/// Starts the monitoring of the enabled groups. A group that is off registers no observer. UIDevice
/// battery monitoring needs the main thread, so the start runs there.
RCT_EXPORT_METHOD(startDynamicDeviceState:(BOOL)battery thermal:(BOOL)thermal network:(BOOL)network)
{
  NSObject *owner = self.dynamicDeviceStateOwner;
  dispatch_async(dispatch_get_main_queue(), ^{
    [FaroDynamicDeviceState startWithOwner:owner battery:battery thermal:thermal network:network];
  });
}

/// Battery, thermal and network values that change while the app runs, read from a cache that
/// system notifications keep current. Omits every value that cannot be read. There is no carrier on iOS.
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(getDynamicDeviceState)
{
  return [FaroDynamicDeviceState current];
}

/// Allows only one React Native runtime in a process to persist sessions.
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(claimSessionPersistence)
{
  return @([self claimSessionPersistenceOwnership]);
}

/// Releases persistence only when this native module instance owns it.
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(releaseSessionPersistence)
{
  return @([self releaseSessionPersistenceOwnership]);
}

- (BOOL)claimSessionPersistenceOwnership
{
  NSLock *lock = FaroSessionPersistenceLock();
  [lock lock];
  BOOL claimed = FaroSessionPersistenceOwner == nil || FaroSessionPersistenceOwner == self;
  if (claimed) {
    FaroSessionPersistenceOwner = self;
  }
  [lock unlock];
  return claimed;
}

- (BOOL)releaseSessionPersistenceOwnership
{
  NSLock *lock = FaroSessionPersistenceLock();
  [lock lock];
  BOOL released = FaroSessionPersistenceOwner == self;
  if (released) {
    FaroSessionPersistenceOwner = nil;
  }
  [lock unlock];
  return released;
}

- (void)invalidate
{
  [FaroAppLifecycle detachWithOwner:self];
  if ([RCTEventEmitter instancesRespondToSelector:@selector(invalidate)]) {
    [super invalidate];
  }
  [self releaseSessionPersistenceOwnership];
  [self detachDynamicDeviceState];
}

- (void)dealloc
{
  [self detachDynamicDeviceState];
}

/// Stops the groups that no other runtime wants. It runs on the main queue so it stays in order
/// with `startDynamicDeviceState`. It is safe to call twice.
- (void)detachDynamicDeviceState
{
  NSObject *owner = self.dynamicDeviceStateOwner;
  dispatch_async(dispatch_get_main_queue(), ^{
    [FaroDynamicDeviceState detachWithOwner:owner];
  });
}

/// Synchronous method for immediate access from JavaScript
/// Returns app startup duration in milliseconds from process start to current time
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(getAppStartDuration)
{
  return @([FaroReactNative getAppStartDuration]);
}

/// Promise-based reads on a background queue. No process reads run on the main/JS thread.
RCT_EXPORT_METHOD(getPerformanceSnapshot:(BOOL)cpu memory:(BOOL)memory
                  resolve:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject)
{
  dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY, 0), ^{
    NSNumber *cpuTime = nil;
    @try { if (cpu) cpuTime = [CPUInfo getCpuTimeMs]; }
    @catch (NSException *exception) { cpuTime = nil; }
    double elapsed = clock_gettime_nsec_np(CLOCK_UPTIME_RAW) / 1000000.0;
    double timestamp = [[NSDate date] timeIntervalSince1970] * 1000.0;
    NSNumber *bytes = nil;
    @try { if (memory) bytes = [FaroReactNative getMemoryUsage]; }
    @catch (NSException *exception) { bytes = nil; }
    resolve(@{
      @"cpuTimeMs": cpuTime ?: [NSNull null],
      @"elapsedMs": @(elapsed),
      @"timestampMs": @(timestamp),
      @"logicalCount": @([[NSProcessInfo processInfo] activeProcessorCount]),
      @"memoryBytes": bytes ?: [NSNull null]
    });
  });
}

/// Start frame monitoring with configuration
/// @param config Dictionary with targetFps, frozenFrameThresholdMs, normalizedRefreshRate
RCT_EXPORT_METHOD(startFrameMonitoring:(NSDictionary *)config)
{
  double targetFps = [[config objectForKey:@"targetFps"] doubleValue] ?: RefreshRateVitals.defaultTargetFps;
  double frozenFrameThresholdMs = [[config objectForKey:@"frozenFrameThresholdMs"] doubleValue] ?: RefreshRateVitals.defaultFrozenFrameThresholdMs;
  double normalizedRefreshRate = [[config objectForKey:@"normalizedRefreshRate"] doubleValue] ?: RefreshRateVitals.defaultNormalizedRefreshRate;
  
  dispatch_async(dispatch_get_main_queue(), ^{
    [[RefreshRateVitals shared] configureWithTargetFps:targetFps
                               frozenFrameThresholdMs:frozenFrameThresholdMs
                               normalizedRefreshRate:normalizedRefreshRate];
    [[RefreshRateVitals shared] start];
  });
}

/// Stop frame monitoring
RCT_EXPORT_METHOD(stopFrameMonitoring)
{
  dispatch_async(dispatch_get_main_queue(), ^{
    [[RefreshRateVitals shared] stop];
  });
}

/// Get frame metrics (slow frame events, frozen frames, frozen duration)
/// Note: slowFrames contains the count of slow frame EVENTS (not individual frames)
/// @param resolve Promise resolve callback
/// @param reject Promise reject callback
RCT_EXPORT_METHOD(getFrameMetrics:(RCTPromiseResolveBlock)resolve
                  reject:(RCTPromiseRejectBlock)reject)
{
  dispatch_async(dispatch_get_main_queue(), ^{
    RefreshRateVitals *vitals = [RefreshRateVitals shared];
    NSDictionary *frozenMetrics = [vitals getAndResetFrozenMetrics];

    NSDictionary *metrics = @{
      @"slowFrames": @([vitals getAndResetSlowFrames]),
      @"frozenFrames": frozenMetrics[@"count"],
      @"frozenDurationMs": frozenMetrics[@"durationMs"]
    };
    
    resolve(metrics);
  });
}

// MARK: - Crash Reporting

/// Enable crash reporting using PLCrashReporter.
/// Sets up signal handlers to capture crashes (SIGSEGV, SIGABRT, etc.).
/// Should be called early in the app lifecycle.
/// @param resolve Promise resolve callback
/// @param reject Promise reject callback
RCT_EXPORT_METHOD(enableCrashReporting:(RCTPromiseResolveBlock)resolve
                  reject:(RCTPromiseRejectBlock)reject)
{
  BOOL success = [FaroReactNative enableCrashReporting];
  resolve(@(success));
}

/// Get crash reports from previous app sessions.
/// Uses PLCrashReporter to capture signal crashes and Mach exceptions.
/// Returns an array of JSON strings matching the Android format.
/// @param resolve Promise resolve callback
/// @param reject Promise reject callback
RCT_EXPORT_METHOD(getCrashReport:(RCTPromiseResolveBlock)resolve
                  reject:(RCTPromiseRejectBlock)reject)
{
  NSArray<NSString *> *crashReports = [FaroReactNative getCrashReports];
  if (crashReports != nil && crashReports.count > 0) {
    resolve(crashReports);
  } else {
    resolve([NSNull null]);
  }
}

/// Store the active session synchronously so it is available if the process crashes.
RCT_EXPORT_BLOCKING_SYNCHRONOUS_METHOD(recordCrashSessionContext:(NSDictionary *)sessionContext)
{
  return @([FaroReactNative recordCrashSessionContext:sessionContext]);
}

/// Get pending crash reports without deleting them.
RCT_EXPORT_METHOD(getPendingCrashReports:(RCTPromiseResolveBlock)resolve
                  reject:(RCTPromiseRejectBlock)reject)
{
  NSArray<NSString *> *crashReports = [FaroReactNative getPendingCrashReports];
  if (crashReports != nil && crashReports.count > 0) {
    resolve(crashReports);
  } else {
    resolve([NSNull null]);
  }
}

/// Delete only crash reports that JavaScript has finished handling.
RCT_EXPORT_METHOD(acknowledgeCrashReports:(NSArray *)reportIds
                  resolve:(RCTPromiseResolveBlock)resolve
                  reject:(RCTPromiseRejectBlock)reject)
{
  NSMutableArray<NSString *> *sanitizedReportIds = [NSMutableArray array];
  for (id reportId in reportIds) {
    if (![reportId isKindOfClass:[NSString class]]) {
      continue;
    }

    NSString *trimmedReportId = [(NSString *)reportId stringByTrimmingCharactersInSet:
                                 [NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (trimmedReportId.length > 0) {
      [sanitizedReportIds addObject:trimmedReportId];
    }
  }

  if ([FaroReactNative acknowledgeCrashReports:sanitizedReportIds]) {
    resolve([NSNull null]);
  } else {
    reject(@"E_CRASH_ACK_FAILED", @"Failed to acknowledge recovered crash report", nil);
  }
}

@end
