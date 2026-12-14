import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { request } from '../education/client';
import { LessonCall } from './LessonCall';

const boardUrl = '/online-lessons/course/series?date=2026-12-09&view=board';
const livekit = vi.hoisted(() => ({ room: {} }));

vi.mock('livekit-client', () => ({
  Room: class { constructor() { return livekit.room; } },
  RoomEvent: {
    ParticipantConnected: 'ParticipantConnected', ParticipantDisconnected: 'ParticipantDisconnected',
    TrackSubscribed: 'TrackSubscribed', TrackUnsubscribed: 'TrackUnsubscribed', TrackMuted: 'TrackMuted', TrackUnmuted: 'TrackUnmuted',
    LocalTrackPublished: 'LocalTrackPublished', LocalTrackUnpublished: 'LocalTrackUnpublished',
    AudioPlaybackStatusChanged: 'AudioPlaybackStatusChanged', ParticipantNameChanged: 'ParticipantNameChanged',
    Reconnected: 'Reconnected', Disconnected: 'Disconnected',
  },
}));

vi.mock('../education/client', async importOriginal => ({
  ...await importOriginal<typeof import('../education/client')>(),
  request: vi.fn(),
}));

it.each([
  ['/livekit', new URL('/livekit', window.location.origin).href],
  ['wss://calls.example.org', 'wss://calls.example.org/'],
])('connects to the signaling URL %s', async (url, expected) => {
  const connect = vi.fn().mockResolvedValue(undefined);
  livekit.room = { connect, on: vi.fn(), disconnect: vi.fn() };
  vi.mocked(request).mockResolvedValueOnce({ url, token: 'video-grant' });
  render(<LessonCall path="/online-lessons/room/video-token" boardUrl={boardUrl}>Доска</LessonCall>);

  await userEvent.click(screen.getByRole('button', { name: 'Подключиться' }));
  await waitFor(() => expect(connect).toHaveBeenCalledWith(expected, 'video-grant'));
});

it('keeps the opened board mounted when returning to the call and links to the same occurrence', async () => {
  const user = userEvent.setup();
  render(<LessonCall path="/online-lessons/room/video-token" boardUrl={boardUrl}>
    <input aria-label="Черновик доски" />
  </LessonCall>);

  expect(screen.queryByRole('textbox', { name: 'Черновик доски' })).toBeNull();
  expect(screen.getByRole('link', { name: 'Открыть доску в новой вкладке' })).toHaveAttribute('href', boardUrl);
  expect(screen.getByRole('link', { name: 'Открыть доску в новой вкладке' })).toHaveAttribute('target', '_blank');

  await user.click(screen.getByRole('button', { name: 'Доска' }));
  const board = screen.getByRole('textbox', { name: 'Черновик доски' });
  await user.type(board, 'Черновик');
  await user.click(screen.getByRole('button', { name: 'Камеры и экраны' }));
  expect(board).not.toBeVisible();
  expect(screen.getByRole('button', { name: 'Подключиться' })).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Доска' }));
  expect(screen.getByRole('textbox', { name: 'Черновик доски' })).toBe(board);
  expect(board).toHaveValue('Черновик');
});

it('prompts separately for camera and microphone and keeps a chosen device before joining', async () => {
  const stop = vi.fn();
  const getUserMedia = vi.fn()
    .mockRejectedValueOnce(new DOMException('Requested device not found', 'NotFoundError'))
    .mockResolvedValueOnce({ getTracks: () => [{ stop }] });
  const enumerateDevices = vi.fn().mockResolvedValueOnce([])
    .mockResolvedValue([{ kind: 'audioinput', deviceId: 'desk-mic', label: 'Настольный микрофон' }]);
  const media = { enumerateDevices, getUserMedia, addEventListener: vi.fn(), removeEventListener: vi.fn() };
  vi.stubGlobal('navigator', Object.create(navigator, { mediaDevices: { value: media } }));
  const user = userEvent.setup();
  render(<LessonCall path="/online-lessons/room/video-token" boardUrl={boardUrl}>Доска</LessonCall>);

  await user.click(screen.getByRole('button', { name: 'Устройства' }));
  expect(getUserMedia).not.toHaveBeenCalled();
  await user.click(screen.getByRole('button', { name: 'Разрешить доступ к камере' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Камера. Устройство не найдено');
  await user.click(screen.getByRole('button', { name: 'Разрешить доступ к микрофону' }));
  await screen.findByRole('option', { name: 'Настольный микрофон' });
  expect(getUserMedia.mock.calls).toEqual([[{ video: true }], [{ audio: true }]]);
  expect(stop).toHaveBeenCalledOnce();

  await user.selectOptions(screen.getByRole('combobox', { name: 'Микрофон' }), 'desk-mic');
  await waitFor(() => expect(screen.getByRole('combobox', { name: 'Микрофон' })).toHaveValue('desk-mic'));
  await user.click(screen.getByRole('button', { name: 'Закрыть' }));
  await user.click(screen.getByRole('button', { name: 'Устройства' }));
  await waitFor(() => expect(screen.getByRole('combobox', { name: 'Микрофон' })).toHaveValue('desk-mic'));
});
