'use client';

import { ExternalLink, Eye, EyeOff, Mic, MicOff, MonitorUp, PhoneOff, SlidersHorizontal, Video, VideoOff, Volume2, Presentation } from 'lucide-react';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import type { Room, Track } from 'livekit-client';
import { request, useAction } from '../education/client';
import { Feedback } from '../education/controls';
import { LessonDevices, mediaError, type InputKind, type SelectedInputs } from './LessonDevices';

type VideoGrant = { url: string; token: string };
type TeacherCamera = { name: string; local: boolean; track: Track };
type ScreenView = { id: string; name: string; track: Track };
type CallView = {
  teacherCamera?: TeacherCamera;
  screens: ScreenView[];
  audioTracks: { id: string; track: Track }[];
  microphone: boolean; camera: boolean; screen: boolean; audio: boolean;
};

function AttachedTrack({ track, local }: { track: Track; local?: boolean }) {
  const element = useRef<HTMLMediaElement | null>(null);
  useEffect(() => {
    const target = element.current;
    if (!target) return;
    track.attach(target);
    return () => { track.detach(target); };
  }, [track]);
  return track.kind === 'audio'
    ? <audio autoPlay ref={node => { element.current = node; }} />
    : <video autoPlay playsInline muted={local} ref={node => { element.current = node; }} />;
}

export function LessonCall({ path, teacherId, boardUrl, children }: {
  path?: string; teacherId: string; boardUrl: string; children: ReactNode;
}) {
  const current = useRef<Room | null>(null);
  const connecting = useRef<AbortController | null>(null);
  const action = useAction();
  const [call, setCall] = useState<CallView>();
  const [boardOpen, setBoardOpen] = useState(!path);
  const [boardMounted, setBoardMounted] = useState(!path);
  const [teacherCameraHidden, setTeacherCameraHidden] = useState(false);
  const [settings, setSettings] = useState(false);
  const [selected, setSelected] = useState<SelectedInputs>({});
  const [mediaBusy, setMediaBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => () => {
    connecting.current?.abort();
    const room = current.current;
    current.current = null;
    void room?.disconnect();
  }, []);

  function update(room: Room) {
    if (room !== current.current || room.state !== 'connected') return;
    const participants = [room.localParticipant, ...room.remoteParticipants.values()];
    const screens: ScreenView[] = [];
    const audioTracks: CallView['audioTracks'] = [];
    let teacherCamera: TeacherCamera | undefined;
    for (const participant of participants) {
      const local = participant === room.localParticipant;
      const name = participant.name || (local ? 'Вы' : 'Участник');
      for (const publication of participant.getTrackPublications()) {
        const { track, trackSid, source, isMuted } = publication;
        if (!track || isMuted) continue;
        if (source === 'screen_share') screens.push({ id: trackSid, name, track });
        else if (source === 'camera' && participant.identity === teacherId) teacherCamera = { name, local, track };
        else if (!local && track.kind === 'audio') audioTracks.push({ id: trackSid, track });
      }
    }
    setCall({
      teacherCamera, screens, audioTracks,
      microphone: room.localParticipant.isMicrophoneEnabled,
      camera: room.localParticipant.isCameraEnabled,
      screen: room.localParticipant.isScreenShareEnabled,
      audio: room.canPlaybackAudio,
    });
  }

  function join() {
    if (!path || current.current || connecting.current) return;
    setError('');
    const attempt = new AbortController();
    connecting.current = attempt;
    void action.run(async () => {
      try {
        const [{ Room, RoomEvent }, grant] = await Promise.all([
          import('livekit-client'),
          request<VideoGrant>(path, 'POST', undefined, attempt.signal),
        ]);
        if (attempt.signal.aborted) return;
        const room = new Room({
          adaptiveStream: true, dynacast: true,
          audioCaptureDefaults: selected.audioinput ? { deviceId: { exact: selected.audioinput } } : undefined,
          videoCaptureDefaults: selected.videoinput ? { deviceId: { exact: selected.videoinput } } : undefined,
        });
        current.current = room;
        const refresh = () => update(room);
        for (const event of [RoomEvent.ParticipantConnected, RoomEvent.ParticipantDisconnected, RoomEvent.TrackSubscribed,
          RoomEvent.TrackUnsubscribed, RoomEvent.TrackMuted, RoomEvent.TrackUnmuted, RoomEvent.LocalTrackPublished,
          RoomEvent.LocalTrackUnpublished, RoomEvent.AudioPlaybackStatusChanged, RoomEvent.Reconnected]) room.on(event, refresh);
        room.on(RoomEvent.Disconnected, () => {
          if (current.current !== room) return;
          current.current = null;
          setCall(undefined);
        });
        try {
          await room.connect(grant.url, grant.token);
          if (!attempt.signal.aborted) refresh();
        } catch {
          if (current.current === room) current.current = null;
          await room.disconnect();
          if (!attempt.signal.aborted) throw new Error('Не удалось подключиться к видеозвонку. Попробуйте ещё раз или откройте Телемост.');
        }
      } finally {
        if (connecting.current === attempt) connecting.current = null;
      }
    });
  }

  async function changeInput(kind: InputKind, deviceId: string) {
    const room = current.current;
    if (room && !await room.switchActiveDevice(kind, deviceId || 'default', Boolean(deviceId))) {
      throw new DOMException('Device not found', 'NotFoundError');
    }
    setSelected(previous => ({ ...previous, [kind]: deviceId }));
  }

  async function toggle(kind: 'microphone' | 'camera' | 'screen' | 'audio') {
    const room = current.current;
    if (!room || mediaBusy) return;
    setError('');
    setMediaBusy(true);
    try {
      if (kind === 'microphone') await room.localParticipant.setMicrophoneEnabled(!room.localParticipant.isMicrophoneEnabled);
      if (kind === 'camera') await room.localParticipant.setCameraEnabled(!room.localParticipant.isCameraEnabled);
      if (kind === 'screen') await room.localParticipant.setScreenShareEnabled(!room.localParticipant.isScreenShareEnabled);
      if (kind === 'audio') await room.startAudio();
      update(room);
    } catch (failure) {
      const labels = { microphone: 'Микрофон', camera: 'Камера', screen: 'Демонстрация экрана', audio: 'Звук звонка' };
      setError(kind === 'screen' && failure instanceof DOMException && failure.name === 'NotAllowedError'
        ? 'Показ экрана отменён или заблокирован браузером.' : mediaError(failure, labels[kind]));
    } finally { setMediaBusy(false); }
  }

  function leave() {
    const room = current.current;
    current.current = null;
    setCall(undefined);
    setError('');
    void room?.disconnect();
  }

  const showScreens = Boolean(call?.screens.length);
  const teacherCamera = call?.teacherCamera;
  const teacherCameraLabel = teacherCameraHidden ? 'Показать камеру преподавателя' : 'Скрыть камеру преподавателя';
  const microphoneLabel = call?.microphone ? 'Выключить микрофон' : 'Включить микрофон';
  const cameraLabel = call?.camera ? 'Выключить камеру' : 'Включить камеру';
  const screenLabel = call?.screen ? 'Остановить показ экрана' : 'Показать экран';

  return <section className="lesson-call" aria-label="Комната занятия">
    <div className="lesson-stage">
      <div className="lesson-stage-video" data-sharing={showScreens || undefined} hidden={boardOpen} aria-label="Камеры и экраны">
        {call && showScreens && <div className="lesson-screen-grid">{call.screens.map(screen =>
          <figure className="lesson-screen" key={screen.id}>
            <AttachedTrack track={screen.track} local />
            <figcaption className="lesson-person-label">{screen.name} · демонстрация</figcaption>
          </figure>)}</div>}
        {teacherCamera && !teacherCameraHidden && <figure className="lesson-teacher-camera" aria-label="Камера преподавателя">
          <AttachedTrack track={teacherCamera.track} local={teacherCamera.local} />
          <figcaption className="lesson-person-label">{teacherCamera.name}</figcaption>
        </figure>}
      </div>
      {boardMounted && <div className="lesson-stage-board" hidden={!boardOpen}>{children}</div>}
      {call?.audioTracks.map(({ id, track }) => <AttachedTrack key={id} track={track} />)}
    </div>

    <Feedback message={error || (!call ? action.error : '')} />
    <div className="lesson-toolbar" role="group" aria-label="Управление занятием">
      <div className="lesson-tool-group">
        {call && <>
          <button type="button" className="lesson-tool lesson-icon-tool" aria-pressed={call.microphone}
            aria-label={microphoneLabel} title={microphoneLabel} disabled={mediaBusy} onClick={() => void toggle('microphone')}>
            {call.microphone ? <Mic aria-hidden="true" /> : <MicOff aria-hidden="true" />}
          </button>
          <button type="button" className="lesson-tool lesson-icon-tool" aria-pressed={call.camera}
            aria-label={cameraLabel} title={cameraLabel} disabled={mediaBusy} onClick={() => void toggle('camera')}>
            {call.camera ? <Video aria-hidden="true" /> : <VideoOff aria-hidden="true" />}
          </button>
        </>}
        {path && <button type="button" className="lesson-tool" disabled={action.busy} onClick={() => setSettings(true)}>
          <SlidersHorizontal aria-hidden="true" /> Устройства
        </button>}
      </div>
      <div className="lesson-tool-group lesson-tool-content">
        {call && <button type="button" className="lesson-tool" aria-pressed={call.screen}
          disabled={mediaBusy} onClick={() => void toggle('screen')}>
          <MonitorUp aria-hidden="true" /> {screenLabel}
        </button>}
        {!boardOpen && teacherCamera && <button type="button" className="lesson-tool lesson-icon-tool"
          aria-label={teacherCameraLabel} title={teacherCameraLabel} onClick={() => setTeacherCameraHidden(previous => !previous)}>
          {teacherCameraHidden ? <EyeOff aria-hidden="true" /> : <Eye aria-hidden="true" />}
        </button>}
        <button type="button" className="lesson-tool" aria-pressed={boardOpen} onClick={() => {
          setBoardMounted(true);
          setBoardOpen(!boardOpen);
        }}><Presentation aria-hidden="true" /> {boardOpen ? 'Камеры и экраны' : 'Доска'}</button>
        <a className="lesson-tool lesson-icon-tool" href={boardUrl} target="_blank" rel="noopener noreferrer"
          aria-label="Открыть доску в новой вкладке" title="Открыть доску в новой вкладке">
          <ExternalLink aria-hidden="true" />
        </a>
      </div>
      <div className="lesson-tool-group lesson-tool-call">
        {call ? <>
          {!call.audio && <button type="button" className="lesson-tool" onClick={() => void toggle('audio')}>
            <Volume2 aria-hidden="true" /> Включить звук
          </button>}
          <button type="button" className="lesson-tool lesson-tool-leave" onClick={leave}>
            <PhoneOff aria-hidden="true" /> Выйти из звонка
          </button>
        </> : path && <button type="button" className="lesson-tool lesson-tool-join" disabled={action.busy} onClick={join}>
          <Video aria-hidden="true" /> {action.busy ? 'Подключаем…' : 'Подключиться'}
        </button>}
      </div>
    </div>
    {settings && <LessonDevices selected={selected} change={changeInput} close={() => setSettings(false)} />}
  </section>;
}
