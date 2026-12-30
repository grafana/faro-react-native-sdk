/** `SIGSEGV` from `SIGSEGV`, or from `SIGSEGV (11)` as native code sends the signal. */
export function signalName(value: string | undefined): string | undefined {
  return value?.trim().match(/^(SIG[A-Z0-9]+)\b/)?.[1];
}
