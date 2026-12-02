import type { NextRequest } from 'next/server';
import { educationOrigin, problem, proxyPublicApi } from '../../../../education/gateway';

type Params = { params: Promise<{ path: string[] }> };

async function proxy(request: NextRequest, { params }: Params) {
  const { path } = await params;
  const root = path[0];
  if (!(root === 'courses' || root === 'materials' || path.join('/') === 'me/schedule')
      || path.some(part => !/^[a-z\d-]+$/i.test(part))) {
    return problem(404, 'Раздел не найден.');
  }
  return proxyPublicApi(request, educationOrigin, path.join('/'), 'Учебный сервис недоступен.');
}

export { proxy as GET, proxy as POST, proxy as PATCH, proxy as PUT, proxy as DELETE };
