import {execFile, spawn} from 'node:child_process'
import {randomUUID} from 'node:crypto'
import {appendFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {delimiter, join, resolve} from 'node:path'
import {createInterface} from 'node:readline'
import {setTimeout as sleep} from 'node:timers/promises'
import {promisify} from 'node:util'
import {ready, run} from './runner.mjs'
import {matrix, runtimeFor, checkClient, checkBroker, summarize} from './matrix.mjs'

const revision = '2860d2292b24430562032cbee1fee33d33801590'
const backlog = process.argv[2] === '--backlog'
const repair = backlog || process.argv[2] === '--repair'
const pairs = repair ? [{...matrix[0], id: backlog ? 'backlog' : 'repair'}] : process.argv[2] === '--matrix' ? matrix : matrix.slice(0, 1)
if (process.argv.length > 2 && ((!repair && pairs.length === 1) || process.argv.length !== 3))
  throw Error('usage: node run.mjs [--matrix|--repair|--backlog]')
const address = '127.0.0.1:34992'
const dir = import.meta.dirname
const scratch = mkdtempSync(join(tmpdir(), 'restart-'))
const checkout = join(scratch, 'baseline')
const report = resolve('restart-' + randomUUID() + '.jsonl')
const controller = new AbortController()
const {signal} = controller
for (const event of ['SIGINT', 'SIGTERM']) process.once(event, () => controller.abort())
console.log(report)

function write(row) {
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

async function checkoutMaster() {
  await command('git', ['clone', '--quiet', '--no-checkout', resolve(dir, '../..'), checkout], 120000)
  const git = (...args) => command('git', ['-C', checkout, ...args], 60000)
  await git('checkout', '--detach', revision)
  if (await git('rev-parse', 'HEAD') !== revision || await git('status', '--porcelain'))
    throw Error('dirty baseline')
}

async function resolveRuntime(client) {
  const path = join(scratch, (client ?? 'runtime') + '.txt')
  const task = client ? 'exportRestartClient' : 'exportRestartRuntime'
  await command('./gradlew', ['--no-daemon', '--no-configuration-cache', '--quiet',
    '--init-script', join(dir, 'runtime.gradle'), ':spire-orchestrator:' + task],
    1200000, {cwd: checkout, env: {...process.env, RESTART_CLASSPATH: path, RESTART_CLIENT: client}})
  if (await command('git', ['-C', checkout, 'status', '--porcelain'])) throw Error('baseline modified during resolution')
  return readFileSync(path, 'utf8')
}

async function build(runtime, requested, log) {
  const {baseline} = runtimeFor(runtime)
  const replacement = requested && requested !== baseline ? await resolveRuntime(requested) : undefined
  const {classpath, expected} = runtimeFor(runtime, requested, replacement)
  const jars = classpath.split(delimiter).map(p => p.split('/').at(-1))
  log({event: 'runtime', baseline, expected, jars: jars.filter(j => /^(kafka-clients|smallrye-reactive-messaging-kafka)-/.test(j))})
  // One long classpath argument can exceed the Linux per-argument limit.
  const args = join(scratch, 'classpath.args')
  writeFileSync(args, '-cp ' + JSON.stringify(scratch + delimiter + classpath))
  const sources = [join(dir, 'Probe.java')]
  if (repair) sources.push(join(dir, 'RepairProbe.java'),
    join(dir, '../../kafka/src/main/java/dev/codespire/kafka/FetchRecovery.java'))
  await command('javac', ['-proc:none', '@' + args, '-d', scratch, ...sources], 60000)
  return {classpath: '@' + args, expected}
}

function trial({classpath, expected}, broker, imageId, log) {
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
    backlog, log, sleep: ms => sleep(ms, undefined, {signal}), request, now: () => performance.now(),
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
        '--volume', '/var/lib/redpanda/data', imageId, 'redpanda', 'start', '--mode', 'dev-container',
        '--smp=1', '--memory=1G', '--node-id=0',
        '--kafka-addr=INTERNAL://0.0.0.0:9092,EXTERNAL://0.0.0.0:19092',
        '--advertise-kafka-addr=INTERNAL://127.0.0.1:9092,EXTERNAL://' + address)
      await ready(this)
      const running = {event: 'container', name, container,
        imageId: await docker('inspect', '-f', '{{.Image}}', name),
        binary: await docker('exec', name, 'redpanda', '--version')}
      log(running)
      checkBroker(broker, imageId, running)
      child = spawn('java', ['-Djava.util.logging.manager=org.jboss.logmanager.LogManager',
        classpath, repair ? 'RepairProbe' : 'Probe', address], {stdio: ['pipe', 'pipe', 'ignore']})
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
      const started = await request(null, 'started', 30000)
      checkClient(expected, started)
      log({event: 'verified', fetchLogging: started.fetchLogging})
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

const images = new Map()
async function pull(image) {
  await command('docker', ['pull', image], 300000)
  return command('docker', ['image', 'inspect', '-f', '{{.Id}}', image])
}

try {
  let runtime, failure
  try {
    await checkoutMaster()
    runtime = await resolveRuntime()
    write({event: 'master-runtime', revision, jars: runtime.split(delimiter)
      .filter(path => path.endsWith('.jar')).map(path => path.split('/').at(-1))})
  } catch (error) {
    failure = error
  }
  for (const pair of pairs) {
    const rows = []
    const log = row => {
      rows.push(row)
      write({pair: pair.id, ...row})
    }
    const image = 'redpandadata/redpanda:' + pair.broker
    if (repair) log({event: 'repair', backlog, source: await command('git', ['hash-object',
      join(dir, '../../kafka/src/main/java/dev/codespire/kafka/FetchRecovery.java')])})
    log({event: 'baseline', revision, image, requested: pair.client, address,
      topic: 'TEST-restart', partition: 0, group: 'TEST-restart-group'})
    try {
      if (failure) throw failure
      const probe = await build(runtime, pair.client, log)
      if (!images.has(image)) images.set(image, await pull(image))
      const imageId = images.get(image)
      log({event: 'image', imageId})
      await run(() => trial(probe, pair.broker, imageId, log), log, undefined, signal)
    } catch (error) {
      log({event: 'setup-failure', reason: error.message})
      console.error(pair.id, error.message)
    }
    const summary = summarize(rows)
    log({event: 'summary', ...summary})
    console.log(pair.id, JSON.stringify(summary))
    if (summary.successes !== summary.attempts.length) process.exitCode = 1
  }
} finally {
  rmSync(scratch, {recursive: true, force: true})
}
