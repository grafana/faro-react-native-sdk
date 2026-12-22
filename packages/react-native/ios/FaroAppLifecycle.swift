import Foundation
import UIKit

/// Process-wide `ios.app.state` observer for the `device.app.lifecycle` event.
///
/// It follows the five app-level `UIApplication` notifications: `active` (didBecomeActive),
/// `inactive` (willResignActive), `foreground` (willEnterForeground), `background`
/// (didEnterBackground) and `terminate` (willTerminate). The starting state comes from
/// `applicationState`. The native module installs it when the binary loads, before
/// `UIApplication.shared` exists, so the starting state is then read on
/// `didFinishLaunchingNotification`. Nothing is observed in an app extension.
///
/// An app that is inactive when the state is read, as an app without scenes is at launch, has no
/// starting state: its first event is the next change. A scene-based app reads `background` at launch.
///
/// One event is kept for the starting state, then one per change. A notification that repeats the
/// last state kept in this process sends nothing. Changes are kept until JavaScript attaches a sink,
/// then delivered in order with the time they were observed (epoch milliseconds), at least 1 ms
/// after the previous one so changes in the same millisecond keep their order, and whether it is
/// the starting state.
///
/// Everything runs on the main thread, where UIKit posts these notifications.
@objc(FaroAppLifecycle)
public final class FaroAppLifecycle: NSObject {
    @objc public static let eventName = "onAppLifecycleChanged"

    static let maxPending = 32

    private static var isInstalled = false
    private static var observers: [NSObjectProtocol] = []
    private static var lastState: String?
    private static var lastTimestamp: Double?
    private static var pending: [(state: String, timestamp: Double, isStartingState: Bool)] = []
    private static weak var sinkOwner: AnyObject?
    private static var sink: ((String, Double, Bool) -> Void)?

    private static let notifications: [(Notification.Name, String)] = [
        (UIApplication.didBecomeActiveNotification, "active"),
        (UIApplication.willResignActiveNotification, "inactive"),
        (UIApplication.willEnterForegroundNotification, "foreground"),
        (UIApplication.didEnterBackgroundNotification, "background"),
        (UIApplication.willTerminateNotification, "terminate"),
    ]

    /// Observes the notifications and keeps the starting state. Calling it again does nothing.
    @objc public static func install() {
        onMain {
            guard !isInstalled, !isAppExtension else { return }
            isInstalled = true
            let center = NotificationCenter.default
            observers = notifications.map { name, state in
                center.addObserver(forName: name, object: nil, queue: nil) { _ in
                    record(state, at: now())
                }
            }
            // Before UIApplicationMain there is no shared application to read the state from.
            observers.append(center.addObserver(
                forName: UIApplication.didFinishLaunchingNotification, object: nil, queue: nil
            ) { _ in
                if let state = readApplicationState() { recordStartingState(state, at: now()) }
            })
            if let state = readApplicationState() { recordStartingState(state, at: now()) }
        }
    }

    /// Delivers the kept changes to `sink`, then each new one, until `detach` by the same owner.
    @objc public static func attach(owner: AnyObject, sink newSink: @escaping (String, Double, Bool) -> Void) {
        onMain {
            sinkOwner = owner
            sink = newSink
            let kept = pending
            pending.removeAll()
            kept.forEach { newSink($0.state, $0.timestamp, $0.isStartingState) }
        }
    }

    @objc public static func detach(owner: AnyObject) {
        onMain {
            if sinkOwner === owner || sinkOwner == nil {
                sinkOwner = nil
                sink = nil
            }
        }
    }

    /// Keeps the starting state, unless a change was already kept.
    private static func recordStartingState(_ state: String, at timestamp: Double) {
        guard lastState == nil else { return }
        record(state, at: timestamp)
    }

    private static func record(_ state: String, at time: Double) {
        guard state != lastState else { return }
        let isStartingState = lastState == nil
        lastState = state
        var timestamp = time
        if let last = lastTimestamp, timestamp < last + 1 { timestamp = last + 1 }
        lastTimestamp = timestamp
        if let sink, sinkOwner != nil {
            sink(state, timestamp, isStartingState)
            return
        }
        if pending.count >= maxPending { pending.removeFirst() }
        pending.append((state, timestamp, isStartingState))
    }

    private static func now() -> Double {
        Date().timeIntervalSince1970 * 1000
    }

    private static var isAppExtension: Bool {
        Bundle.main.bundleURL.pathExtension == "appex"
    }

    /// `UIApplication.shared` is unavailable in extensions and before launch, so it is looked up dynamically.
    private static func readApplicationState() -> String? {
        guard let application = UIApplication.value(forKeyPath: #keyPath(UIApplication.shared)) as? UIApplication else {
            return nil
        }
        return startingState(for: application.applicationState)
    }

    /// Only `active` and `background` are starting states. `inactive` means `willResignActive`, so an
    /// inactive app, such as an app without scenes at launch, gets none, and its next change is its
    /// first event.
    static func startingState(for state: UIApplication.State) -> String? {
        switch state {
        case .active: return "active"
        case .background: return "background"
        case .inactive: return nil
        @unknown default: return nil
        }
    }

    private static func onMain(_ block: @escaping () -> Void) {
        if Thread.isMainThread { block() } else { DispatchQueue.main.async(execute: block) }
    }
}
