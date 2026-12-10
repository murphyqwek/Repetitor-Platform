import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { request } from '../education/client';
import { LessonCall } from './LessonCall';

const boardUrl = '/online-lessons/course/series?date=2026-12-09&view=board';
const teacherId = 'teacher';
const livekit = vi.hoisted(() => ({ room: {} }));

vi.mock('livekit-client', () => ({
  Room: class { constructor() { return livekit.room; } },
  RoomEvent: {
    ParticipantConnected: 'ParticipantConnected', ParticipantDisconnected: 'ParticipantDisconnected',
    TrackSubscribed: 'TrackSubscribed', TrackUnsubscribed: 'TrackUnsubscribed', TrackMuted: 'TrackMuted', TrackUnmuted: 'TrackUnmuted',
    LocalTrackPublished: 'LocalTrackPublished', LocalTrackUnpublished: 'LocalTrackUnpublished',
    AudioPlaybackStatusChanged: 'AudioPlaybackStatusChanged', Reconnected: 'Reconnected', Disconnected: 'Disconnected',
  },
}));

vi.mock('../education/client', async importOriginal => ({
  ...await importOriginal<typeof import('../education/client')>(),
  request: vi.fn(),
}));

it('keeps the opened board mounted when returning to the call and links to the same occurrence', async () => {
  const user = userEvent.setup();
  render(<LessonCall path="/online-lessons/room/video-token" teacherId={teacherId} boardUrl={boardUrl}>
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
  render(<LessonCall path="/online-lessons/room/video-token" teacherId={teacherId} boardUrl={boardUrl}>Доска</LessonCall>);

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

it('shows only a live teacher camera and lets the viewer hide it while a screen is shared', async () => {
  const user = userEvent.setup();
  const track = () => ({ kind: 'video', attach: vi.fn(), detach: vi.fn() });
  const teacherCamera = { track: track(), trackSid: 'teacher-camera', source: 'camera', isMuted: false };
  const studentCamera = { track: track(), trackSid: 'student-camera', source: 'camera', isMuted: false };
  const display = { track: track(), trackSid: 'screen', source: 'screen_share', isMuted: false };
  const teacher = { identity: teacherId, name: 'Учитель', getTrackPublications: () => [teacherCamera] };
  const student = { identity: 'student', name: 'Ученик', getTrackPublications: () => [studentCamera, display] };
  const events = new Map<string, () => void>();
  const remoteParticipants = new Map<string, typeof teacher>();
  livekit.room = {
    state: 'connected', canPlaybackAudio: true, localParticipant: student, remoteParticipants,
    connect: vi.fn(), disconnect: vi.fn(), on: (event: string, handler: () => void) => events.set(event, handler),
  };
  vi.mocked(request).mockResolvedValueOnce({ url: 'ws://localhost:7880', token: 'test' });
  render(<LessonCall path="/online-lessons/room/video-token" teacherId={teacherId} boardUrl={boardUrl}>Доска</LessonCall>);
  await user.click(screen.getByRole('button', { name: 'Подключиться' }));
  expect(await screen.findByText('Ученик · демонстрация')).toBeVisible();
  expect(screen.queryByRole('figure', { name: 'Камера преподавателя' })).toBeNull();
  expect(studentCamera.track.attach).not.toHaveBeenCalled();

  await user.click(screen.getByRole('button', { name: 'Доска' }));
  await act(() => {
    remoteParticipants.set(teacherId, teacher);
    events.get('ParticipantConnected')?.();
  });
  await user.click(screen.getByRole('button', { name: 'Камеры и экраны' }));
  expect(screen.getByRole('figure', { name: 'Камера преподавателя' })).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Скрыть камеру преподавателя' }));
  expect(screen.queryByRole('figure', { name: 'Камера преподавателя' })).toBeNull();
  expect(screen.getByText('Ученик · демонстрация')).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Показать камеру преподавателя' }));
  expect(screen.getByRole('figure', { name: 'Камера преподавателя' })).toBeVisible();

  await act(() => {
    teacherCamera.isMuted = true;
    events.get('TrackMuted')?.();
  });
  expect(screen.queryByRole('figure', { name: 'Камера преподавателя' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Показать камеру преподавателя' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Скрыть камеру преподавателя' })).toBeNull();
});
