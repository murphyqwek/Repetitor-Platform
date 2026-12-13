import type { NextRequest } from 'next/server';
import { educationOrigin, problem, proxyPublicApi, uuid } from '../../../../education/gateway';

type Params = { params: Promise<{ path: string[] }> };
const lessonOrigin = new URL(process.env.ONLINE_LESSON_API_URL || 'http://127.0.0.1:8083');

async function proxy(request: NextRequest, { params }: Params) {
  const { path } = await params;
  const root = path[0];
  if (root === 'online-lessons') {
    const [, id, action] = path;
    const known = id && ((path.length === 2 && (id === 'resolve' || id === 'start' || uuid.test(id)))
      || (path.length === 3 && uuid.test(id) && ['board', 'finish', 'video-token', 'hand'].includes(action)));
    if (!known) return problem(404, 'Раздел не найден.');
    return proxyPublicApi(request, lessonOrigin, path.join('/'), 'Сервис онлайн-занятий недоступен.');
  }
  if (!(root === 'family-chats' || root === 'courses' || root === 'materials' || path.join('/') === 'me/schedule')
      || path.some(part => !/^[a-z\d-]+$/i.test(part))) {
    return problem(404, 'Раздел не найден.');
  }
  return proxyPublicApi(request, educationOrigin, path.join('/'), 'Учебный сервис недоступен.');
}

export { proxy as GET, proxy as POST, proxy as PATCH, proxy as PUT, proxy as DELETE };
