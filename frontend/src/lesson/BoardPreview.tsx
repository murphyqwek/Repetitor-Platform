'use client';

import { CaptureUpdateAction, convertToExcalidrawElements, Excalidraw } from '@excalidraw/excalidraw';
import type { FileId } from '@excalidraw/excalidraw/element/types';
import type { DataURL, ExcalidrawImperativeAPI } from '@excalidraw/excalidraw/types';
import { useEffect, useRef, useState } from 'react';
import type { PDFDocumentLoadingTask } from 'pdfjs-dist';
import '@excalidraw/excalidraw/index.css';

export function BoardPreview() {
  const [board, setBoard] = useState<ExcalidrawImperativeAPI | null>(null);
  const [pageCount, setPageCount] = useState(0);
  const [page, setPage] = useState(1);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const pdf = useRef<PDFDocumentLoadingTask | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const mounted = useRef(false);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      void pdf.current?.destroy();
    };
  }, []);

  function applyRemoteExample() {
    if (!board) return;
    const rectangle = convertToExcalidrawElements([
      { type: 'rectangle', x: 24, y: 24, width: 144, height: 100, strokeColor: '#2563eb' },
    ]);
    board.updateScene({
      elements: [...board.getSceneElementsIncludingDeleted(), ...rectangle],
      captureUpdate: CaptureUpdateAction.NEVER,
    });
  }

  async function openPdf(file: File) {
    if (file.size > 25_000_000) {
      setError('PDF для стенда должен быть не больше 25 МБ.');
      return;
    }
    setBusy(true);
    setError('');
    setPageCount(0);
    try {
      await pdf.current?.destroy();
      const pdfjs = await import('pdfjs-dist');
      const data = await file.arrayBuffer();
      if (!mounted.current) return;
      pdfjs.GlobalWorkerOptions.workerSrc ||= new URL('pdfjs-dist/build/pdf.worker.min.mjs', import.meta.url).toString();
      const task = pdfjs.getDocument({ data });
      pdf.current = task;
      const document = await task.promise;
      setPageCount(document.numPages);
      setPage(1);
    } catch {
      setError('Не удалось открыть PDF.');
    } finally {
      setBusy(false);
    }
  }

  async function insertPdfPage() {
    if (!board || !pdf.current || !Number.isInteger(page) || page < 1 || page > pageCount) return;
    setBusy(true);
    setError('');
    try {
      const source = await (await pdf.current.promise).getPage(page);
      const original = source.getViewport({ scale: 1 });
      const viewport = source.getViewport({ scale: Math.min(2, 4096 / Math.max(original.width, original.height)) });
      const canvas = document.createElement('canvas');
      canvas.width = Math.ceil(viewport.width);
      canvas.height = Math.ceil(viewport.height);
      await source.render({ canvas, viewport }).promise;
      if (!mounted.current) return;

      const id = crypto.randomUUID() as FileId;
      board.addFiles([{ id, dataURL: canvas.toDataURL('image/png') as DataURL, mimeType: 'image/png', created: Date.now() }]);
      const width = Math.min(500, canvas.width);
      const image = convertToExcalidrawElements([
        { type: 'image', x: 24, y: 160, width, height: canvas.height * width / canvas.width, fileId: id, status: 'saved' },
      ]);
      board.updateScene({
        elements: [...board.getSceneElementsIncludingDeleted(), ...image],
        captureUpdate: CaptureUpdateAction.IMMEDIATELY,
      });
    } catch {
      setError('Не удалось добавить страницу PDF на доску.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="lesson-preview-panel" aria-labelledby="lesson-board-title">
      <h2 id="lesson-board-title">Доска</h2>
      <div className="lesson-board-actions">
        <button type="button" onClick={applyRemoteExample} disabled={!board}>Добавить объект вне истории отмены</button>
        <input ref={fileInput} hidden type="file" accept="application/pdf,.pdf" onChange={(event) => {
          const file = event.currentTarget.files?.[0];
          event.currentTarget.value = '';
          if (file) void openPdf(file);
        }} />
        <button type="button" disabled={busy} onClick={() => fileInput.current?.click()}>Открыть PDF</button>
        {pageCount > 0 && <>
          <label>Страница <input type="number" min="1" max={pageCount} value={page || ''}
            onChange={(event) => setPage(event.currentTarget.valueAsNumber)} /> из {pageCount}</label>
          <button type="button" disabled={!board || busy || !Number.isInteger(page) || page < 1 || page > pageCount}
            onClick={() => void insertPdfPage()}>Вставить на доску</button>
        </>}
      </div>
      {busy && <p role="status">Обрабатываем PDF…</p>}
      {error && <p role="alert">{error}</p>}
      <div className="lesson-board-canvas">
        <Excalidraw excalidrawAPI={setBoard} langCode="ru-RU" UIOptions={{ canvasActions: { export: false, saveAsImage: false } }} />
      </div>
    </section>
  );
}
