'use client';

import { useState, type FormEvent } from 'react';
import Markdown, { defaultUrlTransform } from 'react-markdown';
import remarkMath from 'remark-math';
import rehypeKatex from 'rehype-katex';
import { visit } from 'unist-util-visit';
import type { Root } from 'hast';
import { Feedback, Field, Loading, Modal } from '../education/controls';
import { useAction } from '../education/client';
import { answerNames, assignment, assignmentLink, formString, MATH_SUBJECT_ID, type AnswerOption, type AnswerType,
  type Receipt, type Task, type TaskDetail, type TaskImage } from './client';
import { TopicPicker } from './controls';
import { normalizeMath100Tex } from './math100Tex';

type Match = { id: string; key: string; value: string };
const imagePattern = /!\[([^\]]*)\]\(attachment:([a-f0-9-]{36})\)/gi;

function math100Code() {
  return (tree: Root) => {
    visit(tree, 'element', (node, _index, parent) => {
      if (node.tagName !== 'code' || (parent?.type === 'element' && parent.tagName === 'pre')) return;
      const child = node.children[0];
      if (node.children.length !== 1 || child.type !== 'text') return;
      // Math100 stores delimited LaTeX inside Markdown code spans.
      const formula = /^(?:\\\(([\s\S]+)\\\)|\\\[([\s\S]+)\\\])$/.exec(child.value);
      if (!formula) return;
      node.properties.className = [formula[1] === undefined ? 'math-display' : 'math-inline'];
      child.value = normalizeMath100Tex(formula[1] ?? formula[2]);
    });
  };
}

export function TaskText({ text, images = [], taskVersion }: {
  text: string; images?: TaskImage[]; taskVersion?: Pick<Task, 'id' | 'versionId'>;
}) {
  const larin = /^Ларин · ЕГЭ \d+ · вариант №/.test(text);
  return <div className="edu-task-text"><Markdown skipHtml
    remarkPlugins={[remarkMath]} rehypePlugins={[math100Code, [rehypeKatex, { trust: false, maxExpand: 1000, maxSize: 20 }]]}
    urlTransform={(url, property) => {
      if (property !== 'src') return defaultUrlTransform(url);
      const attachment = /^attachment:([a-f0-9-]{36})$/i.exec(url)?.[1]?.toLowerCase();
      if (!attachment) return undefined;
      const image = images.find(item => item.id === attachment);
      if (image) return assignmentLink(image.downloadUrl);
      if (taskVersion) {
        return assignmentLink(`/tasks/${encodeURIComponent(taskVersion.id)}/versions/${encodeURIComponent(taskVersion.versionId)}/images/${attachment}/content`);
      }
      return undefined;
    }}
    components={{ img: ({ src, alt }) => {
      const description = larin ? 'Условие задания Ларина' : alt || 'Вложение к заданию';
      return src ? <img src={src} alt={description} loading="lazy" /> : <span>{description}</span>;
    } }}>
    {text}</Markdown></div>;
}

export function TaskEditor({ task, close, saved }: {
  task?: TaskDetail; close: () => void; saved: (receipt: Receipt) => void;
}) {
  const subjectId = task?.subjectId ?? MATH_SUBJECT_ID;
  const [answerType, setAnswerType] = useState<AnswerType>(task?.answerType ?? 'TEXT');
  const [topics, setTopics] = useState(task?.topics ?? []);
  const [statement, setStatement] = useState(task?.statement ?? '');
  const [explanation, setExplanation] = useState(task?.explanation ?? '');
  const [uploads, setUploads] = useState<TaskImage[]>([]);
  const [imageTarget, setImageTarget] = useState<'statement' | 'explanation'>('statement');
  const [options, setOptions] = useState<AnswerOption[]>(task?.answerConfig.options ?? [
    { id: 'a', text: '' }, { id: 'b', text: '' },
  ]);
  const [matches, setMatches] = useState<Match[]>((task?.answerConfig.keys ?? ['']).map((key, index) => ({
    id: String(index), key, value: String(task?.correctAnswer?.[key] ?? ''),
  })));
  const action = useAction();
  const media = useAction();
  const choices = answerType === 'SINGLE_CHOICE' || answerType === 'MULTIPLE_CHOICE';
  const images = [...(task?.images ?? []), ...uploads];

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    void action.run(async () => {
      let config: object = {};
      let correct: object | null = null;
      if (answerType === 'TEXT' || answerType === 'NUMBER') {
        const values = formString(form, 'answers').split(/\r?\n/).map(value => value.trim()).filter(Boolean);
        if (!values.length || values.length > 20 || values.some(value => value.length > 1000)) throw new Error('Укажите от 1 до 20 допустимых ответов, каждый с новой строки.');
        correct = { acceptedAnswers: values };
      }
      if (choices) {
        const selected = form.getAll('correct').map(String);
        if (!selected.length) throw new Error('Отметьте правильный вариант ответа.');
        config = { options: options.map(option => ({ ...option, text: option.text.trim() })) };
        correct = answerType === 'SINGLE_CHOICE' ? { correctOptionId: selected[0] } : { correctOptionIds: selected };
      }
      if (answerType === 'MATCHING') {
        const keys = matches.map(row => row.key.trim());
        if (new Set(keys).size !== keys.length) throw new Error('Ключи соответствий должны различаться.');
        config = { keys };
        correct = Object.fromEntries(matches.map(row => [row.key.trim(), row.value.trim()]));
      }
      const result = await assignment<Receipt>(task ? `/tasks/${task.id}` : '/tasks', task ? 'PUT' : 'POST', {
        subjectId, statement, explanation: explanation || null, answerType, answerConfig: config, correctAnswer: correct,
        maxScore: Number(form.get('maxScore')), topicIds: topics.map(topic => topic.id),
        examPositionIds: task?.examPositions.map(position => position.id) ?? [],
        ...(task && { expectedVersionId: task.versionId }),
      });
      saved(result);
    });
  }

  function insertImage(file: File) {
    void media.run(async () => {
      const form = new FormData();
      form.set('file', file);
      const uploaded = await assignment<{ id: string; fileName: string; markdownReference: string }>('/tasks/images', 'POST', form);
      const alternative = uploaded.fileName.replace(/[\[\]\r\n]/g, '');
      const insert = (value: string) => `${value}${value ? '\n' : ''}![${alternative}](${uploaded.markdownReference})`;
      (imageTarget === 'statement' ? setStatement : setExplanation)(insert);
      setUploads(current => [...current, { ...uploaded, downloadUrl: `/api/v1/tasks/images/${uploaded.id}/content` }]);
    });
  }

  return <Modal title={task ? 'Редактировать задание' : 'Новое задание'} close={close} wide><form className="edu-form-stack" onSubmit={submit}>
    <Field label="Максимальный балл"><input type="number" name="maxScore" min={1} max={100} defaultValue={task?.maxScore ?? 1} required /></Field>
    <Field label="Условие"><textarea rows={5} value={statement} onChange={event => setStatement(event.target.value)} maxLength={20000} required /></Field>
    <Field label="Решение"><textarea rows={4} value={explanation} onChange={event => setExplanation(event.target.value)} maxLength={20000} /></Field>
    <div className="edu-fields-grid">
      <Field label="Куда вставить изображение"><select value={imageTarget} onChange={event => setImageTarget(event.target.value as typeof imageTarget)}>
        <option value="statement">В условие</option><option value="explanation">В решение</option>
      </select></Field>
      <Field label="Загрузить изображение"><input type="file" accept="image/png,image/jpeg,image/webp" disabled={media.busy}
        onChange={event => {
          const file = event.target.files?.[0];
          if (file) insertImage(file);
          event.target.value = '';
        }} /></Field>
    </div>
    {media.busy && <Loading />}
    {uploads.map(image => <div className="edu-row" key={image.id}>
      <a className="text-link edu-grow" href={assignmentLink(image.downloadUrl)} target="_blank" rel="noreferrer">{image.fileName}</a>
      <button type="button" className="edu-button" disabled={media.busy} onClick={() => void media.run(async () => {
        await assignment(`/tasks/images/${image.id}`, 'DELETE');
        const clean = (value: string) => value.replace(imagePattern, (markup, _name, id) => id === image.id ? '' : markup);
        setStatement(clean);
        setExplanation(clean);
        setUploads(current => current.filter(item => item.id !== image.id));
      })}>Убрать</button>
    </div>)}
    {!!statement && <details className="edu-disclosure"><summary>Предпросмотр условия</summary><TaskText text={statement} images={images} /></details>}
    <Field label="Тип ответа"><select value={answerType} onChange={event => setAnswerType(event.target.value as AnswerType)}>
      {Object.entries(answerNames).map(([id, name]) => <option key={id} value={id}>{name}</option>)}</select></Field>
    {(answerType === 'TEXT' || answerType === 'NUMBER') && <Field label="Допустимые ответы, по одному на строку">
      <textarea key={answerType} name="answers" rows={3} required
        defaultValue={Array.isArray(task?.correctAnswer?.acceptedAnswers) ? task.correctAnswer.acceptedAnswers.join('\n') : ''} /></Field>}
    {choices && <fieldset className="edu-disclosure" key={answerType}><legend>Варианты ответа</legend>
      {options.map((option, index) => <div className="edu-row" key={option.id}>
        <label><input type={answerType === 'SINGLE_CHOICE' ? 'radio' : 'checkbox'} name="correct" value={option.id}
          defaultChecked={task?.correctAnswer?.correctOptionId === option.id
            || (Array.isArray(task?.correctAnswer?.correctOptionIds) && task.correctAnswer.correctOptionIds.includes(option.id))} /> Верный</label>
        <Field label={`Вариант ${index + 1}`}><input value={option.text} required maxLength={1000} onChange={event =>
          setOptions(items => items.map(item => item.id === option.id ? { ...item, text: event.target.value } : item))} /></Field>
        {options.length > 2 && <button type="button" className="edu-button" onClick={() => setOptions(items => items.filter(item => item.id !== option.id))}>Убрать</button>}
      </div>)}
      {options.length < 20 && <button type="button" className="edu-button" onClick={() => setOptions(items => [...items, { id: crypto.randomUUID(), text: '' }])}>Добавить вариант</button>}
    </fieldset>}
    {answerType === 'MATCHING' && <fieldset className="edu-disclosure"><legend>Соответствия</legend>
      {matches.map((row, index) => <div key={row.id} className="edu-row">
        <Field label={`Ключ ${index + 1}`}><input required maxLength={1000} value={row.key} onChange={event =>
          setMatches(items => items.map(item => item.id === row.id ? { ...item, key: event.target.value } : item))} /></Field>
        <Field label={`Ответ ${index + 1}`}><input required maxLength={1000} value={row.value} onChange={event =>
          setMatches(items => items.map(item => item.id === row.id ? { ...item, value: event.target.value } : item))} /></Field>
        {matches.length > 1 && <button type="button" className="edu-button" onClick={() => setMatches(items => items.filter(item => item.id !== row.id))}>Убрать</button>}
      </div>)}
      {matches.length < 20 && <button type="button" className="edu-button" onClick={() => setMatches(items => [...items, { id: crypto.randomUUID(), key: '', value: '' }])}>Добавить пару</button>}
    </fieldset>}
    <TopicPicker key={`topics-${subjectId}`} subjectId={subjectId} selected={topics} maximum={20} change={setTopics} />
    <Feedback message={action.error || media.error} />
    <div><button className="edu-primary" disabled={action.busy || media.busy || !subjectId}>Сохранить задание</button></div>
  </form></Modal>;
}
