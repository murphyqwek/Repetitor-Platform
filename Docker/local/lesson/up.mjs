import { spawnSync } from 'node:child_process';
import { networkInterfaces } from 'node:os';
import { fileURLToPath } from 'node:url';

const cwd = fileURLToPath(new URL('../../../', import.meta.url));
const compose = ['compose', '--profile', 'lesson'];
const config = spawnSync('docker', [...compose, 'config', '--environment'], {
  cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'inherit'],
});
if (config.error) throw config.error;
if (config.status !== 0) process.exit(config.status ?? 1);
const advertisedIp = /^LIVEKIT_RTC_IP=(.+)$/m.exec(config.stdout)?.[1].trim();
const bindIp = /^LIVEKIT_RTC_BIND_IP=(.+)$/m.exec(config.stdout)?.[1].trim();

// Prefer a host adapter over the Docker, VM and VPN interfaces on a developer machine.
const interfaces = !bindIp || (!advertisedIp && bindIp === '0.0.0.0') ? networkInterfaces() : {};
const adapters = Object.entries(interfaces)
  .filter(([name]) => !/^(?:docker|br-|veth|virbr|vmnet|vbox|utun|tun|tap|wg)|(?:virtual|vpn|tailscale|xray)/i.test(name))
  .flatMap(([, addresses]) => addresses)
  .filter(({ family, internal, address, mac }) => family === 'IPv4' && !internal
    && !address.startsWith('169.254.') && mac !== '00:00:00:00:00:00');

const localIp = adapters[0]?.address;
const rtcIp = advertisedIp || (bindIp && bindIp !== '0.0.0.0' ? bindIp : localIp);
const rtcBindIp = bindIp || (adapters.some(({ address }) => address === advertisedIp) ? advertisedIp : localIp);
if (!rtcIp || !rtcBindIp) {
  console.error('У компьютера нет подходящего IPv4-адреса для видеозвонков. Подключитесь к сети или задайте LIVEKIT_RTC_IP и LIVEKIT_RTC_BIND_IP в .env.');
  process.exit(1);
}

const result = spawnSync('docker', [...compose, 'up', '-d', '--build', '--wait', '--wait-timeout', '240'], {
  cwd, stdio: 'inherit', env: { ...process.env, LIVEKIT_RTC_IP: rtcIp, LIVEKIT_RTC_BIND_IP: rtcBindIp },
});
if (result.error) throw result.error;
process.exitCode = result.status ?? 1;
