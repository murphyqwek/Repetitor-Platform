'use client';

import { useEffect, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { isTheme, type Theme, themeIds, themes, themeStorageKey } from '../themes';

export function ThemePicker() {
  const [theme, setTheme] = useState<Theme>('pink');
  const [expanded, setExpanded] = useState(false);
  const picker = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const activeSwatch = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    const current = document.documentElement.dataset.theme;
    setTheme(isTheme(current) ? current : 'pink');
    function syncTheme(event: StorageEvent) {
      if (event.key !== themeStorageKey && event.key !== null) return;
      const next = isTheme(event.newValue) ? event.newValue : 'pink';
      document.documentElement.dataset.theme = next;
      setTheme(next);
    }
    window.addEventListener('storage', syncTheme);
    return () => window.removeEventListener('storage', syncTheme);
  }, []);

  useEffect(() => {
    if (!expanded) return;
    activeSwatch.current?.focus();
    function dismissOutside(event: PointerEvent) {
      if (event.target instanceof Node && !picker.current?.contains(event.target)) {
        setExpanded(false);
      }
    }
    document.addEventListener('pointerdown', dismissOutside);
    return () => document.removeEventListener('pointerdown', dismissOutside);
  }, [expanded]);

  function closePicker() {
    flushSync(() => setExpanded(false));
    trigger.current?.focus();
  }

  function selectTheme(value: Theme) {
    closePicker();
    if (value === theme) return;

    function applyTheme() {
      document.documentElement.dataset.theme = value;
      setTheme(value);
      try {
        window.localStorage.setItem(themeStorageKey, value);
      } catch {
        // The selection still applies when browser storage is blocked.
      }
    }

    if (document.startViewTransition && !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      document.startViewTransition(() => flushSync(applyTheme));
    } else {
      applyTheme();
    }
  }

  return <div className="theme-picker" data-expanded={expanded} ref={picker}
    onBlur={event => {
      if (event.relatedTarget && !event.currentTarget.contains(event.relatedTarget)) setExpanded(false);
    }}
    onKeyDown={event => {
      if (expanded && event.key === 'Escape') {
        event.preventDefault();
        closePicker();
      }
    }}>
    {expanded ? <div className="theme-picker-options" role="group" aria-label="Тема оформления">
      {themeIds.map(id => <button key={id} type="button" data-swatch={id}
        ref={id === theme ? activeSwatch : undefined}
        aria-label={themes[id]} aria-pressed={id === theme} title={themes[id]}
        onClick={() => selectTheme(id)} />)}
    </div> : <button ref={trigger} type="button" data-swatch={theme} aria-expanded={false}
      aria-label={`Выбрать тему. Текущая тема: ${themes[theme]}`} title="Выбрать тему"
      onClick={() => setExpanded(true)} />}
  </div>;
}
