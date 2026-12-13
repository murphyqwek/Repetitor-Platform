import { fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { NotificationPanel } from './NotificationPanel';
import { notifications, type Channels } from './client';

const unbound: Channels = {
  email: { bindingStatus: 'UNBOUND', enabled: false, expiresAt: null, maskedEmail: null, nextRequestAt: null },
  telegram: { bindingStatus: 'UNBOUND', enabled: false, expiresAt: null, botUrl: 'https://t.me/ExampleBot' },
};

it('refreshes Telegram binding on focus and discards the used code', async () => {
  const expiresAt = new Date(Date.now() + 7200000).toISOString();
  const bound: Channels = { ...unbound, telegram: { ...unbound.telegram, bindingStatus: 'BOUND', enabled: true } };
  vi.spyOn(notifications, 'channels').mockResolvedValueOnce(unbound).mockResolvedValue(bound);
  vi.spyOn(notifications, 'bindTelegram').mockResolvedValue({
    code: '7VK2M-P4QDX', expiresAt, botUrl: 'https://t.me/ExampleBot',
  });
  render(<NotificationPanel />);
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Получить код' }));
  const telegram = within(screen.getByRole('region', { name: 'Telegram' }));
  expect(await telegram.findByText('7VK2M-P4QDX')).toBeVisible();
  await user.click(telegram.getByRole('button', { name: 'Скопировать код' }));
  expect(await navigator.clipboard.readText()).toBe('7VK2M-P4QDX');

  fireEvent.focus(window);
  expect(await telegram.findByRole('button', { name: 'Выключить уведомления' })).toBeVisible();
  expect(telegram.queryByText('7VK2M-P4QDX')).not.toBeInTheDocument();
});
