'use client';

import { useCallback } from 'react';
import { assignment, type TaskDetail } from './client';
import { useActivityHeartbeat } from './useActivityHeartbeat';

const activityPath = '/activity/me';

function heartbeat(elapsedMillis: number) {
  return assignment<void>(activityPath + '/heartbeat', 'POST', { elapsedMillis });
}

export function useStudentActivity(enabled: boolean) {
  useActivityHeartbeat(enabled, heartbeat);
}

export function useTaskActivity(task: TaskDetail | undefined) {
  const taskId = task?.id;
  const versionId = task?.versionId;
  const send = useCallback((elapsedMillis: number) => {
    if (!taskId || !versionId) return Promise.resolve();
    return assignment<void>(`${activityPath}/tasks/${taskId}`, 'POST', { versionId, elapsedMillis });
  }, [taskId, versionId]);

  useActivityHeartbeat(!!task, send);
}
