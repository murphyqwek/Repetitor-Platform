// Run from the repository root with Node 22+ and Docker Compose.
import { execFileSync } from 'node:child_process';
import { generateKeyPairSync, randomBytes, randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { mkdirSync, readFileSync, rmdirSync, rmSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { scenarios } from './scenarios.mjs';

const project = 'rp-e2e-' + randomUUID();
const keys = resolve('.local-docker', project);
const env = { ...process.env,
  LOCAL_DOCKER_JWT_PRIVATE_KEY_FILE: resolve(keys, 'private.pem'),
  LOCAL_DOCKER_JWT_PUBLIC_KEY_FILE: resolve(keys, 'public.pem'),
  LIVEKIT_INTERNAL_URL: 'http://livekit:7880', LIVEKIT_PUBLIC_URL: 'ws://localhost:7880',
  NOTIFICATION_ASSIGNMENT_URL: 'http://assignment:8080', COMPOSE_PROFILES: 'lesson,notification',
  REPETITOR_EXTERNAL_VOLUMES: 'false', REPETITOR_VOLUME_PREFIX: project,
  NOTIFICATION_EMAIL_PROVIDER: 'disabled', NOTIFICATION_TELEGRAM_PROVIDER: 'disabled',
  NOTIFICATION_ASSIGNMENT_ENABLED: 'true', NOTIFICATION_EDUCATION_ENABLED: 'true',
  NOTIFICATION_ASSIGNMENT_OFFSET_RESET: 'earliest', NOTIFICATION_EDUCATION_OFFSET_RESET: 'earliest',
  IDENTITY_SECURITY_COOKIES_SECURE: 'false', NOTIFICATION_DB_USER: 'notification', POSTGRES_USER: 'tutor', POSTGRES_DB: 'tutor_platform',
};
for (const [, name] of readFileSync('.env.example', 'utf8').matchAll(/^([A-Z0-9_]+)=$/gm)) {
  if (name.endsWith('_KEY') || name.endsWith('_SECRET') || name.endsWith('_PASSWORD')) {
    env[name] = randomBytes(32).toString(/(PASSWORD|SECRET|REPLICA_KEY|LIVEKIT_API_KEY)$/.test(name) ? 'hex' : 'base64');
  }
}
function compose(args, input) {
  return execFileSync('docker', ['compose', '--env-file', '.env.example', '-p', project,
    '-f', 'Docker/local/compose.yml', '-f', 'tests/compose.yml', ...args], {
    env, input, encoding: 'utf8', stdio: ['pipe', 'pipe', 'inherit'], windowsHide: true,
  }).trim();
}

const pair = generateKeyPairSync('rsa', { modulusLength: 2048 });
mkdirSync(keys, { recursive: true, mode: 0o700 });
try {
  writeFileSync(env.LOCAL_DOCKER_JWT_PRIVATE_KEY_FILE, pair.privateKey.export({ type: 'pkcs8', format: 'pem' }));
  writeFileSync(env.LOCAL_DOCKER_JWT_PUBLIC_KEY_FILE, pair.publicKey.export({ type: 'spki', format: 'pem' }));
  compose(['up', '-d', '--wait', '--wait-timeout', '300', process.argv.includes('--no-build') ? '--no-build' : '--build']);
  const origin = 'http://' + compose(['port', 'nginx', '80']);
  const password = randomBytes(12).toString('hex');
  // The administrator is the only fixture. Everyone else registers via invitations and requests.
  compose(['exec', '-T', 'postgres', 'psql', '-Xq', '-v', 'ON_ERROR_STOP=1', '-U', 'tutor', '-d', 'tutor_platform'], `
    CREATE EXTENSION IF NOT EXISTS pgcrypto;
    WITH account AS (
      INSERT INTO app_user(id, login, password_hash, first_name, surname, blocked, created_at, name_requested)
      VALUES (gen_random_uuid(), 'e2eadmin', crypt('${password}', gen_salt('bf')), 'Test', 'Admin', false, now(), true)
      RETURNING id
    ) INSERT INTO user_role(user_id, role) SELECT id, 'ADMIN' FROM account;
  `);
  await scenarios(origin, password);
  // Both event streams must reach the inbox. External delivery is disabled on this stack.
  for (let attempt = 0; ; attempt++) {
    const count = compose(['exec', '-T', 'notification-postgres', 'psql', '-XAt', '-U', 'notification', '-d', 'notification',
      '-c', "select count(distinct source) from notification_inbox where status = 'PROCESSED'"]);
    if (count === '2') break;
    if (attempt === 30) throw new Error('Не получены события расписания и заданий');
    await delay(1000);
  }
  console.log('✓ События обоих сервисов обработаны через Kafka');
} finally {
  try {
    compose(['down', '-v', '--timeout', '5']);
  } finally {
    rmSync(env.LOCAL_DOCKER_JWT_PRIVATE_KEY_FILE, { force: true });
    rmSync(env.LOCAL_DOCKER_JWT_PUBLIC_KEY_FILE, { force: true });
    rmdirSync(keys);
  }
}
