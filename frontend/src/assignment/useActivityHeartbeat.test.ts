import { act, renderHook } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { useActivityHeartbeat } from './useActivityHeartbeat';

it('counts foreground time, pauses in a hidden tab and stops sampling when idle', async () => {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'performance'] });
  const visibility = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
  const focus = vi.spyOn(document, 'hasFocus').mockReturnValue(true);
  const send = vi.fn(async (_elapsed: number) => {});
  const { unmount } = renderHook(() => useActivityHeartbeat(true, send));
  const advance = (millis: number) => act(() => vi.advanceTimersByTimeAsync(millis));
  const setHidden = (hidden: boolean) => {
    visibility.mockReturnValue(hidden);
    act(() => document.dispatchEvent(new Event('visibilitychange')));
  };

  try {
    await advance(10_000);
    expect(send.mock.calls).toEqual([[0], [10_000]]);
    setHidden(true);
    await advance(20_000);
    expect(send).toHaveBeenCalledTimes(2);
    setHidden(false);
    await advance(60_000);
    expect(send.mock.calls.slice(2)).toEqual([[0], ...Array.from({ length: 6 }, () => [10_000])]);
    await advance(20_000);
    expect(send).toHaveBeenCalledTimes(9);
  } finally {
    unmount();
    visibility.mockRestore();
    focus.mockRestore();
    vi.useRealTimers();
  }
});
