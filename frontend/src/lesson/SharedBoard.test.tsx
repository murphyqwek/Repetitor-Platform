import { render, screen, waitFor } from '@testing-library/react';
import type { ExcalidrawProps } from '@excalidraw/excalidraw/types';
import { beforeEach, expect, it, vi } from 'vitest';
import { request } from '../education/client';
import { SharedBoard } from './SharedBoard';

const canvas = vi.hoisted(() => ({
  addFiles: vi.fn(),
  getFiles: vi.fn(),
  updateScene: vi.fn(),
  scrollToContent: vi.fn(),
  props: undefined as ExcalidrawProps | undefined,
}));

vi.mock('@excalidraw/excalidraw', async () => {
  const { useEffect } = await import('react');
  return {
    CaptureUpdateAction: { NEVER: 'NEVER' },
    restoreElements: (elements: unknown) => elements,
    Excalidraw(props: ExcalidrawProps) {
      canvas.props = props;
      useEffect(() => { props.excalidrawAPI?.(canvas as never); }, [props.excalidrawAPI]);
      return <button type="button" disabled={props.viewModeEnabled}>Canvas</button>;
    },
  };
});

vi.mock('../education/client', async importOriginal => ({
  ...await importOriginal<typeof import('../education/client')>(),
  request: vi.fn(),
}));

const path = '/online-lessons/room/board';
const stroke = { id: 'outside', type: 'freedraw', x: -300, y: -650, version: 1, versionNonce: 1, isDeleted: false };
const photo = { id: 'pasted', type: 'image', fileId: 'image-file', version: 1, versionNonce: 2, isDeleted: false };
const file = { id: 'image-file', mimeType: 'image/png', dataURL: 'data:image/png;base64,AAAA', created: 1 };
const files = { 'image-file': file };

beforeEach(() => {
  vi.clearAllMocks();
  canvas.getFiles.mockReturnValue(files);
});

it('loads the shared image bytes and frames previously saved objects above the origin', async () => {
  vi.mocked(request).mockResolvedValueOnce({ revision: 2, elements: [stroke, photo], files });
  render(<SharedBoard path={path} canEdit />);

  await waitFor(() => expect(screen.getByRole('button', { name: 'Canvas' })).toBeEnabled());
  expect(canvas.addFiles).toHaveBeenCalledWith([file]);
  expect(canvas.updateScene).toHaveBeenCalledWith(expect.objectContaining({ elements: [stroke, photo] }));
  expect(canvas.scrollToContent).toHaveBeenCalledWith([stroke, photo], expect.objectContaining({ fitToViewport: true }));
});

it('keeps the image tool enabled and saves a pasted image with the current scene', async () => {
  vi.mocked(request).mockResolvedValueOnce({ revision: 2, elements: [stroke] }).mockResolvedValueOnce({ revision: 3 });
  render(<SharedBoard path={path} canEdit />);

  await waitFor(() => expect(screen.getByRole('button', { name: 'Canvas' })).toBeEnabled());
  expect(canvas.props?.UIOptions?.tools?.image).not.toBe(false);
  canvas.props?.onChange?.([stroke, photo] as never, {} as never, files as never);
  await waitFor(() => expect(request).toHaveBeenCalledWith(path, 'PUT', {
    revision: 2, elements: [stroke, photo], files,
  }, expect.any(AbortSignal)));
});

it('keeps the student in view mode and never sends board changes', async () => {
  vi.mocked(request).mockResolvedValueOnce({ revision: 2, elements: [stroke] });
  render(<SharedBoard path={path} canEdit={false} />);
  await waitFor(() => expect(canvas.updateScene).toHaveBeenCalled());
  expect(screen.getByRole('button', { name: 'Canvas' })).toBeDisabled();
  canvas.props?.onChange?.([stroke, photo] as never, {} as never, files as never);
  expect(vi.mocked(request).mock.calls.every(([, method]) => method === 'GET')).toBe(true);
});
