'use client';

import { useEffect, useState } from 'react';
import { Feedback, Field, Modal } from '../education/controls';

const inputs = [
  { kind: 'audioinput', label: 'Микрофон', capture: 'audio', access: 'Разрешить доступ к микрофону' },
  { kind: 'videoinput', label: 'Камера', capture: 'video', access: 'Разрешить доступ к камере' },
] as const;

export type InputKind = typeof inputs[number]['kind'];
export type SelectedInputs = Partial<Record<InputKind, string>>;

export function mediaError(failure: unknown, device: string) {
  const name = failure && typeof failure === 'object' && 'name' in failure ? failure.name : '';
  switch (name) {
    case 'NotAllowedError': return `${device}. Разрешите доступ в настройках сайта в браузере.`;
    case 'NotFoundError':
    case 'OverconstrainedError': return `${device}. Устройство не найдено. Подключите его или выберите другое.`;
    case 'NotReadableError': return `${device}. Проверьте, доступно ли устройство в системе и свободно ли оно.`;
    default: return `${device}. Не удалось включить устройство.`;
  }
}

export function LessonDevices({ selected, change, close }: {
  selected: SelectedInputs;
  change: (kind: InputKind, deviceId: string) => Promise<void>;
  close: () => void;
}) {
  const [devices, setDevices] = useState<MediaDeviceInfo[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    const media = navigator.mediaDevices;
    if (!media) return;
    let active = true;
    const refresh = () => void media.enumerateDevices().then(items => {
      if (active) setDevices(items);
    }).catch(() => {
      if (active) setError('Не удалось получить список устройств.');
    });
    refresh();
    media.addEventListener('devicechange', refresh);
    return () => { active = false; media.removeEventListener('devicechange', refresh); };
  }, []);

  async function configure(input: typeof inputs[number], selection?: string) {
    setError('');
    setBusy(true);
    try {
      if (selection !== undefined) {
        await change(input.kind, selection);
      } else {
        const media = navigator.mediaDevices;
        if (!media?.getUserMedia) {
          setError('Откройте кабинет через HTTPS или localhost, чтобы браузер мог запросить доступ к устройствам.');
          return;
        }
        const stream = await media.getUserMedia({ [input.capture]: true });
        try { setDevices(await media.enumerateDevices()); }
        finally { stream.getTracks().forEach(track => track.stop()); }
      }
    } catch (failure) { setError(mediaError(failure, input.label)); }
    finally { setBusy(false); }
  }

  return <Modal title="Камера и микрофон" close={close}>
    <div className="lesson-device-settings">
      {inputs.map(input => {
        const available = devices.filter(device => device.kind === input.kind && device.deviceId);
        const current = selected[input.kind] || '';
        return <div key={input.kind}>
          <Field label={input.label}>
            <select disabled={busy || !available.length} value={current}
              onChange={event => void configure(input, event.target.value)}>
              <option value="">По умолчанию</option>
              {current && !available.some(device => device.deviceId === current) &&
                <option value={current} disabled>Ранее выбранное устройство недоступно</option>}
              {available.map((device, index) => <option key={device.deviceId} value={device.deviceId}>
                {device.label || `${input.label} ${index + 1}`}
              </option>)}
            </select>
          </Field>
          <button type="button" className="edu-button" disabled={busy} onClick={() => void configure(input)}>{input.access}</button>
        </div>;
      })}
      <Feedback message={error} />
    </div>
  </Modal>;
}
