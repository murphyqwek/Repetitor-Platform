'use client';

import { useState } from 'react';
import { fullName } from '../account/Students';
import type { Profile } from '../api';
import { useResource } from './client';
import { Feedback, Field } from './controls';

type Teacher = Pick<Profile, 'id' | 'firstName' | 'surname' | 'patronymic'>;
type Results = { content: Teacher[]; nextCursor: string | null };

export function TeacherPicker({ placeholder, required, onSelect }: {
  placeholder: string; required?: boolean; onSelect?: (id: string) => void;
}) {
  const [query, setQuery] = useState('');
  const [trail, setTrail] = useState<string[]>([]);
  const [selected, setSelected] = useState('');
  const cursor = trail.at(-1);
  const params = new URLSearchParams({ type: 'TEACHER', fio: query.trim(), ...(cursor && { cursor }) });
  const result = useResource<Results>('/api/v1/directory/users?' + params);
  const next = result.data?.nextCursor;

  function select(id: string) {
    setSelected(id);
    onSelect?.(id);
  }

  return <div className="edu-form-stack">
    <Field label="Поиск преподавателя по ФИО"><input type="search" value={query} maxLength={255}
      placeholder="Фамилия, имя или отчество" onChange={event => {
        setQuery(event.target.value);
        setTrail([]);
        select('');
      }} /></Field>
    <Field label="Преподаватель"><select name="teacherId" required={required || !!query.trim()} value={selected}
      onChange={event => select(event.target.value)}>
      <option value="">{result.loading ? 'Загрузка…' : !result.data?.content.length ? 'Никого не нашли' : placeholder}</option>
      {result.data?.content.map(person => <option key={person.id} value={person.id}>{fullName(person) || 'Без имени'}</option>)}
    </select></Field>
    <Feedback message={result.error} />
    {(cursor || next) && <div className="edu-inline">
      {cursor && <button type="button" className="edu-button" onClick={() => { select(''); setTrail(trail.slice(0, -1)); }}>Назад</button>}
      {next && <button type="button" className="edu-button" onClick={() => { select(''); setTrail([...trail, next]); }}>Далее</button>}
    </div>}
  </div>;
}
