import type { Metadata } from 'next';
import { ConfirmEmail } from '../../../../notifications/ConfirmEmail';
import '../../../learn/workspace.css';

export const metadata: Metadata = { title: 'Подтверждение email' };

export default function ConfirmEmailPage() { return <ConfirmEmail />; }
