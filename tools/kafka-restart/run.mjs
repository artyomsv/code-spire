import {execFile, spawn} from 'node:child_process'
import {randomUUID} from 'node:crypto'
import {appendFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {delimiter, join, resolve} from 'node:path'
import {createInterface} from 'node:readline'
import {setTimeout as sleep} from 'node:timers/promises'
import {promisify} from 'node:util'
import {ready, run} from './runner.mjs'

const revision = '2860d2292b24430562032cbee1fee33d33801590'
const image = 'redpandadata/redpanda:v26.1.12'
const address = '127.0.0.1:34992'
const dir = import.meta.dirname
const scratch = mkdtempSync(join(tmpdir(), 'restart-'))
const checkout = join(scratch, 'baseline')
const report = resolve('restart-' + randomUUID() + '.jsonl')
const controller = new AbortController()
const {signal} = controller
for (const event of ['SIGINT', 'SIGTERM']) process.once(event, () => controller.abort())
console.log(report)

function log(row) {
  appendFileSync(report, JSON.stringify({time: new Date().toISOString(), ...row}) + '\n')
}

async function command(file, args, timeout = 30000, options = {}) {
  try {
    const result = await promisify(execFile)(file, args, {timeout, killSignal: 'SIGKILL', signal, ...options})
    return result.stdout.trim()
  } catch (error) {
    if (error.stderr?.includes('JAVA_HOME is not set')) throw Error('JDK missing')
    if (file === 'javac' || file === './gradlew') console.error(error.stderr?.slice(-4000))
    throw Error([file, args[0], error.killed ? 'timeout' : error.code].join(' '))
  }
}

async function build() {
  await command('git', ['clone', '--quiet', '--no-checkout', resolve(dir, '../..'), checkout], 120000)
  const git = (...args) => command('git', ['-C', checkout, ...args], 60000)
  await git('checkout', '--detach', revision)
  if (await git('rev-parse', 'HEAD') !== revision || await git('status', '--porcelain'))
    throw Error('dirty baseline')
  const path = join(scratch, 'runtime.txt')
  await command('./gradlew', ['--no-daemon', '--no-configuration-cache', '--quiet',
    '--init-script', join(dir, 'runtime.gradle'), ':spire-orchestrator:exportRestartRuntime'],
    1200000, {cwd: checkout, env: {...process.env, RESTART_CLASSPATH: path}})
  if (await git('status', '--porcelain')) throw Error('baseline modified during resolution')
  const runtime = readFileSync(path, 'utf8')
  const jars = runtime.split(delimiter).map(p => p.split('/').at(-1))
  log({event: 'runtime', jars: jars.filter(j => /^(kafka-clients|smallrye-reactive-messaging-kafka)-/.test(j))})
  // One long classpath argument can exceed the Linux per-argument limit.
  const args = join(scratch, 'classpath.args')
  writeFileSync(args, '-cp ' + JSON.stringify(scratch + delimiter + runtime))
  await command('javac', ['-proc:none', '@' + args, '-d', scratch, join(dir, 'Probe.java')], 60000)
  return '@' + args
}

function trial(classpath) {
  const name = 'restart-' + randomUUID()
  let child, pending, failure
  const docker = (...args) => command('docker', args)
  function fail(reason) {
    failure = Error(reason)
    pending?.reject(failure)
  }
  function request(input, event, timeout) {
    if (failure) throw failure
    return new Promise((resolve, reject) => {
      pending = {resolve, reject, event}
      pending.timer = setTimeout(() => fail(event + '-timeout'), Math.max(1, timeout))
      if (input) child.stdin.write(input + '\n')
    }).finally(() => {
      clearTimeout(pending.timer)
      pending = undefined
    })
  }
  return {
    log, sleep: ms => sleep(ms, undefined, {signal}), request, now: () => performance.now(),
    stop: () => docker('stop', '--time', '15', name),
    start: () => docker('start', name),
    async ready(timeout) {
      try {
        await command('docker', ['exec', name, 'rpk', 'cluster', 'info', '--brokers', '127.0.0.1:9092'], timeout)
        return true
      } catch { return false }
    },
    async open() {
      log({event: 'creating', name})
      const container = await docker('run', '-d', '--name', name, '-p', address + ':19092',
        '--volume', '/var/lib/redpanda/data', image, 'redpanda', 'start', '--mode', 'dev-container',
        '--smp=1', '--memory=1G', '--node-id=0',
        '--kafka-addr=INTERNAL://0.0.0.0:9092,EXTERNAL://0.0.0.0:19092',
        '--advertise-kafka-addr=INTERNAL://127.0.0.1:9092,EXTERNAL://' + address)
      log({event: 'container', name, container, imageId: await docker('inspect', '-f', '{{.Image}}', name)})
      await ready(this)
      child = spawn('java', ['-Djava.util.logging.manager=org.jboss.logmanager.LogManager',
        classpath, 'Probe', address], {stdio: ['pipe', 'pipe', 'ignore']})
      child.on('error', () => fail('spawn'))
      child.stdin.on('error', () => fail('stdin'))
      child.on('exit', () => fail('probe-exit'))
      createInterface({input: child.stdout}).on('line', line => {
        if (!line.startsWith('PROBE ')) return
        let row
        try { row = JSON.parse(line.slice(6)) } catch { return fail('invalid-json') }
        log(row)
        if (row.event === 'failed') pending?.reject(Error('probe-command'))
        if (pending?.event === row.event) pending.resolve(row)
      })
      await request(null, 'started', 30000)
      await request('init', 'initialized', 10000)
    },
    async close() {
      child?.kill('SIGKILL')
      try {
        await command('docker', ['rm', '-fv', name], 30000, {signal: undefined})
      } catch {
        log({event: 'cleanup-unconfirmed', name})
        process.exitCode = 1
      }
    }
  }
}

log({event: 'baseline', revision, image, address, topic: 'TEST-restart', partition: 0, group: 'TEST-restart-group'})
try {
  const classpath = await build()
  await command('docker', ['pull', image], 300000)
  if (!await run(() => trial(classpath), log, undefined, signal)) process.exitCode = 1
} catch (error) {
  log({event: 'setup-failure', reason: error.message})
  console.error(error.message)
  process.exitCode = 1
} finally {
  rmSync(scratch, {recursive: true, force: true})
}
