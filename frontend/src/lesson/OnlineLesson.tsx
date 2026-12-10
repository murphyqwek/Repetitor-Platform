'use client';

import dynamic from 'next/dynamic';
import Link from 'next/link';
import { ArrowLeft, ExternalLink, Hand } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { clock, describe, displayDay, EducationError, request, useAction } from '../education/client';
import { Actions, Feedback, Loading, Modal } from '../education/controls';
import { LessonCall } from './LessonCall';

const Board = dynamic(() => import('./SharedBoard').then(module => module.SharedBoard), {
  ssr: false,
  loading: () => <Loading />,
});

type Room = {
  id: string | null;
  teacherId: string;
  courseTitle: string;
  meetingUrl: string | null;
  startsAt: string;
  endsAt: string;
  status: 'SCHEDULED' | 'ACTIVE' | 'COMPLETED';
  canStart: boolean;
  canFinish: boolean;
  videoConfigured: boolean;
  canEditBoard: boolean;
  canRaiseHand: boolean;
  handRaised: boolean;
  raisedHands: { studentId: string; displayName: string }[];
};

const root = '/online-lessons';

export function OnlineLesson({ courseId, lessonId, date, boardOnly = false }: {
  courseId: string; lessonId: string; date?: string; boardOnly?: boolean;
}) {
  const [room, setRoom] = useState<Room>();
  const [error, setError] = useState('');
  const [confirmFinish, setConfirmFinish] = useState(false);
  const operation = useAction();
  const handAction = useAction();
  const mutation = useRef(0);

  const ref = useMemo(() => date
    ? { courseId, lessonType: 'RECURRING', seriesId: lessonId, originalDate: date }
    : { courseId, lessonType: 'SINGLE', singleLessonId: lessonId }, [courseId, lessonId, date]);
  const lessonUrl = `${root}/${courseId}/${lessonId}`;
  const boardUrl = `${lessonUrl}?${new URLSearchParams(date ? { date, view: 'board' } : { view: 'board' })}`;

  useEffect(() => {
    const lifetime = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function refresh() {
      const observedMutation = mutation.current;
      try {
        const result = await request<Room>(root + '/resolve', 'POST', ref, lifetime.signal);
        if (lifetime.signal.aborted || observedMutation !== mutation.current) return;
        setRoom(result);
        setError('');
      } catch (failure) {
        if (lifetime.signal.aborted || observedMutation !== mutation.current) return;
        if (failure instanceof EducationError && [401, 403, 404].includes(failure.status)) setRoom(undefined);
        setError(describe(failure));
      } finally {
        if (!lifetime.signal.aborted) timer = setTimeout(refresh, 3000);
      }
    }
    void refresh();
    return () => { lifetime.abort(); clearTimeout(timer); };
  }, [ref]);

  function change(action: 'start' | 'finish') {
    void operation.run(async () => {
      mutation.current += 1;
      try {
        const result = action === 'start'
          ? await request<Room>(root + '/start', 'POST', ref)
          : await request<Room>(`${root}/${room?.id}/finish`, 'POST');
        setRoom(result);
        setError('');
        setConfirmFinish(false);
      } finally {
        mutation.current += 1;
      }
    });
  }

  function toggleHand() {
    if (!room?.canRaiseHand || !room.id) return;
    void handAction.run(async () => {
      mutation.current += 1;
      try {
        setRoom(await request<Room>(`${root}/${room.id}/hand`, 'PUT', !room.handRaised));
      } finally {
        mutation.current += 1;
      }
    });
  }

  return <main className="lesson-room" data-active={room?.status === 'ACTIVE' || undefined} data-board-only={boardOnly || undefined}>
    <header className="lesson-room-heading">
      <Link href={boardOnly ? lessonUrl + (date ? `?date=${date}` : '') : '/learn'} className="lesson-back"
        aria-label={boardOnly ? 'Вернуться в комнату' : 'В учебный кабинет'} title={boardOnly ? 'Вернуться в комнату' : 'В учебный кабинет'}>
        <ArrowLeft aria-hidden="true" size={20} />
      </Link>
      <div>
        <h1>{boardOnly ? 'Общая доска' : room?.courseTitle || 'Онлайн-занятие'}</h1>
        {room && <p className="edu-muted">{displayDay(room.startsAt)} · {clock(room.startsAt)}–{clock(room.endsAt)} МСК</p>}
      </div>
      <div className="lesson-room-links">
        {room?.canRaiseHand && <button type="button" className="edu-button" disabled={handAction.busy}
          aria-pressed={room.handRaised} onClick={toggleHand}>
          <Hand aria-hidden="true" /> {room.handRaised ? 'Опустить руку' : 'Поднять руку'}
        </button>}
        {room?.status === 'ACTIVE' && room.meetingUrl && /^https:\/\//i.test(room.meetingUrl) &&
          <a className="edu-button" href={room.meetingUrl} target="_blank" rel="noopener noreferrer">
            <ExternalLink aria-hidden="true" /> Телемост
          </a>}
        {!boardOnly && room?.canFinish && <button className="edu-button edu-danger-text" onClick={() => setConfirmFinish(true)}>
          Завершить занятие
        </button>}
      </div>
    </header>
    <Feedback message={error || handAction.error || (confirmFinish ? '' : operation.error)} />
    {room?.canEditBoard && <div aria-live="polite">
      {room.raisedHands.length > 0 && <p className="lesson-raised-hands">
        <Hand aria-hidden="true" /> Подняли руку — {room.raisedHands.map(hand => hand.displayName).join(', ')}
      </p>}
    </div>}
    {!room && !error && <Loading />}
    {room?.status === 'SCHEDULED' && (room.canStart && !boardOnly
      ? <button className="edu-primary" disabled={operation.busy} onClick={() => change('start')}>Начать занятие</button>
      : <p>Комната откроется, когда преподаватель начнёт занятие. Начать можно за 15 минут до занятия.</p>)}
    {room?.status === 'COMPLETED' && <p>Занятие завершено.</p>}
    {room?.status === 'ACTIVE' && room.id && (boardOnly ?
      <div className="lesson-board-page"><Board key={room.id} path={`${root}/${room.id}/board`} canEdit={room.canEditBoard} /></div> :
      <LessonCall key={room.id} path={room.videoConfigured ? `${root}/${room.id}/video-token` : undefined}
        teacherId={room.teacherId} boardUrl={boardUrl}>
        <Board path={`${root}/${room.id}/board`} canEdit={room.canEditBoard} />
      </LessonCall>)}
    {confirmFinish && <Modal title="Завершить занятие?" close={() => setConfirmFinish(false)}>
      <p>Комната закроется для всех участников, содержимое доски будет удалено.</p>
      <Feedback message={operation.error} />
      <Actions>
        <button className="edu-button" disabled={operation.busy} onClick={() => setConfirmFinish(false)}>Продолжить занятие</button>
        <button className="edu-destructive" disabled={operation.busy} onClick={() => change('finish')}>Завершить занятие</button>
      </Actions>
    </Modal>}
  </main>;
}
