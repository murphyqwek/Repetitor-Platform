'use client';

import { useState, type FormEvent } from 'react';
import { request, useAction } from '../education/client';
import { Actions, Feedback, Field, Loading, Modal } from '../education/controls';
import { assignment, assignmentPath, useAssignment } from './client';

type Variant = { year: number; number: number };
const format = (variant: Variant) => `ЕГЭ ${variant.year} · вариант №${variant.number}`;

export function LarinImport({ subjectId, close, saved }: { subjectId: number; close: () => void; saved: () => void }) {
  const catalog = useAssignment<Variant[]>('/import-sources/larin/catalog');
  const action = useAction();
  const [selected, setSelected] = useState('');
  const [year, setYear] = useState('');
  const [number, setNumber] = useState('');

  function choose(value: string) {
    setSelected(value);
    const [yearPart, numberPart] = value.split(':');
    setYear(yearPart || '');
    setNumber(numberPart || '');
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    form.set('subjectId', String(subjectId));
    const file = form.get('pdf');
    if (file instanceof File && !file.size) form.delete('pdf');
    void action.run(async () => {
      const prepared = await assignment<{ id: string }>('/import-sources/larin/prepare', 'POST', form);
      await request(assignmentPath(`/import-configs/${prepared.id}/run`), 'POST',
        undefined, undefined, crypto.randomUUID());
      saved();
    });
  }

  return <Modal title="Импорт варианта Ларина" close={close} wide>
    <form className="edu-form-stack" onSubmit={submit}>
      {catalog.loading && <Loading />}
      <Feedback message={catalog.error} />
      {catalog.data && <Field label="Опубликованный вариант"><select value={selected} onChange={event => choose(event.target.value)}>
        <option value="">Выберите из списка или введите номер ниже</option>
        {catalog.data.map(item => <option key={`${item.year}:${item.number}`} value={`${item.year}:${item.number}`}>
          {format(item)}
        </option>)}
      </select></Field>}
      <div className="edu-fields-grid">
        <Field label="Год варианта"><input name="year" type="number" min={2015} max={2100} required
          value={year} onChange={event => { setSelected(''); setYear(event.target.value); }} /></Field>
        <Field label="Номер варианта"><input name="number" type="number" min={1} max={9999} required
          value={number} onChange={event => { setSelected(''); setNumber(event.target.value); }} /></Field>
      </div>
      <p className="edu-muted">Загружаются задания с опубликованными краткими ответами. PDF должен разрешать некоммерческое учебное использование.</p>
      <details className="edu-disclosure">
        <summary>Загрузить PDF или ввести ключ ответов</summary>
        <Field label="Оригинальный PDF Ларина"><input name="pdf" type="file" accept=".pdf,application/pdf" /></Field>
        <Field label="Ответы по порядку, по одному на строку"><textarea name="answers" rows={4} maxLength={1500} /></Field>
      </details>
      <Feedback message={action.error} />
      <Actions><button type="submit" className="edu-primary" disabled={action.busy}>Импортировать задания</button></Actions>
    </form>
  </Modal>;
}
