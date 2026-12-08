import type { NextRequest } from 'next/server';
import { problem, proxyPublicApi } from '../../../../education/gateway';

const assignmentOrigin = new URL(process.env.ASSIGNMENT_API_URL || 'http://127.0.0.1:8082');
const resources = new Set(['subjects', 'exam-types', 'topics', 'exams', 'grading-scales', 'tasks', 'activity',
  'import-sources', 'import-configs', 'import-jobs', 'assignment-templates', 'assignments', 'submissions']);
type Params = { params: Promise<{ path: string[] }> };

async function proxy(request: NextRequest, { params }: Params) {
  const { path } = await params;
  if (!resources.has(path[0]) || path.some(part => !/^[a-z\d-]+$/i.test(part))) {
    return problem(404, 'Раздел не найден.');
  }
  return proxyPublicApi(request, assignmentOrigin, path.join('/'), 'Сервис заданий недоступен.');
}

export { proxy as GET, proxy as POST, proxy as PATCH, proxy as PUT, proxy as DELETE };
