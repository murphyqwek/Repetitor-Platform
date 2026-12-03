import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, expect, it, vi } from 'vitest';
import { createLocalTracks, type LocalTrack } from 'livekit-client';
import { DevicePreview } from './DevicePreview';

vi.mock('livekit-client', () => ({ createLocalTracks: vi.fn() }));

const createTracks = vi.mocked(createLocalTracks);

beforeEach(() => createTracks.mockReset());

it('releases camera and microphone when the user stops the preview', async () => {
  const camera = { kind: 'video', attach: vi.fn(), detach: vi.fn(), stop: vi.fn() };
  const microphone = { kind: 'audio', detach: vi.fn(), stop: vi.fn() };
  createTracks.mockResolvedValue([camera, microphone] as unknown as LocalTrack[]);
  const user = userEvent.setup();
  render(<DevicePreview />);

  await user.click(screen.getByRole('button', { name: 'Проверить устройства' }));
  expect(await screen.findByRole('status')).toHaveTextContent('Камера и микрофон доступны');
  expect(camera.attach).toHaveBeenCalledWith(screen.getByLabelText('Локальное видео с камеры'));

  await user.click(screen.getByRole('button', { name: 'Остановить' }));
  expect(camera.stop).toHaveBeenCalledOnce();
  expect(microphone.stop).toHaveBeenCalledOnce();
});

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
