import type { API } from '@grafana/faro-core';

// The navigation callback can identify two different entries with the same screen name.
export const frameVisitBoundaries = new WeakMap<API, (routeKey: string) => (() => void) | undefined>();
