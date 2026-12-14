import { AppState } from 'react-native';

import { genShortID } from '@grafana/faro-core';
import type { API, BaseInstrumentation, Meta } from '@grafana/faro-core';

import { getDataCollectionPolicy, observeDataCollection } from '../../dataCollection/DataCollectionPolicy';
import { frameVisitBoundaries } from '../../navigation/frameVisitBoundary';

import { observePause } from './observePause';
import { captureFrameTarget, sendFrameReport } from './visitReport';
import type { FrameOwner, NativeVisitReport } from './visitReport';

interface VisitBridge {
  startFrameVisits(owner: string): boolean;
  setFrameVisit(owner: string, visit: string | null): boolean;
  stopFrameVisits(owner: string): boolean;
  getFrameVisitReports(owner: string): Promise<NativeVisitReport[]>;
}

// The Android activity window has one observer. A replacement must also retire any
// JavaScript callbacks still in flight from the old instrumentation.
let active: AndroidFrameVisits | undefined;
const MAX_RETAINED_VISITS = 128;

export class AndroidFrameVisits {
  private readonly owners = new Map<string, FrameOwner>();
  private readonly cleanup: Array<() => void> = [];
  private current?: FrameOwner;
  private producer?: string;
  private routeKey?: string;
  private transitionDepth = 0;
  private pending?: ReturnType<typeof setTimeout>;
  private visitSequence = 0;
  private visible = false;

  constructor(
    private readonly sdk: BaseInstrumentation,
    private readonly native: VisitBridge
  ) {}

  static isSupported(native: Partial<VisitBridge>): native is VisitBridge {
    return (
      typeof native.startFrameVisits === 'function' &&
      typeof native.setFrameVisit === 'function' &&
      typeof native.getFrameVisitReports === 'function' &&
      typeof native.stopFrameVisits === 'function'
    );
  }

  start(interval: number): 'started' | 'unsupported' | 'failed' {
    active?.stop();
    active = this;
    try {
      const { api, config, metas } = this.sdk;
      const restorePause = observePause(config, this.sdk.transports.isPaused, this.sync);
      if (!restorePause) {
        this.stop();
        return 'unsupported';
      }
      this.cleanup.push(restorePause);
      this.visible = AppState.currentState === 'active';
      const subscription = AppState.addEventListener('change', (state) => {
        this.visible = state === 'active';
        this.sync();
      });
      this.cleanup.push(() => subscription.remove());
      const onMetaChange = (meta: Meta) => {
        // setSession removes and re-adds its meta synchronously, even for the same ID.
        if (this.producer && !meta.session) {
          void Promise.resolve().then(this.sync);
        } else {
          this.sync();
        }
      };
      metas.addListener(onMetaChange);
      this.cleanup.push(() => metas.removeListener(onMetaChange));
      this.cleanup.push(observeDataCollection(this.sync));

      const beginNavigation = (key: string) => {
        if (this.routeKey === key || active !== this) {
          return;
        }
        this.routeKey = key;
        return this.beginChange();
      };
      frameVisitBoundaries.set(api, beginNavigation);
      this.cleanup.push(() => {
        if (frameVisitBoundaries.get(api) === beginNavigation) {
          frameVisitBoundaries.delete(api);
        }
      });
      const setView = api.setView;
      const wrapped: API['setView'] = (view, options) => {
        const finish =
          active === this && !this.transitionDepth && api.getView()?.name !== view?.name
            ? this.beginChange()
            : undefined;
        try {
          setView(view, options);
        } finally {
          finish?.();
        }
      };
      api.setView = wrapped;
      this.cleanup.push(() => {
        if (api.setView === wrapped) {
          api.setView = setView;
        }
      });
      const delay = Number.isFinite(interval) && interval > 0 ? interval : 30_000;
      const timer = setInterval(() => void this.drain(), delay);
      this.cleanup.push(() => clearInterval(timer));
      this.sync();
      return 'started';
    } catch (error) {
      this.stop();
      this.sdk.logWarn('Android frame visits unavailable', error);
      return 'failed';
    }
  }

  private beginChange(): () => void {
    this.transitionDepth++;
    this.closeVisit();
    return () => {
      this.transitionDepth--;
      this.sync();
    };
  }

  private closeVisit(): void {
    if (this.current && this.producer) {
      this.current = undefined;
      try {
        if (!this.native.setFrameVisit(this.producer, null)) {
          this.reset();
        }
      } catch {
        this.reset();
      }
    }
  }

  private reset(): void {
    const producer = this.producer;
    this.producer = undefined;
    clearTimeout(this.pending);
    this.pending = undefined;
    this.current = undefined;
    this.owners.clear();
    if (producer) {
      try {
        this.native.stopFrameVisits(producer);
      } catch (error) {
        this.sdk.logDebug('Android frame observer already unavailable', error);
      }
    }
  }

  private ensureProducer(): string | undefined {
    if (!this.producer) {
      const producer = genShortID();
      if (!this.native.startFrameVisits(producer)) {
        return;
      }
      this.producer = producer;
    }
    return this.producer;
  }

  private sync = (): void => {
    if (active !== this) {
      return;
    }
    try {
      const { metas, transports } = this.sdk;
      if (!this.visible || transports.isPaused() || getDataCollectionPolicy()?.isEnabled === false) {
        this.reset();
        return;
      }
      if (this.transitionDepth) {
        return;
      }
      const next = captureFrameTarget(metas, transports);
      if (!next) {
        this.reset();
        return;
      }
      if (next === 'waitingForView') {
        // Let Android confirm observation before navigation. No visit or report owns these frames.
        if (this.owners.size) {
          this.reset();
        }
        this.ensureProducer();
        return;
      }
      if (
        this.current &&
        (next.sessionId !== this.current.sessionId ||
          next.eligible !== this.current.eligible ||
          next.session.overrides?.geoLocationTrackingEnabled !==
            this.current.session.overrides?.geoLocationTrackingEnabled)
      ) {
        this.reset();
      }
      if (
        this.current?.viewName === next.viewName &&
        this.current.page?.id === next.page?.id &&
        this.current.page?.url === next.page?.url
      ) {
        return;
      }
      this.closeVisit();
      const producer = this.ensureProducer();
      if (!producer) {
        return;
      }
      const visit = String(++this.visitSequence);
      if (this.native.setFrameVisit(producer, visit)) {
        if (this.owners.size >= MAX_RETAINED_VISITS) {
          const oldest = this.owners.keys().next();
          if (!oldest.done) {
            this.owners.delete(oldest.value);
          }
        }
        this.owners.set(visit, next);
        this.current = next;
      } else {
        this.reset();
      }
    } catch (error) {
      this.reset();
      this.sdk.logDebug('Android frame visit unavailable', error);
    }
  };

  private async drain(): Promise<void> {
    this.sync();
    const producer = this.producer;
    if (!producer || !this.owners.size || this.pending || active !== this) {
      return;
    }
    // A lost bridge reply cannot hold the next foreground visit hostage.
    const request = setTimeout(() => {
      if (this.pending === request) {
        this.reset();
      }
    }, 10_000);
    this.pending = request;
    try {
      const reports = await this.native.getFrameVisitReports(producer);
      for (const report of reports) {
        const owner = this.owners.get(report?.visitId);
        if (this.producer === producer && owner) {
          sendFrameReport(
            owner,
            report,
            this.sdk.metas,
            this.sdk.transports,
            this.sdk.config,
            () => this.producer === producer && this.owners.get(report.visitId) === owner
          );
        }
      }
    } catch (error) {
      if (this.producer === producer) {
        this.sdk.logDebug('Could not read Android frame visits', error);
      }
    } finally {
      clearTimeout(request);
      if (this.pending === request) {
        this.pending = undefined;
      }
    }
  }

  stop(): void {
    if (active === this) {
      active = undefined;
    }
    this.reset();
    for (const clean of this.cleanup.splice(0).reverse()) {
      try {
        clean();
      } catch (error) {
        this.sdk.logDebug('Could not remove Android frame listener', error);
      }
    }
  }
}
