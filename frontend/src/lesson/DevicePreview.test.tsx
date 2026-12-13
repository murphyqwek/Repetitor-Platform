import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, expect, it, vi } from 'vitest';
import { createLocalTracks, type LocalTrack } from 'livekit-client';
import { DevicePreview } from './DevicePreview';

vi.mock('livekit-client', () => ({ createLocalTracks: vi.fn() }));

const createTracks = vi.mocked(createLocalTracks);

beforeEach(() => createTracks.mockReset());

it('releases a camera opened after the preview was unmounted', async () => {
  const camera = { kind: 'video', attach: vi.fn(), stop: vi.fn() };
  let resolveTracks!: (tracks: LocalTrack[]) => void;
  const pending = new Promise<LocalTrack[]>((resolve) => { resolveTracks = resolve; });
  createTracks.mockReturnValue(pending);
  const user = userEvent.setup();
  const view = render(<DevicePreview />);

  await user.click(screen.getByRole('button', { name: 'Проверить устройства' }));
  await waitFor(() => expect(createTracks).toHaveBeenCalledOnce());
  view.unmount();
  resolveTracks([camera] as unknown as LocalTrack[]);

  await waitFor(() => expect(camera.stop).toHaveBeenCalledOnce());
  expect(camera.attach).not.toHaveBeenCalled();
});
