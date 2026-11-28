import Link from 'next/link';
import { ThemePicker } from './ThemePicker';

export function PolicyPlaceholder({ title }: { title: string }) {
  return <main className="policy-page">
    <div className="policy-top">
      <Link className="brand" href="/login">репетитор</Link>
      <ThemePicker />
    </div>
    <h1>{title}</h1>
    <p>Документ ещё готовится. Здесь будет опубликован полный текст перед запуском платформы.</p>
    <p>Эта заглушка используется для проверки регистрации и не заменяет условия или согласие на обработку данных.</p>
    <Link className="text-link" href="/register">К регистрации</Link>
  </main>;
}
