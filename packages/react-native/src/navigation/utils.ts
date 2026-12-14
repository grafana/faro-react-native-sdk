import type { NavigationState, PartialState, Route } from '@react-navigation/native';

import { faro } from '@grafana/faro-core';

import { setCurrentScreen } from '../metas/screen';

import { frameVisitBoundaries } from './frameVisitBoundary';

export const EVENT_NAVIGATION = 'navigation';

/**
 * Gets the currently active route from navigation state
 */
export function getCurrentRoute(
  state: NavigationState | PartialState<NavigationState> | undefined
): Route<string> | undefined {
  if (!state || !state.routes || state.routes.length === 0) {
    return undefined;
  }

  const route = state.routes[state.index ?? 0];

  // If this route has nested state, recursively get the active route
  if (route?.state) {
    return getCurrentRoute(route.state as NavigationState);
  }

  // Only return if route has all required properties
  if (route && 'key' in route && 'name' in route && route.key && route.name) {
    return route as Route<string>;
  }

  return undefined;
}

/**
 * Extracts the route name from a route object
 */
export function getRouteName(route: Route<string> | undefined): string | undefined {
  return route?.name;
}

/**
 * Handles navigation state changes and updates Faro with the new screen
 * @param state - The current navigation state
 */
export function onNavigationStateChange(state: NavigationState | undefined): void {
  if (!state) {
    return;
  }

  const currentRoute = getCurrentRoute(state);
  const screenName = getRouteName(currentRoute);

  if (screenName && currentRoute) {
    const finishVisitChange = frameVisitBoundaries.get(faro.api)?.(currentRoute.key);
    try {
      setCurrentScreen(screenName);
      faro.api?.setView({ name: screenName });
    } finally {
      finishVisitChange?.();
    }

    // Optionally push additional attributes if route has params
    if (currentRoute?.params) {
      faro.api?.pushEvent(EVENT_NAVIGATION, {
        screen: screenName,
        params: JSON.stringify(currentRoute.params),
      });
    }
  }
}

/**
 * Creates a navigation state change handler
 * Use this with NavigationContainer's onStateChange prop
 *
 * @example
 * ```
 * import { NavigationContainer } from '@react-navigation/native';
 * import { createNavigationStateChangeHandler } from '@grafana/faro-react-native';
 *
 * const onStateChange = createNavigationStateChangeHandler();
 *
 * // In your component:
 * <NavigationContainer onStateChange={onStateChange}>
 *   // your navigation
 * </NavigationContainer>
 * ```
 */
export function createNavigationStateChangeHandler(): (state: NavigationState | undefined) => void {
  return onNavigationStateChange;
}
