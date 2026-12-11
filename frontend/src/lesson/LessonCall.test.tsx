import { act, render, screen, waitFor, within } from '@testing-library/react';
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
    AudioPlaybackStatusChanged: 'AudioPlaybackStatusChanged', ParticipantNameChanged: 'ParticipantNameChanged',
    Reconnected: 'Reconnected', Disconnected: 'Disconnected',
  },
}));

vi.mock('../education/client', async importOriginal => ({
  ...await importOriginal<typeof import('../education/client')>(),
  request: vi.fn(),
}));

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

it('shows cameras for all participants, including the local student, while a screen is shared', async () => {
  const user = userEvent.setup();
  const track = () => ({ kind: 'video', attach: vi.fn(), detach: vi.fn() });
  const teacherCamera = { track: track(), trackSid: 'teacher-camera', source: 'camera', isMuted: false };
  const studentCamera = { track: track(), trackSid: 'student-camera', source: 'camera', isMuted: false };
  const peerCamera = { track: track(), trackSid: 'peer-camera', source: 'camera', isMuted: false };
  const display = { track: track(), trackSid: 'screen', source: 'screen_share', isMuted: false };
  const teacher = { identity: teacherId, name: 'Учитель', isMicrophoneEnabled: true, getTrackPublications: () => [teacherCamera] };
  const student = { identity: 'student', name: 'Ученик', isMicrophoneEnabled: false, getTrackPublications: () => [studentCamera, display] };
  const peer = { identity: 'peer', name: 'Одноклассник', isMicrophoneEnabled: false, getTrackPublications: () => [peerCamera] };
  const events = new Map<string, () => void>();
  const remoteParticipants = new Map([[peer.identity, peer]]);
  livekit.room = {
    state: 'connected', canPlaybackAudio: true, localParticipant: student, remoteParticipants,
    connect: vi.fn(), disconnect: vi.fn(), on: (event: string, handler: () => void) => events.set(event, handler),
  };
  vi.mocked(request).mockResolvedValueOnce({ url: 'ws://localhost:7880', token: 'test' });
  render(<LessonCall path="/online-lessons/room/video-token" boardUrl={boardUrl}>Доска</LessonCall>);
  await user.click(screen.getByRole('button', { name: 'Подключиться' }));
  expect(await screen.findByText('Ученик · демонстрация')).toBeVisible();
  expect(screen.getByLabelText('Камера: Ученик')).toHaveProperty('muted', true);
  expect(screen.getByLabelText('Камера: Одноклассник')).toBeVisible();
  const ownTile = screen.getByText('Ученик (вы)').closest('li')!;
  expect(within(ownTile).getByRole('img', { name: 'Микрофон выключен' })).toBeVisible();

  await user.click(screen.getByRole('button', { name: 'Доска' }));
  await act(() => {
    remoteParticipants.set(teacherId, teacher);
    events.get('ParticipantConnected')?.();
  });
  await user.click(screen.getByRole('button', { name: 'Камеры и экраны' }));
  expect(screen.getByLabelText('Камера: Учитель')).toBeVisible();
  expect(screen.getByText('Ученик · демонстрация')).toBeVisible();
  const teacherTile = screen.getByText('Учитель').closest('li')!;
  expect(within(teacherTile).getByRole('img', { name: 'Микрофон включён' })).toBeVisible();
  await act(() => {
    teacherCamera.isMuted = true;
    teacher.isMicrophoneEnabled = false;
    events.get('TrackMuted')?.();
  });
  expect(screen.queryByLabelText('Камера: Учитель')).toBeNull();
  expect(within(teacherTile).getByRole('img', { name: 'Микрофон выключен' })).toBeVisible();
});

it('shows who is in the call without media and updates count and raised hands on the board', async () => {
  const user = userEvent.setup();
  const localParticipant = { identity: teacherId, name: 'Анна', getTrackPublications: () => [] };
  const student = { identity: 'student', name: 'Илья', getTrackPublications: () => [] };
  const remoteParticipants = new Map<string, typeof student>();
  const events = new Map<string, () => void>();
  livekit.room = {
    state: 'connected', canPlaybackAudio: true, localParticipant, remoteParticipants,
    connect: vi.fn(), disconnect: vi.fn(), on: (event: string, handler: () => void) => events.set(event, handler),
  };
  vi.mocked(request).mockResolvedValueOnce({ url: 'ws://localhost:7880', token: 'test' });
  const lesson = (raisedHands: { studentId: string; displayName: string }[]) =>
    <LessonCall path="/online-lessons/room/video-token" boardUrl={boardUrl} raisedHands={raisedHands}>Доска</LessonCall>;
  const { rerender } = render(lesson([]));
  expect(screen.getByText('Вы ещё не подключились к звонку')).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Подключиться' }));
  expect(await screen.findByText('Участников в звонке: 1')).toBeVisible();
  expect(screen.getByText('Анна (вы)')).toBeVisible();
  await act(() => {
    remoteParticipants.set(student.identity, student);
    events.get('ParticipantConnected')?.();
  });
  expect(screen.getByText('Участников в звонке: 2')).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Доска' }));
  rerender(lesson([{ studentId: 'student', displayName: 'Илья' }]));
  const participants = within(screen.getByRole('list', { name: 'Участники звонка' }));
  expect(within(participants.getByText('Илья').closest('li')!).getByRole('img', { name: 'Рука поднята' })).toBeVisible();
  rerender(lesson([]));
  expect(participants.queryByRole('img', { name: 'Рука поднята' })).not.toBeInTheDocument();
  await act(() => {
    remoteParticipants.delete(student.identity);
    events.get('ParticipantDisconnected')?.();
  });
  expect(screen.getByText('Участников в звонке: 1')).toBeVisible();
  expect(participants.queryByText('Илья')).not.toBeInTheDocument();
});
