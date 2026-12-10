'use client';

import { CaptureUpdateAction, Excalidraw, restoreElements } from '@excalidraw/excalidraw';
import '@excalidraw/excalidraw/index.css';
import type { ExcalidrawElement } from '@excalidraw/excalidraw/element/types';
import type { AppState, BinaryFiles, ExcalidrawImperativeAPI } from '@excalidraw/excalidraw/types';
import { useEffect, useRef, useState } from 'react';
import { describe, EducationError, request } from '../education/client';
import { Feedback, Loading } from '../education/controls';

type Scene = { revision: number; elements: ExcalidrawElement[]; files?: BinaryFiles };
type ElementVersion = Pick<ExcalidrawElement, 'version' | 'versionNonce' | 'isDeleted'>;
const rasterImage = /^data:image\/(?:png|jpeg|gif|webp|bmp|x-icon|avif|jfif);base64,/;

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

export function SharedBoard({ path, canEdit }: { path: string; canEdit: boolean }) {
  const [board, setBoard] = useState<ExcalidrawImperativeAPI>();
  const [ready, setReady] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [imageError, setImageError] = useState('');
  const displayed = useRef(new Map<string, ElementVersion>());
  const pending = useRef(new Map<string, ExcalidrawElement>());
  const scheduleSave = useRef<() => void>(() => {});

  useEffect(() => {
    if (!board) return;
    const api = board;
    const lifetime = new AbortController();
    let server: Scene | undefined;
    let timer: ReturnType<typeof setTimeout>;
    let fitted = false;
    let running = false;
    function schedule(delay: number) {
      if (running) return;
      clearTimeout(timer);
      timer = setTimeout(synchronize, delay);
    }
    const saveSoon = () => schedule(150);
    const saveOnTabSwitch = () => {
      if (document.hidden && pending.current.size) schedule(0);
    };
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
      server = { ...response, elements: restored };
      const elements = merge(restored, changes);
      displayed.current = versions(elements);
      if (response.files) api.addFiles(Object.values(response.files));
      api.updateScene({ elements: structuredClone(elements), captureUpdate: CaptureUpdateAction.NEVER });
      const visible = elements.filter(element => !element.isDeleted);
      if (!fitted && visible.length) {
        fitted = true;
        api.scrollToContent(visible, { fitToViewport: true, viewportZoomFactor: 0.85, maxZoom: 1 });
      }
      setReady(true);
    }
    async function synchronize() {
      running = true;
      try {
        if (canEdit && server && pending.current.size) {
          const edits = new Map(pending.current);
          const elements = merge(server.elements, edits);
          const knownFiles = api.getFiles();
          const files: BinaryFiles = {};
          for (const element of elements) {
            if (element.type !== 'image' || element.isDeleted || !element.fileId) continue;
            const file = server.files?.[element.fileId] ?? knownFiles[element.fileId];
            if (file) files[element.fileId] = file;
          }
          try {
            const result = await request<{ revision: number }>(path, 'PUT', { revision: server.revision, elements, files }, lifetime.signal);
            if (lifetime.signal.aborted) return;
            server = { revision: result.revision, elements, files };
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
        running = false;
        if (!lifetime.signal.aborted) schedule(650);
      }
    }
    scheduleSave.current = saveSoon;
    document.addEventListener('visibilitychange', saveOnTabSwitch);
    void synchronize();
    return () => {
      lifetime.abort();
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', saveOnTabSwitch);
      scheduleSave.current = () => {};
    };
  }, [board, path, canEdit]);

  function edited(elements: readonly ExcalidrawElement[], appState: AppState, files: BinaryFiles) {
    if (appState.openSidebar?.name === 'default') board?.updateScene({
      appState: { openSidebar: null }, captureUpdate: CaptureUpdateAction.NEVER,
    });
    if (!ready || !canEdit) return;
    const tracked: ExcalidrawElement[] = [];
    let unsupportedImage = false;
    let changed = false;
    for (const element of elements) {
      if (element.type === 'iframe' || element.type === 'embeddable') continue;
      if (element.type === 'image' && !element.isDeleted) {
        const file = element.fileId && files[element.fileId];
        if (!file) continue;
        if (!rasterImage.test(file.dataURL)) {
          unsupportedImage = true;
          continue;
        }
      }
      const previous = displayed.current.get(element.id);
      if (!sameVersion(previous, element) && (!element.isDeleted || previous || pending.current.has(element.id))) {
        pending.current.set(element.id, structuredClone(element));
        changed = true;
      }
      tracked.push(element);
    }
    displayed.current = versions(tracked);
    setImageError(unsupportedImage ? 'Поддерживаются только растровые изображения. Преобразуйте файл в PNG или JPEG.' : '');
    if (changed) scheduleSave.current();
  }

  return <section className="lesson-shared-board" aria-label="Общая доска">
    {!ready && !error && <Loading />}
    <Feedback message={error || imageError} />
    {notice && <p role="status" className="edu-muted">{notice}</p>}
    <div className="lesson-shared-canvas">
      <Excalidraw langCode="ru-RU" excalidrawAPI={setBoard} onChange={edited}
        viewModeEnabled={!ready || !canEdit} theme="light"
        UIOptions={{ canvasActions: { export: false, saveAsImage: false, clearCanvas: false, loadScene: false } }} />
    </div>
  </section>;
}
