'use client';

import { useEffect, useRef, useState } from 'react';
import type { LocalTrack } from 'livekit-client';

export function DevicePreview() {
  const video = useRef<HTMLVideoElement>(null);
  const tracks = useRef<LocalTrack[]>([]);
  const request = useRef(0);
  const [state, setState] = useState<'idle' | 'loading' | 'ready' | 'error'>('idle');

  function releaseTracks() {
    request.current += 1;
    for (const track of tracks.current) {
      track.detach();
      track.stop();
    }
    tracks.current = [];
  }

  useEffect(() => releaseTracks, []);

  async function start() {
    const currentRequest = ++request.current;
    setState('loading');
    try {
      const { createLocalTracks } = await import('livekit-client');
      if (currentRequest !== request.current) return;
      const localTracks = await createLocalTracks({ audio: true, video: true });
      if (currentRequest !== request.current) {
        localTracks.forEach((track) => track.stop());
        return;
      }
      tracks.current = localTracks;
      const camera = localTracks.find((track) => track.kind === 'video');
      if (camera && video.current) camera.attach(video.current);
      setState('ready');
    } catch {
      if (currentRequest === request.current) {
        releaseTracks();
        setState('error');
      }
    }
  }

  return (
    <section className="lesson-preview-panel" aria-labelledby="lesson-device-title">
      <h2 id="lesson-device-title">Камера и микрофон</h2>
      <div className="lesson-device-frame">
        <video ref={video} autoPlay playsInline muted aria-hidden={state !== 'ready'} aria-label="Локальное видео с камеры" />
        {state !== 'ready' && <span>Камера выключена</span>}
      </div>
      {state === 'ready' ? (
        <>
          <p role="status">Камера и микрофон доступны.</p>
          <button type="button" onClick={() => { releaseTracks(); setState('idle'); }}>Остановить</button>
        </>
      ) : (
        <button type="button" disabled={state === 'loading'} onClick={() => void start()}>
          {state === 'loading' ? 'Ожидаем доступ…' : 'Проверить устройства'}
        </button>
      )}
      {state === 'error' && <p role="alert">Не удалось включить камеру или микрофон. Проверьте доступ к устройствам в браузере.</p>}
    </section>
  );
}
