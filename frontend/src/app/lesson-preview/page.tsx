import type { Metadata } from 'next';
import { connection } from 'next/server';
import { notFound } from 'next/navigation';
import { LessonPreview } from '../../lesson/LessonPreview';
import './preview.css';

export const metadata: Metadata = { title: 'Стенд онлайн-урока' };

export default async function LessonPreviewPage() {
  await connection();
  if (process.env.LESSON_PREVIEW_ENABLED !== '1') notFound();

  return <LessonPreview />;
}
