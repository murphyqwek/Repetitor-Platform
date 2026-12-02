import type { Metadata } from 'next';
import { Account } from '../../account/Account';
import '../learn/workspace.css';

export const metadata: Metadata = { title: 'Аккаунт' };

export default function AccountPage() { return <Account />; }
