'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useState, type FormEvent } from 'react';
import { BookOpen, LogOut } from 'lucide-react';
import { api, ApiError, errorMessage, type Profile } from '../api';
import { FamilyChats } from '../education/FamilyChats';
import { Feedback, Field, Loading } from '../education/controls';
import { request, useAction } from '../education/client';
import { NotificationPanel } from '../notifications/NotificationPanel';
import { useStudentActivity } from '../assignment/StudentActivity';
import { ParentStudents, StudentRequests } from './Students';
import { Directory, Invitations } from './Staff';

const roleNames: Record<Profile['roles'][number], string> = {
  PARENT: 'Родитель', STUDENT: 'Ученик', TEACHER: 'Преподаватель', ADMIN: 'Администратор',
};
type Section = 'profile' | 'students' | 'requests' | 'invites' | 'directory' | 'family';

export function Account() {
  const router = useRouter();
  const [user, setUser] = useState<Profile>();
  const [failure, setFailure] = useState('');
  const [section, setSection] = useState<Section>();
  const logout = useAction(() => router.replace('/login'));
  useStudentActivity(!!user?.roles.includes('STUDENT'));
  useEffect(() => {
    let active = true;
    void api.session().then(profile => {
      if (!active) return;
      if (!profile.nameRequested) router.replace('/profile/complete');
      else setUser(profile);
    }).catch(error => {
      if (!active) return;
      if (error instanceof ApiError && error.status === 401) router.replace('/login');
      else setFailure(errorMessage(error));
    });
    return () => { active = false; };
  }, [router]);

  if (!user) return <main className="edu-gate">{failure ? <Feedback message={failure} /> : <Loading />}</main>;
  const admin = user.roles.includes('ADMIN');
  const staff = admin || user.roles.includes('TEACHER');
  const parent = user.roles.includes('PARENT');
  const current = section ?? (parent && !staff ? 'students' : 'profile');
  const sections: { id: Section; label: string }[] = [{ id: 'profile', label: 'Профиль' }];
  if (parent) sections.push({ id: 'students', label: 'Мои дети' });
  if (parent) sections.push({ id: 'family', label: 'Семейные чаты' });
  if (staff) sections.push({ id: 'requests', label: 'Заявки' }, { id: 'invites', label: 'Приглашения' }, { id: 'directory', label: 'Справочник' });
  return <main className="edu-main edu-account">
    <header className="edu-heading">
      <h1>Аккаунт</h1>
      <div className="edu-inline">
        {(staff || user.roles.includes('STUDENT')) && <Link className="edu-button" href="/learn"><BookOpen />К курсам</Link>}
        <button className="edu-button" disabled={logout.busy} onClick={() => void logout.run(api.logout)}><LogOut />Выйти</button>
      </div>
    </header>
    <Feedback message={logout.error} />
    <nav className="edu-tabs" aria-label="Разделы аккаунта">
      {sections.map(item => <button key={item.id} aria-pressed={current === item.id} onClick={() => setSection(item.id)}>{item.label}</button>)}
    </nav>
    {current === 'profile' && <><ProfileForm user={user} saved={setUser} /><NotificationPanel key={user.id} /></>}
    {current === 'family' && <FamilyChats user={user} />}
    {current === 'students' && <ParentStudents />}
    {current === 'requests' && <StudentRequests />}
    {current === 'invites' && <><Invitations kind="parents" />{admin && <Invitations kind="teacher" />}</>}
    {current === 'directory' && <Directory admin={admin} actorId={user.id} />}
  </main>;
}

function ProfileForm({ user, saved }: { user: Profile; saved: (user: Profile) => void }) {
  const action = useAction();
  const [updated, setUpdated] = useState(false);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = (key: string) => String(form.get(key) || '').trim();
    setUpdated(false);
    void action.run(async () => {
      saved(await request<Profile>('/api/v1/users/me', 'PATCH', {
        firstName: name('firstName'), surname: name('surname'), patronymic: name('patronymic'),
        ...(name('grade') && { grade: Number(name('grade')) }),
      }));
      setUpdated(true);
    });
  }
  return <section className="edu-panel">
    <h2>Профиль</h2>
    <p>{user.roles.map(role => roleNames[role]).join(', ')} · {user.login}</p>
    <form className="edu-form-stack" onSubmit={submit} onChange={() => setUpdated(false)}>
      <div className="edu-fields-grid">
        <Field label="Имя"><input name="firstName" required maxLength={255} defaultValue={user.firstName || ''} /></Field>
        <Field label="Фамилия"><input name="surname" required maxLength={255} defaultValue={user.surname || ''} /></Field>
        <Field label="Отчество"><input name="patronymic" maxLength={255} defaultValue={user.patronymic || ''} /></Field>
        {user.roles.includes('STUDENT') && <Field label="Класс"><input type="number" name="grade" min={0} max={11} defaultValue={user.grade ?? ''} /></Field>}
      </div>
      <Feedback message={action.error} />
      {updated && <span className="edu-success" role="status">Профиль сохранён.</span>}
      <div><button className="edu-primary" disabled={action.busy}>Сохранить профиль</button></div>
    </form>
  </section>;
}
