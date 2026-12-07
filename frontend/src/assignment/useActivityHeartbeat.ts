'use client';

import { useEffect } from 'react';

const sampleInterval = 10_000;
const idleAfter = 60_000;
const inputEvents = ['pointerdown', 'keydown', 'wheel', 'touchstart'] as const;

export function useActivityHeartbeat(enabled: boolean, send: (elapsedMillis: number) => Promise<unknown>) {
  useEffect(() => {
    if (!enabled) return;
    let lastInput = performance.now();
    let previousSample = lastInput;
    let foreground = !document.hidden && document.hasFocus();
    let opened = false;
    let sending = false;

    function sample() {
      const now = performance.now();
      const elapsed = Math.min(now, lastInput + idleAfter) - previousSample;
      previousSample = now;
      return foreground && elapsed <= sampleInterval * 1.5 ? Math.max(0, Math.floor(elapsed)) : 0;
    }

    function report(elapsedMillis: number) {
      if (sending) return;
      opened = true;
      sending = true;
      void send(elapsedMillis).catch(() => {}).finally(() => {
        sending = false;
      });
    }

    function input() {
      const now = performance.now();
      if (now - lastInput >= idleAfter) previousSample = now;
      lastInput = now;
    }

    function visibility() {
      const next = !document.hidden && document.hasFocus();
      if (next === foreground) return;
      if (foreground) {
        const elapsed = sample();
        if (elapsed > 0) report(elapsed);
      }
      foreground = next;
      lastInput = previousSample = performance.now();
      if (foreground) report(0);
    }

    if (foreground) report(0);
    const timer = window.setInterval(() => {
      const elapsed = sample();
      if (foreground && (elapsed > 0 || !opened)) report(elapsed);
    }, sampleInterval);
    inputEvents.forEach(event => window.addEventListener(event, input, { passive: true }));
    document.addEventListener('visibilitychange', visibility);
    window.addEventListener('focus', visibility);
    window.addEventListener('blur', visibility);
    return () => {
      window.clearInterval(timer);
      inputEvents.forEach(event => window.removeEventListener(event, input));
      document.removeEventListener('visibilitychange', visibility);
      window.removeEventListener('focus', visibility);
      window.removeEventListener('blur', visibility);
    };
  }, [enabled, send]);

}
