'use client';

import dynamic from 'next/dynamic';
import { DevicePreview } from './DevicePreview';

const BoardPreview = dynamic(() => import('./BoardPreview').then((module) => module.BoardPreview), {
  ssr: false,
  loading: () => <p role="status">Загружаем доску…</p>,
});

export function LessonPreview() {
  return (
    <main className="lesson-preview">
      <header>
        <h1>Стенд онлайн-урока</h1>
        <p>Доска, PDF и проверка устройств работают локально в этой вкладке.</p>
      </header>
      <div className="lesson-preview-grid">
        <BoardPreview />
        <DevicePreview />
      </div>
    </main>
  );
}
