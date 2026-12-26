import { useEffect, useState } from 'react';
import { formatCountdown } from '../api/client';

/**
 * Ticks once per second while a scheduled target timestamp is active and returns a live countdown string.
 */
export function useCountdown(enabled: boolean | undefined, targetIso: string | null | undefined): string {
  const [nowMs, setNowMs] = useState(() => Date.now());

  useEffect(() => {
    // skip the 1s timer when auto-scheduling is turned off
    if (!enabled || !targetIso) return;
    setNowMs(Date.now());
    const id = window.setInterval(() => setNowMs(Date.now()), 1_000);
    return () => window.clearInterval(id);
  }, [enabled, targetIso]);

  if (!enabled) return 'Off';
  return formatCountdown(targetIso ?? null, nowMs);
}
