import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';

// Keep a separate cookie jar for each role, including CSRF rotation after login.
function session(origin) {
  const cookies = new Map();
  return async function call(path, method = 'GET', body, expected) {
    if (method !== 'GET' && !cookies.get('XSRF-TOKEN')) await call('/api/v1/auth/csrf');
    const headers = { origin, cookie: [...cookies].map(([k, v]) => k + '=' + v).join('; ') };
    if (method !== 'GET') {
      headers['X-XSRF-TOKEN'] = cookies.get('XSRF-TOKEN');
      headers['Idempotency-Key'] = randomUUID();
    }
    if (body !== undefined && !(body instanceof FormData)) {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(body);
    }
    const res = await fetch(origin + path, { method, headers, body, redirect: 'error', signal: AbortSignal.timeout(20000) });
    for (const cookie of res.headers.getSetCookie()) {
      const pair = cookie.split(';')[0];
      cookies.set(pair.slice(0, pair.indexOf('=')), pair.slice(pair.indexOf('=') + 1));
    }
    const text = await res.text();
    const result = text && res.headers.get('content-type')?.includes('json') ? JSON.parse(text) : text;
    if (Array.isArray(expected)) {
      assert.ok(expected.includes(res.status), method + ' ' + path + ' returned ' + res.status);
      return { status: res.status, result };
    }
    assert.ok(expected ? res.status === expected : res.ok,
      method + ' ' + path.replace(/teacher\/.+$/, 'teacher/…') + ' returned ' + res.status + ' ' + (result?.code || ''));
    return result;
  };
}

export async function scenarios(origin, password) {
  const admin = session(origin), teacher = session(origin), other = session(origin);
  const parent = session(origin), student = session(origin);
  const api = '/api/v1', edu = '/education-api/data', bank = '/assignment-api/data';
  await admin(api + '/auth/login', 'POST', { login: 'e2eadmin', password });
  for (const [user, login] of [[teacher, 'teacher1'], [other, 'teacher2']]) {
    const code = await admin(api + '/invitations/teacher', 'POST');
    await user(api + '/auth/register/teacher/' + code, 'POST', { login, password, policyVersion: '1' });
    await user(api + '/users/me', 'PATCH', { firstName: 'Иван', surname: 'Петров' });
  }
  const invitationCode = await teacher(api + '/invitations/parents', 'POST');
  await parent(api + '/auth/register/parent', 'POST', { login: 'parent1', password, policyVersion: '1', invitationCode });
  const guardian = await parent(api + '/users/me', 'PATCH', { firstName: 'Анна', surname: 'Орлова' });
  const request = await parent(api + '/student-requests', 'POST', {
    firstName: 'Илья', surname: 'Орлов', grade: 7, policyVersion: '1',
  });
  const approve = api + '/student-requests/' + request.id + '/approve';
  const decisions = await Promise.all([teacher, other].map(call => call(approve, 'POST', undefined, [200, 409])));
  assert.deepEqual(decisions.map(d => d.status).sort(), [200, 409]);
  const { studentId } = decisions.find(d => d.status === 200).result;
  const children = await parent(api + '/students/my');
  assert.deepEqual(children.map(child => child.id), [studentId]);
  assert.equal(children[0].grade, 7);
  const credentials = await parent(api + '/students/' + studentId + '/credentials');
  await student(api + '/auth/login', 'POST', { login: credentials.login, password: credentials.password });
  await student(api + '/auth/refresh', 'POST');
  assert.equal((await student(api + '/users/me')).grade, 7);
  const directory = await teacher(api + '/directory/users?type=STUDENT&fio=Орлов');
  assert.equal(directory.content[0].parents[0].id, guardian.id);
  console.log('✓ Приглашения, регистрация, одобрение ребёнка, вход и поиск по ФИО');

  const { id } = await teacher(edu + '/courses', 'POST', { title: 'Алгебра' });
  const course = edu + '/courses/' + id;
  await teacher(course + '/students', 'POST', { studentId });
  const time = { startsAt: new Date(Date.now() + 120000).toISOString(), endsAt: new Date(Date.now() + 3600000).toISOString() };
  for (const actor of [other, admin]) {
    assert.equal((await actor(course)).title, 'Алгебра');
    await actor(course + '/lessons', 'POST', time, 404);
    await actor(course, 'DELETE', undefined, 404);
  }
  const { singleLessonId } = await teacher(course + '/lessons', 'POST', time);
  const month = new Date(Date.parse(time.startsAt) + 10800000).toISOString().slice(0, 7);
  assert.equal((await student(edu + '/me/schedule?month=' + month)).lessons[0].singleLessonId, singleLessonId);
  const seriesDate = new Date(Date.now() + 3 * 86400000);
  const date = seriesDate.toISOString().slice(0, 10);
  const series = await teacher(course + '/lesson-series', 'POST', {
    startDate: date, weekdays: [seriesDate.getUTCDay() || 7], startTime: '15:00', durationMinutes: 45,
  });
  const sequence = course + '/lesson-series/' + series.id;
  const occurrence = sequence + '/occurrences/' + date;
  await teacher(occurrence + '/reschedule', 'POST', {
    startsAt: date + 'T16:00:00+03:00', endsAt: date + 'T17:00:00+03:00',
  });
  const schedule = course + '/schedule?month=' + date.slice(0, 7);
  const moved = (await student(schedule)).lessons.find(item => item.originalDate === date);
  assert.equal(Date.parse(moved.startsAt), Date.parse(date + 'T13:00:00Z'));
  await teacher(occurrence + '/cancel', 'POST', {});
  await teacher(sequence + '/stop', 'POST', { stopFromDate: date });
  assert.ok(!(await student(schedule)).lessons.some(item => item.seriesId === series.id));
  console.log('✓ Курс, зачисление, разовое занятие, перенос, отмена и остановка серии');

  const chats = edu + '/family-chats';
  const chat = await teacher(chats, 'POST', { studentId, parentId: guardian.id });
  const messages = chats + '/' + chat.id + '/messages';
  await parent(messages, 'POST', { text: 'Урок сегодня?', clientId: randomUUID() });
  assert.equal((await student(messages))[0].text, 'Урок сегодня?');
  await other(messages, 'GET', undefined, 404);
  await admin(messages, 'GET', undefined, 403);
  await student('/education-api/chat/' + id, 'POST', { clientMessageId: randomUUID(), text: 'Готово', attachmentIds: [], mode: 'NORMAL' });
  assert.equal((await teacher(course + '/chat/messages')).messages[0].text, 'Готово');
  console.log('✓ Семейный чат и общий чат курса');

  const folder = await teacher(edu + '/materials/folders', 'POST', { name: 'Формулы' });
  const form = new FormData();
  form.set('folderId', folder.id);
  form.set('file', new Blob(['a+b'], { type: 'text/plain' }), 'formula.txt');
  const file = await teacher(edu + '/materials/files', 'POST', form);
  const teacherId = (await teacher(api + '/users/me')).id;
  assert.equal((await admin(edu + '/materials?parentId=root&teacherId=' + teacherId)).folders[0].id, folder.id);
  await teacher(edu + '/materials/folders/' + folder.id + '/course-access/' + id, 'PUT');
  assert.equal(await student(course + '/materials/files/' + file.id + '/content'), 'a+b');
  console.log('✓ Загрузка, просмотр библиотеки и выдача файла курсу');

  const lessons = edu + '/online-lessons';
  const ref = { courseId: id, lessonType: 'SINGLE', singleLessonId };
  const room = await teacher(lessons + '/start', 'POST', ref);
  const active = lessons + '/' + room.id;
  assert.equal((await student(active)).canEditBoard, true);
  const grant = await student(active + '/video-token', 'POST');
  assert.equal(grant.url, '/livekit');
  assert.equal((await fetch(new URL(grant.url, origin))).status, 200);
  await student(active + '/board', 'PUT', { revision: 0, elements: [
    { type: 'freedraw', id: 'line', points: [[0, 0], [1, 1]], isDeleted: false, version: 1, versionNonce: 1 },
  ] });
  assert.equal((await teacher(active + '/board')).elements[0].id, 'line');
  await teacher(active + '/finish', 'POST');
  console.log('✓ Запуск урока, видеотокен, рисование ученика и завершение');

  const task = await teacher(bank + '/tasks', 'POST', { subjectId: 1, statement: '6 × 7', answerType: 'NUMBER',
    correctAnswer: { acceptedAnswers: ['42'] }, maxScore: 1 });
  const draft = await teacher(bank + '/assignment-templates', 'POST', { subjectId: 1, title: 'Умножение',
    items: [{ taskVersionId: task.versionId, position: 1, maxScore: 1 }] });
  await teacher(bank + '/assignment-templates/' + draft.id + '/publish', 'POST', {
    title: 'Умножение', mode: 'HOMEWORK', expectedRevision: draft.revision, courseIds: [id], studentIds: [],
    dueAt: new Date(Date.now() + 86400000).toISOString(),
  });
  const work = (await student(bank + '/submissions/my')).items[0];
  const submission = bank + '/submissions/' + work.id;
  const started = await student(submission + '/start', 'POST');
  await student(submission + '/items/' + started.items[0].id + '/answer', 'PUT', { expectedRevision: 0, body: { value: '42' } });
  assert.equal((await student(submission + '/submit', 'POST')).finalScore, 1);
  console.log('✓ Выдача домашней работы курсу, сдача и автоматическая оценка');

  const manual = await teacher(bank + '/tasks', 'POST', {
    subjectId: 1, statement: 'Докажите теорему', answerType: 'FILES', maxScore: 4,
  });
  const exam = await teacher(bank + '/assignment-templates', 'POST', {
    title: 'Экзамен', durationMinutes: 45, subjectId: 1,
    items: [{ taskVersionId: manual.versionId, position: 1, maxScore: 4 }],
  });
  await teacher(bank + '/assignment-templates/' + exam.id + '/publish', 'POST', {
    title: 'Экзамен', mode: 'EXAM', expectedRevision: exam.revision, courseIds: [], studentIds: [studentId],
    dueAt: new Date(Date.now() + 86400000).toISOString(),
  });
  const attempt = (await student(bank + '/submissions/my')).items.find(item => item.title === 'Экзамен');
  const path = bank + '/submissions/' + attempt.id;
  const opened = await student(path + '/start', 'POST');
  assert.equal(opened.durationMinutes, 45);
  const item = path + '/items/' + opened.items[0].id;
  const upload = new FormData();
  upload.set('file', new Blob(['%PDF-1.7\n'], { type: 'application/pdf' }), 'proof.pdf');
  const attachment = await student(item + '/attachments', 'POST', upload);
  await student(path + '/submit', 'POST');
  assert.equal(await teacher(item + '/attachments/' + attachment.id + '/content'), '%PDF-1.7\n');
  await other(path + '/review', 'GET', undefined, 404);
  const review = await teacher(path + '/review/start', 'POST');
  const grade = await teacher(item + '/grade', 'PUT', {
    expectedReviewRevision: review.reviewRevision, manualScore: 3, comment: 'Хорошо',
  });
  await teacher(path + '/review/publish', 'POST', { expectedReviewRevision: grade.reviewRevision });
  assert.equal((await student(path)).finalScore, 3);
  console.log('✓ Индивидуальный экзамен, загрузка решения и публикация ручной оценки');

  await student(api + '/notifications/me/channels');
  const status = api + '/admin/users/' + studentId + '/status';
  await admin(status, 'PATCH', { blocked: true });
  await student(course, 'GET', undefined, 403);
  await admin(status, 'PATCH', { blocked: false });
  await student(course);
  await teacher(course + '/students/' + studentId, 'DELETE');
  await student(course, 'GET', undefined, 404);
  await teacher(course, 'DELETE');
  console.log('✓ Каналы уведомлений, блокировка, исключение и удаление курса');
}
