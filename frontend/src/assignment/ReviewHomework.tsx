'use client';

import { useState } from 'react';
import { Actions, Feedback, Field, Loading } from '../education/controls';
import { useAction } from '../education/client';
import { assignment, useAssignment } from './client';
import { Solution, SolutionFiles } from './StudentHomework';
import { convertedScore, formatAnswer, homeworkDate, statusNames, type Review, type WorkItem } from './submissionClient';
import { TaskText } from './TaskEditor';

type Mark = { manualScore: string; comment: string };
const savedMark = (item: WorkItem): Mark => ({
  manualScore: item.result?.manualScore == null ? '' : String(item.result.manualScore), comment: item.result?.comment ?? '',
});
const changeBody = (mark: Mark) => ({
  manualScore: mark.manualScore === '' ? null : Number(mark.manualScore), comment: mark.comment.trim() || null,
});

export function ReviewHomework({ id }: { id: string }) {
  const resource = useAssignment<Review>(`/submissions/${id}/review`);
  return <>
    <Feedback message={resource.error} />
    {resource.loading && <Loading />}
    {resource.data && <ReviewForm key={id} initial={resource.data} />}
  </>;
}

function ReviewForm({ initial }: { initial: Review }) {
  const [review, setReview] = useState(initial);
  const [marks, setMarks] = useState<Record<string, Mark>>({});
  const [comment, setComment] = useState(initial.teacherComment ?? '');
  const [correcting, setCorrecting] = useState(false);
  const [notice, setNotice] = useState('');
  const action = useAction();
  const path = '/submissions/' + review.id;
  const draft = review.status === 'IN_REVIEW';
  const editable = draft || correcting;
  const changes = review.items.flatMap(item => {
    const mark = marks[item.id];
    if (!mark) return [];
    const previous = changeBody(savedMark(item));
    const current = changeBody(mark);
    return current.manualScore === previous.manualScore && current.comment === previous.comment ? [] : [{ item, ...current }];
  });
  const commentChanged = (comment.trim() || null) !== review.teacherComment;
  const everyManualGraded = review.items.every(item => item.answerType !== 'FILES' ||
    (marks[item.id] ?? savedMark(item)).manualScore !== '');

  function apply(next: Review) {
    setReview(previous => ({ ...next, student: next.student.displayName ? next.student : previous.student }));
    return next;
  }
  function update(item: WorkItem, value: Partial<Mark>) {
    setMarks(previous => ({ ...previous, [item.id]: { ...(previous[item.id] ?? savedMark(item)), ...value } }));
    setNotice('');
  }
  async function saveDraft() {
    let version = review.reviewRevision;
    for (const { item, manualScore, comment } of changes) {
      const result = apply(await assignment<Review>(`${path}/items/${item.id}/grade`, 'PUT', {
        expectedReviewRevision: version, manualScore, comment,
      }));
      version = result.reviewRevision;
    }
    if (commentChanged) {
      version = apply(await assignment<Review>(path + '/review/comment', 'PUT', {
        expectedReviewRevision: version, comment: comment.trim() || null,
      })).reviewRevision;
    }
    setMarks({});
    return version;
  }
  function save() {
    void action.run(async () => {
      if (draft) {
        await saveDraft();
        setNotice('Черновик проверки сохранён.');
      } else {
        const next = apply(await assignment<Review>(path + '/review', 'PATCH', {
          expectedReviewRevision: review.reviewRevision, teacherComment: comment.trim() || null,
          grades: changes.map(({ item, ...grade }) => ({ itemId: item.id, ...grade })),
        }));
        setMarks({});
        setComment(next.teacherComment ?? '');
        setCorrecting(false);
        setNotice('Исправления опубликованы.');
      }
    });
  }
  function publish() {
    void action.run(async () => {
      const revision = await saveDraft();
      apply(await assignment<Review>(path + '/review/publish', 'POST', { expectedReviewRevision: revision }));
      setNotice('Результат опубликован.');
    });
  }
  const invalidGrade = changes.some(({ item, manualScore }) => manualScore !== null &&
    (!Number.isInteger(manualScore) || manualScore < 0 || manualScore > item.maxScore));

  return <div className="edu-form-stack">
    <div className="edu-section-bar"><h2>{review.title}</h2><span className="edu-muted">{statusNames[review.status]}</span></div>
    <p>{review.student.displayName || 'Ученик'} · Сдано {homeworkDate(review.submittedAt)}</p>
    <p>Автоматическая проверка: {review.automaticScore} баллов.
      {review.finalScore != null ? ` Итог: ${review.finalScore} из ${review.maxScore} баллов.`
        : ` Сохранено: ${review.draftScore} из ${review.maxScore} баллов.`}</p>
    {convertedScore(review) && <p>{convertedScore(review)}</p>}
    {review.status === 'SUBMITTED' && <Actions><button type="button" className="edu-primary" disabled={action.busy}
      onClick={() => void action.run(async () => apply(await assignment<Review>(path + '/review/start', 'POST')))}>
      Начать проверку
    </button></Actions>}
    {review.items.map(item => {
      const mark = marks[item.id] ?? savedMark(item);
      return <article className="edu-panel edu-form-stack" key={item.id}>
        <h3>Задача {item.position} · Баллы: {item.maxScore}</h3>
        <TaskText text={item.statement} images={item.images} />
        <p>Ответ ученика: {formatAnswer(item, item.answer.body) || (item.attachments.length ? 'в приложенных файлах' : '—')}</p>
        <SolutionFiles files={item.attachments} />
        <Solution item={item} />
        {item.result?.automaticScore != null && <p>Автоматический балл: {item.result.automaticScore} из {item.maxScore}.</p>}
        {editable ? <fieldset className="edu-form-stack" disabled={action.busy}>
          <legend>Оценка задачи {item.position}</legend>
          <Field label={`Баллы за задачу ${item.position}`}><input type="number" min={0} max={item.maxScore} step={1}
            value={mark.manualScore} placeholder={item.result?.automaticScore?.toString()}
            onChange={event => update(item, { manualScore: event.target.value })} /></Field>
          <Field label={`Комментарий к задаче ${item.position}`}><textarea rows={2} maxLength={4000} value={mark.comment}
            onChange={event => update(item, { comment: event.target.value })} /></Field>
        </fieldset> : <>
          {item.result?.effectiveScore != null && <p>Оценка: {item.result.effectiveScore} из {item.maxScore}.</p>}
          {item.result?.comment && <p>{item.result.comment}</p>}
        </>}
      </article>;
    })}
    {editable ? <Field label="Общий комментарий ученику"><textarea rows={3} maxLength={4000} value={comment} disabled={action.busy}
      onChange={event => { setComment(event.target.value); setNotice(''); }} /></Field>
      : review.teacherComment && <p>Комментарий ученику: {review.teacherComment}</p>}
    {draft && !everyManualGraded && <p className="edu-muted">Оцените все задачи с ручной проверкой. За пропущенную задачу укажите 0.</p>}
    {invalidGrade && <Feedback message="Введите целый балл от нуля до максимума задачи." />}
    {notice && <p role="status" className="edu-success">{notice}</p>}
    <Feedback message={action.error} />
    <Actions>
      {review.status === 'REVIEWED' && !correcting && <button type="button" className="edu-button"
        onClick={() => { setCorrecting(true); setNotice(''); }}>Исправить оценку</button>}
      {correcting && <button type="button" className="edu-button" disabled={action.busy} onClick={() => {
        setMarks({}); setComment(review.teacherComment ?? ''); setCorrecting(false);
      }}>Отмена</button>}
      {editable && <button type="button" className="edu-button" onClick={save}
        disabled={action.busy || invalidGrade || (correcting && !everyManualGraded) || (!changes.length && !commentChanged)}>
        {draft ? 'Сохранить черновик проверки' : 'Опубликовать исправления'}
      </button>}
      {draft && <button type="button" className="edu-primary" disabled={action.busy || !everyManualGraded || invalidGrade}
        onClick={publish}>Опубликовать результат</button>}
    </Actions>
  </div>;
}
