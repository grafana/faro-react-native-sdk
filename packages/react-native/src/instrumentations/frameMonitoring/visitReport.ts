import {
  type Config,
  type EventAttributes,
  type MetaPage,
  type Metas,
  type MetaSession,
  TransportItemType,
  type Transports,
} from '@grafana/faro-core';

import { getDataCollectionPolicy } from '../../dataCollection';
import { executeForCapturedSession, getSessionEligibility, type SessionEligibility } from '../session/sessionCapture';

export interface NativeVisitReport {
  visitId: string;
  windowId: string;
  endMs: number;
  periodNs: number;
  totalFrames: number;
  slowCount: number;
  slowDelayNs: number;
  slowMaxNs: number;
  frozenCount: number;
  frozenDelayNs: number;
  frozenMaxNs: number;
}

export interface FrameOwner {
  readonly viewName: string;
  readonly sessionId: string;
  readonly page?: MetaPage;
  readonly session: MetaSession;
  readonly eligible: SessionEligibility;
}

function copyPage(page: MetaPage | undefined): MetaPage | undefined {
  return page && { ...page, ...(page.attributes && { attributes: { ...page.attributes } }) };
}

function copySession(session: MetaSession): MetaSession {
  const attributes = { ...session.attributes };
  delete attributes['isSampled'];
  return {
    id: session.id,
    ...(Object.keys(attributes).length > 0 && { attributes }),
    ...(session.overrides && { overrides: { ...session.overrides } }),
  };
}

export function captureFrameTarget(metas: Metas, transports: Transports): FrameOwner | 'waitingForView' | undefined {
  const eligible = getSessionEligibility(transports);
  if (!eligible || transports.isPaused() || getDataCollectionPolicy()?.isEnabled === false) {
    return;
  }
  const { view, page, session } = metas.value;
  if (!session?.id || session.attributes?.['isSampled'] === 'false' || !eligible(session.id)) {
    return;
  }
  if (!view?.name) {
    return 'waitingForView';
  }
  return { viewName: view.name, sessionId: session.id, page: copyPage(page), session: copySession(session), eligible };
}

const SLOW_NS = 16_000_000;
const FROZEN_NS = 700_000_000;

function seconds(ns: number): string {
  const whole = Math.floor(ns / 1_000_000_000);
  const fraction = ns % 1_000_000_000;
  return fraction === 0 ? String(whole) : `${whole}.${String(fraction).padStart(9, '0').replace(/0+$/, '')}`;
}

function validRange(count: number, delay: number, max: number, lower: number, upper: number): boolean {
  if (![count, delay, max].every((n) => Number.isSafeInteger(n) && n >= 0)) {
    return false;
  }
  if (count === 0) {
    return delay === 0 && max === 0;
  }
  // One frame has the maximum duration. All remaining frames contributed more than the lower bound.
  const peakDelay = max - SLOW_NS;
  return (
    max > lower &&
    max <= upper &&
    delay >= peakDelay + (count - 1) * (lower - SLOW_NS + 1) &&
    delay <= count * peakDelay
  );
}

function validWindow(report: NativeVisitReport): boolean {
  return (
    !!report &&
    typeof report.windowId === 'string' &&
    report.windowId.trim().length > 0 &&
    typeof report.visitId === 'string' &&
    report.visitId.length > 0 &&
    Number.isFinite(report.endMs) &&
    report.endMs > 0 &&
    !Number.isNaN(new Date(report.endMs).getTime()) &&
    Number.isSafeInteger(report.periodNs) &&
    report.periodNs > 0 &&
    Number.isSafeInteger(report.totalFrames) &&
    report.totalFrames > 0 &&
    report.slowCount + report.frozenCount <= report.totalFrames &&
    validRange(report.slowCount, report.slowDelayNs, report.slowMaxNs, SLOW_NS, FROZEN_NS) &&
    validRange(report.frozenCount, report.frozenDelayNs, report.frozenMaxNs, FROZEN_NS, Infinity)
  );
}

export function sendFrameReport(
  owner: FrameOwner,
  report: NativeVisitReport,
  metas: Metas,
  transports: Transports,
  config: Config,
  isCurrent: () => boolean = () => true
): void {
  if (!validWindow(report)) {
    return;
  }
  const shared: EventAttributes = {
    'faro.jank.contract_version': '1',
    'faro.jank.timing_source': 'android.frame_metrics.total_duration',
    'faro.jank.window_id': report.windowId,
    'app.jank.period': seconds(report.periodNs),
    'faro.jank.total_frames': String(report.totalFrames),
  };
  const timestamp = new Date(report.endMs).toISOString();

  function sendRange(thresholdNs: number, count: number, delay: number, max: number): void {
    if (
      !isCurrent() ||
      transports.isPaused() ||
      getDataCollectionPolicy()?.isEnabled === false ||
      getSessionEligibility(transports) !== owner.eligible ||
      !owner.eligible(owner.sessionId)
    ) {
      return;
    }
    // Current Faro returns a fresh snapshot marked as reconciled. Keep that snapshot so execute()
    // cannot reconcile again and move the frame into a session that opened during delivery.
    const meta = metas.capture?.() ?? { ...metas.value };
    if (
      !isCurrent() ||
      meta.session?.id !== owner.sessionId ||
      meta.session.attributes?.['isSampled'] === 'false' ||
      meta.session.overrides?.geoLocationTrackingEnabled !== owner.session.overrides?.geoLocationTrackingEnabled ||
      getDataCollectionPolicy()?.isEnabled === false
    ) {
      return;
    }

    meta.session = copySession(owner.session);
    meta.view = { name: owner.viewName };
    if (owner.page) {
      meta.page = copyPage(owner.page);
    } else {
      delete meta.page;
    }
    delete meta.user;

    const attributes = {
      ...shared,
      'app.jank.threshold': seconds(thresholdNs),
      'app.jank.frame_count': String(count),
      'faro.jank.delay': seconds(delay),
      ...(thresholdNs === SLOW_NS && { 'faro.jank.threshold_max': seconds(FROZEN_NS) }),
      ...(count > 0 && { 'faro.jank.max_duration': seconds(max) }),
    };
    executeForCapturedSession(
      transports,
      {
        type: TransportItemType.EVENT,
        meta,
        payload: {
          name: count > 0 ? 'app.jank' : 'faro.jank.coverage',
          attributes,
          timestamp,
          domain: config.eventDomain,
        },
      },
      owner.eligible
    );
  }
  sendRange(SLOW_NS, report.slowCount, report.slowDelayNs, report.slowMaxNs);
  sendRange(FROZEN_NS, report.frozenCount, report.frozenDelayNs, report.frozenMaxNs);
}
