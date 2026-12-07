'use client';

import { useState, type FormEvent } from 'react';
import { useAction } from '../education/client';
import { Feedback, Field } from '../education/controls';
import { assignment, type TaskDetail } from './client';

type Grade = { score: number; maximum: number };

export function TaskPractice({ task }: { task: TaskDetail }) {
  const action = useAction();
  const [grade, setGrade] = useState<Grade>();

  if (task.answerType === 'FILES') return null;
  if (grade) {
    return <p role="status" className={grade.score === grade.maximum ? 'edu-success' : 'edu-muted'}>
      {grade.score === grade.maximum ? 'Верно.' : 'Ответ принят.'} Баллы {grade.score} из {grade.maximum}.
    </p>;
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const fields = new FormData(event.currentTarget);
    const value = (key: string) => String(fields.get(key) ?? '').trim();
    void action.run(async () => {
      const answer = (() => {
        switch (task.answerType) {
          case 'SINGLE_CHOICE': return { optionId: value('option') };
          case 'MULTIPLE_CHOICE': {
            const optionIds = fields.getAll('option').map(String);
            if (!optionIds.length) throw new Error('Выберите хотя бы один ответ.');
            return { optionIds };
          }
          case 'MATCHING': return Object.fromEntries((task.answerConfig.keys ?? []).map(key => [key, value(key)]));
          default: return { value: value('value') };
        }
      })();
      setGrade(await assignment<Grade>(`/tasks/${task.id}/solve`, 'POST', { versionId: task.versionId, answer }));
    });
  }

  return <form className="edu-form-stack" onSubmit={submit}>
    {(task.answerType === 'NUMBER' || task.answerType === 'TEXT') &&
      <Field label="Ответ"><input name="value" required maxLength={1000} autoComplete="off"
        inputMode={task.answerType === 'NUMBER' ? 'decimal' : 'text'} /></Field>}
    {(task.answerType === 'SINGLE_CHOICE' || task.answerType === 'MULTIPLE_CHOICE') && <fieldset className="edu-disclosure">
      <legend>Ответ</legend>
      {(task.answerConfig.options ?? []).map(option => <label key={option.id} className="edu-inline">
        <input name="option" value={option.id} type={task.answerType === 'SINGLE_CHOICE' ? 'radio' : 'checkbox'}
          required={task.answerType === 'SINGLE_CHOICE'} />{option.text}
      </label>)}
    </fieldset>}
    {task.answerType === 'MATCHING' && <div className="edu-fields-grid">{(task.answerConfig.keys ?? []).map(key =>
      <Field key={key} label={key}><input name={key} required maxLength={1000} /></Field>)}</div>}
    <Feedback message={action.error} />
    <div><button className="edu-primary" disabled={action.busy}>Сдать ответ</button></div>
  </form>;
}
