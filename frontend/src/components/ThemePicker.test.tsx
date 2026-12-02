import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { themeScript, themeStorageKey } from '../themes';
import { ThemePicker } from './ThemePicker';

beforeEach(() => {
  const storage = new Map<string, string>();
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => storage.get(key) ?? null,
    setItem: (key: string, value: string) => storage.set(key, value),
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  delete document.documentElement.dataset.theme;
});

it('changes the whole document and restores the theme on the next page load', () => {
  render(<ThemePicker />);
  expect(screen.getAllByRole('button')).toHaveLength(1);
  fireEvent.click(screen.getByRole('button', { name: /Текущая тема: Розовая/ }));
  expect(screen.getByRole('button', { name: 'Розовая', pressed: true })).toBeVisible();
  expect(screen.getAllByRole('button')).toHaveLength(4);
  expect(screen.queryByRole('button', { name: 'Красная' })).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Зелёная' }));
  expect(document.documentElement).toHaveAttribute('data-theme', 'green');
  expect(window.localStorage.getItem(themeStorageKey)).toBe('green');
  expect(screen.getByRole('button', { name: /Текущая тема: Зелёная/ })).toHaveFocus();

  cleanup();
  document.documentElement.dataset.theme = 'pink';
  Function(themeScript)();
  render(<ThemePicker />);
  expect(screen.getByRole('button', { name: /Текущая тема: Зелёная/ })).toBeVisible();
});

it('closes the palette with Escape or a click outside', () => {
  render(<ThemePicker />);
  fireEvent.click(screen.getByRole('button', { name: /Выбрать тему/ }));
  const activeSwatch = screen.getByRole('button', { name: 'Розовая', pressed: true });
  expect(activeSwatch).toHaveFocus();
  fireEvent.keyDown(activeSwatch, { key: 'Escape' });
  expect(screen.getByRole('button', { name: /Выбрать тему/ })).toHaveFocus();

  fireEvent.click(screen.getByRole('button', { name: /Выбрать тему/ }));
  fireEvent.pointerDown(document.body);
  expect(screen.queryByRole('group', { name: 'Тема оформления' })).not.toBeInTheDocument();
});

it.each(['red', 'constructor'])('keeps the default theme when the saved value is %s', (value) => {
  document.documentElement.dataset.theme = 'pink';
  window.localStorage.setItem(themeStorageKey, value);
  Function(themeScript)();
  render(<ThemePicker />);
  expect(document.documentElement).toHaveAttribute('data-theme', 'pink');
  expect(screen.getByRole('button', { name: /Текущая тема: Розовая/ })).toBeVisible();
});
