import { notFound } from 'next/navigation';
import { uuid } from '../../../../education/gateway';
import { OnlineLesson } from '../../../../lesson/OnlineLesson';
import '../../../learn/workspace.css';
import '../../../../lesson/room.css';

export default async function OnlineLessonPage({ params, searchParams }: {
  params: Promise<{ courseId: string; lessonId: string }>;
  searchParams: Promise<{ date?: string | string[]; view?: string | string[] }>;
}) {
  const { courseId, lessonId } = await params;
  const { date, view } = await searchParams;
  if (!uuid.test(courseId) || !uuid.test(lessonId)
      || (date !== undefined && (typeof date !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(date)))) notFound();
  return <OnlineLesson courseId={courseId} lessonId={lessonId} date={date} boardOnly={view === 'board'} />;
}
