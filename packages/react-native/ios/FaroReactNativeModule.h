#import <React/RCTBridgeModule.h>
#import <React/RCTEventEmitter.h>
#import <React/RCTInvalidating.h>

/// An event emitter so native lifecycle changes reach JavaScript as `onAppLifecycleChanged`.
@interface FaroReactNativeModule : RCTEventEmitter <RCTBridgeModule, RCTInvalidating>
@end
