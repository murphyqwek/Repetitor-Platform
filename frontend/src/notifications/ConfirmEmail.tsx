'use client';

import Link from 'next/link';
import { useEffect, useRef, useState } from 'react';
import { Feedback, Loading } from '../education/controls';
import { confirmEmail, notificationErrorMessage } from './client';

const tokenFormat = /^[A-Za-z0-9_-]{43}$/;

export function ConfirmEmail() {
  const pending = useRef<Promise<void> | null>(null);
  const [result, setResult] = useState<{ ok: boolean; message: string }>();

  useEffect(() => {
    if (!pending.current) {
      const { hash, pathname, search } = window.location;
      const token = new URLSearchParams(hash.slice(1)).get('token');
      if (hash) window.history.replaceState(null, '', pathname + search);
      if (!token || !tokenFormat.test(token)) {
        setResult({ ok: false, message: 'Ссылка подтверждения недействительна. Запросите новое письмо в профиле.' });
        return;
      }
      pending.current = confirmEmail(token);
    }

    let active = true;
    void pending.current.then(
      () => { if (active) setResult({ ok: true, message: 'Email подтверждён.' }); },
      error => {
        if (active) setResult({ ok: false, message: notificationErrorMessage(error) });
      },
    );
    return () => { active = false; };
  }, []);

  return <main className="edu-gate">
    <section className="edu-panel" aria-labelledby="email-confirm-title">
      <h1 id="email-confirm-title">Подтверждение email</h1>
      {!result ? <Loading /> : <>
        {result.ok ? <p className="edu-success" role="status">{result.message}</p> : <Feedback message={result.message} />}
        <p><Link className="edu-button" href="/account">Перейти в аккаунт</Link></p>
      </>}
    </section>
  </main>;
}
