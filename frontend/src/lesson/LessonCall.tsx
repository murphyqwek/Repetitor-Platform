'use client';

import { useEffect, useRef, useState } from 'react';
import type { Room, Track } from 'livekit-client';
import { describe, request, useAction } from '../education/client';
import { Feedback } from '../education/controls';

type VideoGrant = { url: string; token: string };
type MediaTrack = { id: string; name: string; local: boolean; track: Track };

function AttachedTrack({ media }: { media: MediaTrack }) {
  const element = useRef<HTMLMediaElement>(null);
  useEffect(() => {
    const target = element.current;
    if (!target) return;
    media.track.attach(target);
    return () => { media.track.detach(target); };
  }, [media.track]);
  if (media.track.kind === 'audio') {
    return media.local ? null : <audio autoPlay ref={node => { element.current = node; }} />;
  }
  return <figure className="lesson-video-tile">
    <video autoPlay playsInline muted={media.local} ref={node => { element.current = node; }} />
    <figcaption>{media.name}</figcaption>
  </figure>;
}

export function LessonCall({ path }: { path: string }) {
  const current = useRef<Room | null>(null);
  const connecting = useRef<AbortController | null>(null);
  const action = useAction();
  const [connected, setConnected] = useState(false);
  const [tracks, setTracks] = useState<MediaTrack[]>([]);
  const [controls, setControls] = useState({ microphone: false, camera: false, screen: false, audio: true });
  const [error, setError] = useState('');

  useEffect(() => () => {
    connecting.current?.abort();
    const room = current.current;
    current.current = null;
    void room?.disconnect();
  }, []);

  function update(room: Room) {
    if (room !== current.current) return;
    const participants = [room.localParticipant, ...room.remoteParticipants.values()];
    setTracks(participants.flatMap(participant => participant.getTrackPublications()
      .filter(publication => publication.track && !publication.isMuted)
      .map(publication => ({
        id: publication.trackSid, track: publication.track!, name: participant.name || 'Участник',
        local: participant === room.localParticipant,
      }))));
    setControls({
      microphone: room.localParticipant.isMicrophoneEnabled,
      camera: room.localParticipant.isCameraEnabled,
      screen: room.localParticipant.isScreenShareEnabled,
      audio: room.canPlaybackAudio,
    });
  }

  function join() {
    setError('');
    void action.run(async () => {
      const attempt = new AbortController();
      connecting.current = attempt;
      const [{ Room, RoomEvent }, grant] = await Promise.all([
        import('livekit-client'),
        request<VideoGrant>(path, 'POST', undefined, attempt.signal),
      ]);
      if (attempt.signal.aborted) return;
      const room = new Room({ adaptiveStream: true, dynacast: true });
      current.current = room;
      const refresh = () => update(room);
      for (const event of [RoomEvent.TrackSubscribed, RoomEvent.TrackUnsubscribed, RoomEvent.TrackMuted,
        RoomEvent.TrackUnmuted, RoomEvent.LocalTrackPublished, RoomEvent.LocalTrackUnpublished,
        RoomEvent.ParticipantDisconnected, RoomEvent.AudioPlaybackStatusChanged]) {
        room.on(event, refresh);
      }
      room.on(RoomEvent.Disconnected, () => {
        if (current.current !== room) return;
        current.current = null;
        setConnected(false);
        setTracks([]);
      });
      try {
        await room.connect(grant.url, grant.token);
        if (attempt.signal.aborted) { await room.disconnect(); return; }
        setConnected(true);
        refresh();
      } catch {
        await room.disconnect();
        if (!attempt.signal.aborted) throw new Error('Не удалось подключиться к видеозвонку. Можно открыть Телемост, если ссылка настроена.');
      }
    });
  }

  async function toggle(kind: 'microphone' | 'camera' | 'screen' | 'audio') {
    const room = current.current;
    if (!room) return;
    setError('');
    try {
      if (kind === 'microphone') await room.localParticipant.setMicrophoneEnabled(!controls.microphone);
      if (kind === 'camera') await room.localParticipant.setCameraEnabled(!controls.camera);
      if (kind === 'screen') await room.localParticipant.setScreenShareEnabled(!controls.screen);
      if (kind === 'audio') await room.startAudio();
      update(room);
    } catch (failure) {
      setError(describe(failure));
    }
  }

  return <section className="lesson-call" aria-label="Видеозвонок">
    <h2>Видеозвонок</h2>
    <Feedback message={error || action.error} />
    {connected ? <>
      <div className="edu-inline lesson-call-controls">
        <button className="edu-button" aria-pressed={controls.microphone}
          onClick={() => void toggle('microphone')}>{controls.microphone ? 'Выключить микрофон' : 'Включить микрофон'}</button>
        <button className="edu-button" aria-pressed={controls.camera}
          onClick={() => void toggle('camera')}>{controls.camera ? 'Выключить камеру' : 'Включить камеру'}</button>
        <button className="edu-button" aria-pressed={controls.screen}
          onClick={() => void toggle('screen')}>{controls.screen ? 'Остановить показ' : 'Показать экран'}</button>
        {!controls.audio && <button className="edu-button" onClick={() => void toggle('audio')}>Включить звук звонка</button>}
        <button className="edu-button" onClick={() => void current.current?.disconnect()}>Выйти из звонка</button>
      </div>
      {tracks.map(media => <AttachedTrack key={media.id} media={media} />)}
    </> : <button className="edu-primary" disabled={action.busy} onClick={join}>
      {action.busy ? 'Подключаем…' : 'Подключиться к видеозвонку'}
    </button>}
  </section>;
}
