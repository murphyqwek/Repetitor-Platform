'use client';

import { CaptureUpdateAction, Excalidraw, restoreElements } from '@excalidraw/excalidraw';
import '@excalidraw/excalidraw/index.css';
import type { ExcalidrawElement } from '@excalidraw/excalidraw/element/types';
import type { ExcalidrawImperativeAPI } from '@excalidraw/excalidraw/types';
import { useEffect, useRef, useState } from 'react';
import { describe, EducationError, request } from '../education/client';
import { Feedback, Loading } from '../education/controls';

type Scene = { revision: number; elements: ExcalidrawElement[] };
type ElementVersion = Pick<ExcalidrawElement, 'version' | 'versionNonce' | 'isDeleted'>;

function elementsById(elements: readonly ExcalidrawElement[]) {
  return new Map(elements.map(element => [element.id, element]));
}

function versions(elements: readonly ExcalidrawElement[]) {
  return new Map(elements.map(({ id, version, versionNonce, isDeleted }) =>
    [id, { version, versionNonce, isDeleted }] as const));
}

function sameVersion(first?: ElementVersion, second?: ElementVersion) {
  return first === second || (!!first && !!second && first.version === second.version
    && first.versionNonce === second.versionNonce && first.isDeleted === second.isDeleted);
}

function merge(elements: ExcalidrawElement[], changes: Map<string, ExcalidrawElement>) {
  const result = elementsById(elements);
  changes.forEach((element, id) => result.set(id, element));
  return [...result.values()].sort((a, b) => (a.index || '') < (b.index || '') ? -1 : (a.index || '') > (b.index || '') ? 1 : 0);
}

export function SharedBoard({ path }: { path: string }) {
  const [board, setBoard] = useState<ExcalidrawImperativeAPI>();
  const [ready, setReady] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const displayed = useRef(new Map<string, ElementVersion>());
  const pending = useRef(new Map<string, ExcalidrawElement>());

  useEffect(() => {
    if (!board) return;
    const api = board;
    const lifetime = new AbortController();
    let server: Scene | undefined;
    let timer: ReturnType<typeof setTimeout>;
    async function read() {
      const before = server;
      const response = await request<Scene | undefined>(path + (before ? `?revision=${before.revision}` : ''),
        'GET', undefined, lifetime.signal);
      if (!response || lifetime.signal.aborted) return;
      const restored = restoreElements(response.elements, null);
      const old = elementsById(before?.elements ?? []);
      const received = elementsById(restored);
      const changes = pending.current;
      changes.forEach((local, id) => {
        const remote = received.get(id);
        if (sameVersion(remote, local)) changes.delete(id);
        else if (!sameVersion(remote, old.get(id))) {
          changes.delete(id);
          setNotice('Один из объектов одновременно изменили в другой вкладке. Загружена версия с сервера.');
        }
      });
      server = { revision: response.revision, elements: restored };
      const elements = merge(restored, changes);
      displayed.current = versions(elements);
      api.updateScene({ elements: structuredClone(elements), captureUpdate: CaptureUpdateAction.NEVER });
      setReady(true);
    }
    async function synchronize() {
      try {
        if (server && pending.current.size) {
          const edits = new Map(pending.current);
          const elements = merge(server.elements, edits);
          try {
            const result = await request<{ revision: number }>(path, 'PUT', { revision: server.revision, elements }, lifetime.signal);
            if (lifetime.signal.aborted) return;
            server = { revision: result.revision, elements };
            edits.forEach((element, id) => {
              if (sameVersion(pending.current.get(id), element)) pending.current.delete(id);
            });
          } catch (failure) {
            if (!(failure instanceof EducationError) || failure.status !== 409) throw failure;
          }
        }
        if (!lifetime.signal.aborted) {
          await read();
          setError('');
        }
      } catch (failure) {
        if (!lifetime.signal.aborted) setError(describe(failure));
      } finally {
        if (!lifetime.signal.aborted) timer = setTimeout(synchronize, 650);
      }
    }
    void synchronize();
    return () => { lifetime.abort(); clearTimeout(timer); };
  }, [board, path]);

  function edited(elements: readonly ExcalidrawElement[]) {
    if (!ready) return;
    for (const element of elements) {
      if (['image', 'iframe', 'embeddable'].includes(element.type)) continue;
      if (!sameVersion(displayed.current.get(element.id), element)) pending.current.set(element.id, structuredClone(element));
    }
    displayed.current = versions(elements);
  }

  return <section className="lesson-shared-board" aria-label="Общая доска">
    <h2>Общая доска</h2>
    {!ready && !error && <Loading />}
    <Feedback message={error} />
    {notice && <p role="status" className="edu-muted">{notice}</p>}
    <div className="lesson-shared-canvas">
      <Excalidraw langCode="ru-RU" excalidrawAPI={setBoard} onChange={edited}
        viewModeEnabled={!ready} theme="light"
        UIOptions={{ tools: { image: false }, canvasActions: { export: false, saveAsImage: false, clearCanvas: false, loadScene: false } }} />
    </div>
  </section>;
}
